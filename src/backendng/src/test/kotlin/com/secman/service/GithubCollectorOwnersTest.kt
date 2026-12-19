package com.secman.service

import com.secman.domain.GithubIdentityLink
import com.secman.domain.GithubIdentitySource
import com.secman.domain.GithubRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** Collector evidence goes through SecMan's own resolver: trusted domains, identity links, register, mappings; nothing from the client is trusted. */
class GithubCollectorOwnersTest {

    private val collectedAt = Instant.parse("2026-12-19T05:40:00Z")
    private val identities = mockk<GithubIdentityLinkService>(relaxed = true)
    private val ownerStore = mockk<GithubOwnerDiscoveryStore>()
    private val store = mockk<GithubCollectorStore>()
    private val repo = GithubRepository(
        id = 500, githubRepoId = 4711, githubInstance = "ghe.corp.example.com", name = "payments", owner = "platform",
        fullName = "platform/payments", htmlUrl = "https://ghe.corp.example.com/platform/payments", defaultBranch = "main"
    )

    private fun owners(trusted: String = "corp.example") = GithubCollectorOwners(
        identities, ownerStore, store, GithubOwnerDiscoverySettings(true, "owner-email,security-contact", trusted, 180, 3, "dependabot", 7, 180, 131072, 500)
    )

    private fun evidence(
        properties: Map<String, String?> = emptyMap(), committers: List<CollectedCommitter> = emptyList(),
        admins: List<GhUser> = emptyList(), teams: Map<String, List<GhUser>> = emptyMap(), codeowners: CodeownersFile? = null
    ) = CollectedEvidence(PropertyEvidence(properties), codeowners, teams, admins, committers)

    private fun stub(links: List<GithubIdentityLink> = emptyList()) {
        every { store.repositoriesByIds(any()) } returns listOf(repo)
        every { identities.forLogins(any(), any()) } returns links
        every { ownerStore.contactsFor(any()) } returns emptyMap()
        every { ownerStore.registerByUrl() } returns emptyMap()
        every { ownerStore.usersByName(any()) } returns emptyList()
        every { ownerStore.orgMappings() } returns emptyMap()
    }

    private fun resolve(e: CollectedEvidence, trusted: String = "corp.example"): OwnerResolution {
        val batch = slot<List<ResolvedRepo>>()
        every { ownerStore.persist(capture(batch), collectedAt) } returns 1
        owners(trusted).resolve("ghe.corp.example.com", collectedAt, listOf(CollectedOwnerItem(500, e)))
        return batch.captured.single().resolution
    }

    @Test
    fun `the custom property of the evidence becomes the recipient through the resolver`() {
        stub()

        val resolution = resolve(evidence(properties = mapOf("owner-email" to "payments-team@corp.example")))

        assertThat(resolution.recipients).containsExactly("payments-team@corp.example")
        assertThat(resolution.contacts.first().source).isEqualTo("CUSTOM_PROPERTY")
    }

    @Test
    fun `trusted domains narrow identity-derived addresses only, a property address is filtered later collectedAt send time like in server-side discovery`() {
        stub()

        val resolution = resolve(evidence(properties = mapOf("owner-email" to "someone@evil.example")), trusted = "corp.example")

        assertThat(resolution.recipients).containsExactly("someone@evil.example")
    }

    @Test
    fun `signed committers with enough commits in the trusted domain become a commit-activity contact`() {
        stub()
        val alice = CollectedCommitter("alice", 1001, "alice@corp.example", 30, collectedAt.minusSeconds(86400))

        val resolution = resolve(evidence(committers = listOf(alice)))

        assertThat(resolution.contacts.map { it.source to it.email }).contains("COMMIT_ACTIVITY" to "alice@corp.example")
    }

    @Test
    fun `a signed committer outside the trusted domains is never a contact`() {
        stub()
        val mallory = CollectedCommitter("mallory", 1, "mallory@evil.example", 50, collectedAt.minusSeconds(86400))

        val resolution = resolve(evidence(committers = listOf(mallory)))

        assertThat(resolution.contacts).isEmpty()
        assertThat(resolution.recipients).isEmpty()
    }

    @Test
    fun `too few signed commits are not enough`() {
        stub()

        assertThat(resolve(evidence(committers = listOf(CollectedCommitter("alice", 1001, "alice@corp.example", 2, collectedAt)))).contacts).isEmpty()
    }

    @Test
    fun `an admin resolves only through a stored identity link`() {
        stub(listOf(GithubIdentityLink(githubInstance = "ghe.corp.example.com", githubLogin = "bob", email = "bob@corp.example", source = GithubIdentitySource.MANUAL)))

        val resolution = resolve(evidence(admins = listOf(GhUser("bob", 1002))))

        assertThat(resolution.contacts.map { it.email }).contains("bob@corp.example")
    }

    @Test
    fun `signed committers are offered as SIGNED_COMMIT identity links and the link service applies the trusted-domain rule`() {
        stub()
        val entries = slot<List<Triple<String, String, Long?>>>()
        every { identities.upsertDerived("ghe.corp.example.com", GithubIdentitySource.SIGNED_COMMIT, capture(entries)) } returns 1
        every { ownerStore.persist(any(), any()) } returns 0

        owners().resolve("ghe.corp.example.com", collectedAt, listOf(CollectedOwnerItem(500, evidence(committers = listOf(CollectedCommitter("alice", 1001, "alice@corp.example", 5, collectedAt))))))

        assertThat(entries.captured).containsExactly(Triple("alice", "alice@corp.example", 1001L))
    }

    @Test
    fun `a removed repository and an empty list are skipped without touching the resolver`() {
        every { store.repositoriesByIds(any()) } returns listOf(repo.also { it.removedAt = collectedAt })

        assertThat(owners().resolve("ghe.corp.example.com", collectedAt, listOf(CollectedOwnerItem(500, evidence())))).isZero()
        assertThat(owners().resolve("ghe.corp.example.com", collectedAt, emptyList())).isZero()
        verify(exactly = 0) { ownerStore.persist(any(), any()) }
        repo.removedAt = null
    }

    @Test
    fun `each signed committer is collectedAt most 100 synthetic verified commits dated collectedAt their last commit`() {
        val repoEvidence = GithubCollectorOwners.toRepoEvidence(repo, evidence(committers = listOf(CollectedCommitter("alice", 1001, "alice@corp.example", 1000, collectedAt.minusSeconds(60)))), collectedAt)

        assertThat(repoEvidence.commits).hasSize(100)
        assertThat(repoEvidence.commits).allMatch { it.verified && it.verificationReason == "valid" && it.committerLogin == "alice" && it.date == collectedAt.minusSeconds(60) }
        assertThat(repoEvidence.teamsWithPermission).isEmpty()
    }
}
