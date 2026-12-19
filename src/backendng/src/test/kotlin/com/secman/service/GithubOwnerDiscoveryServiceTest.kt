package com.secman.service

import com.secman.domain.GithubAppConfig
import com.secman.domain.GithubContactSource
import com.secman.domain.GithubContactStatus
import com.secman.domain.GithubIdentitySource
import com.secman.domain.GithubRepoContact
import com.secman.domain.GithubRepository
import com.secman.repository.GithubAppConfigRepository
import com.secman.repository.GithubRepositoryRepository
import io.micronaut.data.model.Pageable
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Orchestration of the owner discovery: selection, degradation, dry run, retention and the one-run guard. */
class GithubOwnerDiscoveryServiceTest {

    private val configs = mockk<GithubAppConfigRepository>()
    private val repositories = mockk<GithubRepositoryRepository>()
    private val store = mockk<GithubOwnerDiscoveryStore>(relaxed = true)
    private val collector = mockk<GithubOwnerEvidenceCollector>()
    private val identities = mockk<GithubIdentityLinkService>(relaxed = true)
    private val github = mockk<GithubAppClientService>()
    private val hostPolicy = mockk<GithubApiHostPolicy>(relaxed = true)
    private val settings = GithubOwnerDiscoverySettings(true, "owner-email,security-contact", "", 180, 3, "dependabot", 7, 180, 131072, 500)
    private lateinit var service: GithubOwnerDiscoveryService

    private val config = GithubAppConfig(id = 1, appId = "1", privateKeyPem = "PRIVATE KEY", instanceHost = "github.com", ownerDiscoveryEnabled = true)

    private fun repo(id: Long, owner: String = "acme", name: String = "r$id", ownerEmail: String? = null) = GithubRepository(
        id = id, githubRepoId = id, name = name, owner = owner, fullName = "$owner/$name",
        htmlUrl = "https://github.com/$owner/$name", githubConnectionId = 1, installationId = "100", defaultBranch = "main", ownerEmail = ownerEmail
    )

    private fun evidence(repo: GithubRepository, properties: PropertyEvidence = PropertyEvidence(), notes: EvidenceNotes = EvidenceNotes()) =
        RepoEvidence(repo, properties, null, emptyList(), emptyList(), emptyMap(), emptyList(), notes)

    @BeforeEach
    fun setUp() {
        service = GithubOwnerDiscoveryService(configs, repositories, store, collector, identities, github, hostPolicy, settings)
        every { configs.findByIsActive(true) } returns listOf(config)
        every { github.listInstallations(config) } returns listOf(GithubAppClientService.InstallationDto(100, "acme", "Organization"))
        every { github.getInstallationToken(config, "100") } returns "token"
        every { github.rateLimitRemaining() } returns null
        every { store.orgMappings() } returns emptyMap()
        every { store.registerByUrl() } returns emptyMap()
        every { store.contactsFor(any()) } returns emptyMap()
        every { store.usersByName(any()) } returns emptyList()
        every { store.persist(any(), any()) } answers { firstArg<List<ResolvedRepo>>().size }
        every { store.purgeStale(any()) } returns 2
        every { identities.forLogins(any(), any()) } returns emptyList()
        every { collector.scimUsers(any(), any(), any()) } returns emptyList()
        every { repositories.findDiscoveryCandidates(1, 0, any(), any()) } returns emptyList()
    }

    private fun candidates(vararg repos: GithubRepository) {
        every { repositories.findDiscoveryCandidates(1, 0, any(), any()) } returns repos.toList()
        every { repositories.findDiscoveryCandidates(1, neq(0L), any(), any()) } returns emptyList()
    }

    @Test
    fun `selects repositories due by refresh age and keyset after the last id`() {
        val refreshBefore = slot<Instant>()
        candidates(repo(1), repo(2))
        every { repositories.findDiscoveryCandidates(1, 0, capture(refreshBefore), any<Pageable>()) } returns listOf(repo(1), repo(2))
        every { collector.collect(any(), any(), any(), any()) } answers { evidence(secondArg()) }

        val before = Instant.now()
        service.discover(OwnerDiscoveryRequest())

        assertThat(refreshBefore.captured).isBetween(before.minus(7, ChronoUnit.DAYS).minusSeconds(5), Instant.now().minus(7, ChronoUnit.DAYS).plusSeconds(5))
        verify { repositories.findDiscoveryCandidates(1, 2, any(), any()) }
    }

    @Test
    fun `a decisive custom property becomes the only recipient and is stored`() {
        val repository = repo(1)
        candidates(repository)
        every { collector.collect(any(), repository, any(), any()) } returns evidence(repository, PropertyEvidence(mapOf("owner-email" to "team@corp.example")))
        val stored = slot<List<ResolvedRepo>>()
        every { store.persist(capture(stored), any()) } returns 1

        val result = service.discover(OwnerDiscoveryRequest())

        assertThat(result.status).isEqualTo("SUCCESS")
        assertThat(stored.captured.single().resolution.recipients).containsExactly("team@corp.example")
        assertThat(result.outcomes.single().unowned).isFalse()
        verify(exactly = 0) { identities.upsertDerived(any(), any(), any()) }
    }

    @Test
    fun `without the property the verified committer is the recipient with MEDIUM evidence`() {
        val repository = repo(1)
        candidates(repository)
        val commits = (1..4).map {
            CommitEvidence("s$it", Instant.now().minus(it.toLong(), ChronoUnit.DAYS), "alice", "User", "alice", 1001, "alice@corp.example", true, "valid")
        }
        every { collector.collect(any(), repository, any(), any()) } returns
            RepoEvidence(repository, PropertyEvidence(), null, emptyList(), emptyList(), emptyMap(), commits, EvidenceNotes())
        val stored = slot<List<ResolvedRepo>>()
        every { store.persist(capture(stored), any()) } returns 1

        service.discover(OwnerDiscoveryRequest())

        val contact = stored.captured.single().resolution.contacts.single()
        assertThat(contact).extracting("source", "confidence", "email", "evidenceKey")
            .containsExactly("COMMIT_ACTIVITY", "MEDIUM", "alice@corp.example", "commit_activity.signed")
        assertThat(stored.captured.single().githubUserIds).containsEntry("alice", 1001L)
        verify { identities.upsertDerived("github.com", GithubIdentitySource.SIGNED_COMMIT, match { it.single().second == "alice@corp.example" }) }
    }

    @Test
    fun `a rejected contact stays out of the resolution and a confirmed one wins`() {
        val repository = repo(1)
        candidates(repository)
        val rejected = GithubRepoContact(1, 1, "old@corp.example", "", null, GithubContactSource.CUSTOM_PROPERTY, com.secman.domain.GithubContactConfidence.AUTHORITATIVE, "custom_property:owner-email", null, GithubContactStatus.REJECTED)
        val confirmed = GithubRepoContact(2, 1, "boss@corp.example", "", null, GithubContactSource.CODEOWNERS, com.secman.domain.GithubContactConfidence.HIGH, "codeowners.catch_all", null, GithubContactStatus.CONFIRMED)
        every { store.contactsFor(any()) } returns mapOf(1L to listOf(rejected, confirmed))
        every { collector.collect(any(), repository, any(), any()) } returns evidence(repository, PropertyEvidence(mapOf("owner-email" to "old@corp.example")))
        val stored = slot<List<ResolvedRepo>>()
        every { store.persist(capture(stored), any()) } returns 0

        service.discover(OwnerDiscoveryRequest())

        val resolution = stored.captured.single().resolution
        assertThat(resolution.contacts.map { it.email }).doesNotContain("old@corp.example")
        assertThat(resolution.recipients).containsExactly("boss@corp.example")
    }

    @Test
    fun `a dry run writes nothing and purges nothing`() {
        val repository = repo(1)
        candidates(repository)
        every { collector.collect(any(), repository, any(), any()) } returns evidence(repository, PropertyEvidence(mapOf("owner-email" to "team@corp.example")))

        val result = service.discover(OwnerDiscoveryRequest(dryRun = true))

        assertThat(result.status).isEqualTo("DRY_RUN")
        assertThat(result.outcomes.single().recipients).containsExactly("team@corp.example")
        verify(exactly = 0) { store.persist(any(), any()) }
        verify(exactly = 0) { store.purgeStale(any()) }
        verify(exactly = 0) { identities.upsertDerived(any(), any(), any()) }
    }

    @Test
    fun `stale suggestions are purged at the retention cutoff after a real run`() {
        val cutoff = slot<Instant>()
        every { store.purgeStale(capture(cutoff)) } returns 3

        val before = Instant.now()
        val result = service.discover(OwnerDiscoveryRequest())

        assertThat(result.staleSuggestionsDeleted).isEqualTo(3)
        assertThat(cutoff.captured).isBetween(before.minus(180, ChronoUnit.DAYS).minusSeconds(5), Instant.now().minus(180, ChronoUnit.DAYS).plusSeconds(5))
    }

    @Test
    fun `a repository whose evidence cannot be read is failed and not stored while others continue`() {
        val bad = repo(1)
        val good = repo(2)
        candidates(bad, good)
        every { collector.collect(any(), bad, any(), any()) } returns evidence(bad, notes = EvidenceNotes().apply { errors.add("codeowners") })
        every { collector.collect(any(), good, any(), any()) } returns evidence(good, PropertyEvidence(mapOf("owner-email" to "ok@corp.example")))
        val stored = slot<List<ResolvedRepo>>()
        every { store.persist(capture(stored), any()) } returns 1

        val result = service.discover(OwnerDiscoveryRequest())

        assertThat(result.status).isEqualTo("PARTIAL")
        assertThat(result.reposFailed).isEqualTo(1)
        assertThat(stored.captured.map { it.repo.id }).containsExactly(2L)
        assertThat(result.outcomes.first { it.repositoryId == 1L }.status).isEqualTo("FAILED")
    }

    @Test
    fun `a missing permission degrades to no evidence and is reported, not failed`() {
        val repository = repo(1)
        candidates(repository)
        every { collector.collect(any(), repository, any(), any()) } returns evidence(repository, notes = EvidenceNotes().apply { missingPermission.add("teams") })

        val result = service.discover(OwnerDiscoveryRequest())

        assertThat(result.reposFailed).isEqualTo(0)
        assertThat(result.outcomes.single().missingPermission).containsExactly("teams")
        assertThat(result.outcomes.single().unowned).isTrue()
    }

    @Test
    fun `a rate limit stops the run and is flagged`() {
        candidates(repo(1), repo(2))
        every { collector.collect(any(), any(), any(), any()) } throws GithubAppClientService.GithubRateLimitedException("limit", 429)

        val result = service.discover(OwnerDiscoveryRequest())

        assertThat(result.rateLimited).isTrue()
        assertThat(result.status).isEqualTo("PARTIAL")
        verify(exactly = 1) { collector.collect(any(), any(), any(), any()) }
    }

    @Test
    fun `an exhausted API budget stops before the next repository`() {
        candidates(repo(1), repo(2))
        every { github.rateLimitRemaining() } returns 10
        val result = service.discover(OwnerDiscoveryRequest())
        assertThat(result.rateLimited).isTrue()
        verify(exactly = 0) { collector.collect(any(), any(), any(), any()) }
    }

    @Test
    fun `only connections with owner discovery on are used and none is an error`() {
        every { configs.findByIsActive(true) } returns listOf(config.copy(ownerDiscoveryEnabled = false))
        assertThatThrownBy { service.discover(OwnerDiscoveryRequest()) }.isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun `explicit repository ids are read once and limited to the connection and the limit`() {
        val mine = repo(5)
        val foreign = repo(6).also { it.githubConnectionId = 9 }
        every { repositories.findByIdIn(listOf(5L, 6L)) } returns listOf(mine, foreign)
        every { collector.collect(any(), mine, any(), any()) } returns evidence(mine)

        val result = service.discover(OwnerDiscoveryRequest(repositoryIds = listOf(5, 6), limit = 1))

        assertThat(result.reposEvaluated).isEqualTo(1)
        verify(exactly = 0) { repositories.findDiscoveryCandidates(any(), any(), any(), any()) }
    }

    @Test
    fun `SCIM users of an organisation installation are stored once per organisation`() {
        val firstRepo = repo(1)
        val secondRepo = repo(2)
        candidates(firstRepo, secondRepo)
        every { collector.collect(any(), any(), any(), any()) } answers { evidence(secondArg()) }
        every { collector.scimUsers(any(), "acme", any()) } answers {
            thirdArg<EvidenceRunCache>().scimByOrg["https://api.github.com|acme"] = listOf(IdentityLinkRef("jdoe", "jane@corp.example", "SCIM"))
            listOf(IdentityLinkRef("jdoe", "jane@corp.example", "SCIM"))
        }

        service.discover(OwnerDiscoveryRequest())

        verify(exactly = 1) { identities.upsertDerived("github.com", GithubIdentitySource.SCIM, any()) }
    }

    @Test
    fun `a second concurrent discovery is refused`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val repository = repo(1)
        candidates(repository)
        every { collector.collect(any(), repository, any(), any()) } answers {
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
            evidence(repository)
        }
        val first = thread { service.discover(OwnerDiscoveryRequest()) }
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue()

        assertThatThrownBy { service.discover(OwnerDiscoveryRequest()) }.isInstanceOf(GithubOwnerDiscoveryService.AlreadyRunningException::class.java)

        release.countDown()
        first.join()
    }

    @Test
    fun `the hook runs discovery after an import and swallows a missing connection`() {
        val hook = GithubOwnerDiscoveryHook(service)
        every { configs.findByIsActive(true) } returns emptyList()
        hook.afterImport(com.secman.domain.GithubImportRun(id = 4))
        every { configs.findByIsActive(true) } returns listOf(config)
        hook.afterImport(com.secman.domain.GithubImportRun(id = 5))
        verify { repositories.findDiscoveryCandidates(1, 0, any(), any()) }
    }
}
