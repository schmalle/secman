package com.secman.service

import com.secman.domain.AlertsStatus
import com.secman.domain.GithubAppConfig
import com.secman.domain.GithubOwnerEmailMapping
import com.secman.domain.GithubRepoDependabotAlert
import com.secman.domain.GithubRepoFindingSnapshot
import com.secman.domain.GithubRepository
import com.secman.repository.GithubAppConfigRepository
import com.secman.repository.GithubOwnerEmailMappingRepository
import com.secman.repository.GithubRepoDependabotAlertRepository
import com.secman.repository.GithubRepoFindingSnapshotRepository
import com.secman.repository.GithubRepositoryRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Optional

/** Multi-connection import: installation handling, organisation stream, statuses, removal and alert upsert, with mocked GitHub and repositories. */
class GithubRepoImportServiceTest {

    private lateinit var configRepository: GithubAppConfigRepository
    private lateinit var repoRepository: GithubRepositoryRepository
    private lateinit var snapshotRepository: GithubRepoFindingSnapshotRepository
    private lateinit var alertRepository: GithubRepoDependabotAlertRepository
    private lateinit var client: GithubAppClientService
    private lateinit var ownerEmailMappingRepository: GithubOwnerEmailMappingRepository
    private lateinit var entityManager: EntityManager
    private lateinit var hostPolicy: GithubApiHostPolicy
    private lateinit var service: GithubRepoImportService

    private val config = GithubAppConfig(id = 1, appId = "12345", privateKeyPem = "pem")
    private val userInstall = GithubAppClientService.InstallationDto(100, "org", "User")
    private val orgInstall = GithubAppClientService.InstallationDto(100, "org", "Organization")
    private val api = "https://api.github.com"

    @BeforeEach
    fun setUp() {
        configRepository = mockk()
        repoRepository = mockk()
        snapshotRepository = mockk()
        alertRepository = mockk()
        client = mockk()
        ownerEmailMappingRepository = mockk()
        entityManager = mockk()
        hostPolicy = mockk(relaxed = true)
        service = GithubRepoImportService(
            configRepository, repoRepository, snapshotRepository, alertRepository, client,
            ownerEmailMappingRepository, entityManager, hostPolicy, 7
        )
        // Production gets the AOP self-proxy injected; the plain instance suffices in unit tests.
        // The field is private (public/internal visibility crashes the bean graph), so set via reflection.
        GithubRepoImportService::class.java.getDeclaredField("selfProvider").apply {
            isAccessible = true
            set(service, jakarta.inject.Provider { service })
        }

        every { configRepository.findByIsActive(true) } returns listOf(config)
        every { client.listInstallations(config) } returns listOf(userInstall)
        every { client.selectInstallations(any(), any()) } answers { secondArg() }
        every { client.getInstallationToken(any(), any()) } returns "token"
        every { client.rateLimitRemaining() } returns null
        every { client.resetRateLimitObservation() } returns Unit
        every { snapshotRepository.save(any()) } answers { firstArg() }
        every { repoRepository.findByGithubInstanceAndGithubRepoId(any(), any()) } returns Optional.empty()
        every { repoRepository.save(any()) } answers {
            firstArg<GithubRepository>().also { it.id = it.id ?: it.githubRepoId }
        }
        every { repoRepository.update(any<GithubRepository>()) } answers { firstArg() }
        every { repoRepository.markUnlistedRemoved(any(), any(), any(), any()) } returns 0
        every { alertRepository.findByGithubRepositoryId(any()) } returns emptyList()
        every { alertRepository.saveAll(any<Iterable<GithubRepoDependabotAlert>>()) } answers { firstArg() }
        every { alertRepository.updateAll(any<Iterable<GithubRepoDependabotAlert>>()) } answers { firstArg() }
        every { alertRepository.deleteAll(any<Iterable<GithubRepoDependabotAlert>>()) } returns Unit
        every { ownerEmailMappingRepository.findByOwnerIgnoreCase(any()) } returns Optional.empty()
    }

    private fun repoDto(id: Long, fullName: String = "org/repo$id") =
        GithubAppClientService.GithubRepoDto(
            repoId = id,
            name = fullName.substringAfter('/'),
            owner = fullName.substringBefore('/'),
            fullName = fullName,
            htmlUrl = "https://github.com/$fullName",
            archived = false
        )

    private fun alert(number: Int, severity: String) = GithubAppClientService.AlertDto(
        alertNumber = number, packageName = "pkg$number", ecosystem = "npm", manifestPath = "package.json",
        severity = severity, ghsaId = "GHSA-$number", cveId = null, summary = "s", vulnerableVersionRange = null,
        firstPatchedVersion = null, htmlUrl = null,
        alertCreatedAt = Instant.parse("2026-01-01T00:00:00Z"), alertUpdatedAt = Instant.parse("2026-01-02T00:00:00Z")
    )

    private fun listRepos(vararg repos: GithubAppClientService.GithubRepoDto) {
        every { client.listInstallationRepositories("token", api) } returns repos.toList()
    }

    private fun counts(critical: Int = 0, high: Int = 0, medium: Int = 0, low: Int = 0) =
        GithubAppClientService.SeverityCounts(critical = critical, high = high, medium = medium, low = low)

    @Test
    fun `fails without an enabled connection`() {
        every { configRepository.findByIsActive(true) } returns emptyList()

        assertThatThrownBy { service.importRepositories() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("No enabled GitHub App connection")
    }

    @Test
    fun `instance identity canonicalizes web and API origins without merging enterprise hosts`() {
        assertThat(service.githubInstance("https://api.github.com")).isEqualTo("github.com")
        assertThat(service.githubInstance("https://API.TENANT.ghe.com:443")).isEqualTo("tenant.ghe.com")
        assertThat(service.githubInstance("https://code.example.com/api/v3")).isEqualTo("code.example.com")
        assertThat(service.githubInstance("https://code.example.com:8443/api/v3")).isEqualTo("code.example.com:8443")
    }

    @Test
    fun `same numeric repo ID on another instance does not reuse public repository`() {
        val saved = slot<GithubRepository>()
        every { repoRepository.save(capture(saved)) } answers { firstArg<GithubRepository>().also { it.id = 500 } }
        service.persistRepo(repoDto(7), counts(), Instant.now(), "code.example.com")
        assertThat(saved.captured.githubInstance).isEqualTo("code.example.com")
        verify { repoRepository.findByGithubInstanceAndGithubRepoId("code.example.com", 7) }
        verify(exactly = 0) { repoRepository.findByGithubRepoId(any()) }
        verify(exactly = 0) { repoRepository.findByFullName(any()) }
    }

    @Test
    fun `creates new repo with all four severities, connection, installation and snapshot`() {
        listRepos(repoDto(7))
        every { client.countOpenDependabotAlerts("token", "org", "repo7", api) } returns counts(2, 5, 7, 11)

        val result = service.importRepositories()

        assertThat(result.reposDiscovered).isEqualTo(1)
        assertThat(result.reposNew).isEqualTo(1)
        assertThat(result.totalCritical).isEqualTo(2)
        assertThat(result.totalHigh).isEqualTo(5)
        assertThat(result.totalMedium).isEqualTo(7)
        assertThat(result.totalLow).isEqualTo(11)
        assertThat(result.connections).hasSize(1)
        assertThat(result.connections[0].installations).isEqualTo(1)

        val savedRepo = slot<GithubRepository>()
        verify { repoRepository.save(capture(savedRepo)) }
        with(savedRepo.captured) {
            assertThat(criticalCount).isEqualTo(2)
            assertThat(highCount).isEqualTo(5)
            assertThat(mediumCount).isEqualTo(7)
            assertThat(lowCount).isEqualTo(11)
            assertThat(alertsStatus).isEqualTo(AlertsStatus.READ_OK)
            assertThat(githubConnectionId).isEqualTo(1L)
            assertThat(installationId).isEqualTo("100")
            assertThat(lastAlertsOkAt).isNotNull()
            assertThat(lastSeenAt).isNotNull()
            assertThat(removedAt).isNull()
            assertThat(lastHighCriticalFindingAt).isNotNull()
        }
        val snapshot = slot<GithubRepoFindingSnapshot>()
        verify { snapshotRepository.save(capture(snapshot)) }
        assertThat(snapshot.captured.mediumCount).isEqualTo(7)
        assertThat(snapshot.captured.lowCount).isEqualTo(11)
    }

    @Test
    fun `update preserves ownerEmail, clears removedAt and does not stamp finding time for clean repos`() {
        val existing = GithubRepository(
            id = 42, githubRepoId = 7, name = "repo7", owner = "org", fullName = "org/repo7",
            ownerEmail = "keeper@example.com", criticalCount = 9, highCount = 9,
            removedAt = Instant.parse("2026-01-01T00:00:00Z")
        )
        every { repoRepository.findByGithubInstanceAndGithubRepoId("github.com", 7) } returns Optional.of(existing)
        every { entityManager.find(GithubRepository::class.java, 42L, LockModeType.PESSIMISTIC_WRITE) } returns existing
        listRepos(repoDto(7))
        every { client.countOpenDependabotAlerts("token", "org", "repo7", api) } returns counts()

        val result = service.importRepositories()

        assertThat(result.reposNew).isEqualTo(0)
        assertThat(result.reposUpdated).isEqualTo(1)
        val updated = slot<GithubRepository>()
        verify { repoRepository.update(capture(updated)) }
        assertThat(updated.captured.ownerEmail).isEqualTo("keeper@example.com")
        assertThat(updated.captured.criticalCount).isEqualTo(0)
        assertThat(updated.captured.lastHighCriticalFindingAt).isNull()
        assertThat(updated.captured.removedAt).isNull()
    }

    @Test
    fun `organization installation reads one alert stream grouped by repo and skips per-repo calls`() {
        every { client.listInstallations(config) } returns listOf(orgInstall)
        listRepos(repoDto(1, "org/a"), repoDto(2, "org/b"), repoDto(3, "org/c"))
        every { client.streamOrgAlerts("token", "org", api) } returns GithubAppClientService.OrgAlerts(
            mapOf(
                1L to listOf(alert(1, "critical"), alert(2, "high"), alert(3, "low")),
                2L to listOf(alert(1, "medium"))
            )
        )

        val result = service.importRepositories()

        assertThat(result.reposNew).isEqualTo(3)
        assertThat(result.totalCritical).isEqualTo(1)
        assertThat(result.totalHigh).isEqualTo(1)
        assertThat(result.totalMedium).isEqualTo(1)
        assertThat(result.totalLow).isEqualTo(1)
        verify(exactly = 0) { client.countOpenDependabotAlerts(any(), any(), any(), any()) }
        val saved = mutableListOf<GithubRepository>()
        verify(exactly = 3) { repoRepository.save(capture(saved)) }
        // repo c is absent from the stream: OK with zero counts (no Administration permission, no status check)
        assertThat(saved.first { it.name == "c" }.alertsStatus).isEqualTo(AlertsStatus.READ_OK)
        assertThat(saved.first { it.name == "c" }.criticalCount).isEqualTo(0)
        verify(exactly = 0) { client.isDependabotEnabled(any(), any(), any(), any()) }
    }

    @Test
    fun `organization endpoint answering 403 or 404 falls back to per-repo reads`() {
        every { client.listInstallations(config) } returns listOf(orgInstall)
        listRepos(repoDto(1, "org/a"))
        every { client.streamOrgAlerts("token", "org", api) } returns null
        every { client.countOpenDependabotAlerts("token", "org", "a", api) } returns counts(critical = 1)

        val result = service.importRepositories()

        assertThat(result.totalCritical).isEqualTo(1)
        verify(exactly = 1) { client.countOpenDependabotAlerts("token", "org", "a", api) }
    }

    @Test
    fun `a failing organization stream falls back to per-repo reads`() {
        every { client.listInstallations(config) } returns listOf(orgInstall)
        listRepos(repoDto(1, "org/a"))
        every { client.streamOrgAlerts("token", "org", api) } throws GithubAppClientService.GithubApiException("boom", 502)
        every { client.countOpenDependabotAlerts("token", "org", "a", api) } returns counts(high = 2)

        assertThat(service.importRepositories().totalHigh).isEqualTo(2)
    }

    @Test
    fun `user installation never reads the organization stream`() {
        listRepos(repoDto(1, "org/a"))
        every { client.countOpenDependabotAlerts("token", "org", "a", api) } returns counts()

        service.importRepositories()

        verify(exactly = 0) { client.streamOrgAlerts(any(), any(), any()) }
    }

    @Test
    fun `repo missing from the stream is checked for disabled alerts only with Administration and when due`() {
        val admin = GithubAppClientService.InstallationDto(100, "org", "Organization", permissions = mapOf("administration" to "read"))
        every { client.listInstallations(config) } returns listOf(admin)
        listRepos(repoDto(1, "org/a"))
        every { client.streamOrgAlerts("token", "org", api) } returns GithubAppClientService.OrgAlerts(emptyMap())
        every { client.isDependabotEnabled("token", "org", "a", api) } returns false

        val result = service.importRepositories()

        assertThat(result.reposWithAlertsDisabled).containsExactly("org/a")
        val saved = slot<GithubRepository>()
        verify { repoRepository.save(capture(saved)) }
        assertThat(saved.captured.alertsStatus).isEqualTo(AlertsStatus.DISABLED)
        assertThat(saved.captured.alertsStatusCheckedAt).isNotNull()
    }

    @Test
    fun `a status check that ran recently is not repeated before status-refresh-days`() {
        val admin = GithubAppClientService.InstallationDto(100, "org", "Organization", permissions = mapOf("administration" to "write"))
        every { client.listInstallations(config) } returns listOf(admin)
        listRepos(repoDto(1, "org/a"))
        every { client.streamOrgAlerts("token", "org", api) } returns GithubAppClientService.OrgAlerts(emptyMap())
        val recent = GithubRepository(
            id = 9, githubRepoId = 1, name = "a", owner = "org", fullName = "org/a",
            alertsStatus = AlertsStatus.READ_OK, alertsStatusCheckedAt = Instant.now().minus(1, ChronoUnit.DAYS)
        )
        every { repoRepository.findByGithubInstanceAndGithubRepoId("github.com", 1) } returns Optional.of(recent)
        every { entityManager.find(GithubRepository::class.java, 9L, LockModeType.PESSIMISTIC_WRITE) } returns recent

        val result = service.importRepositories()

        verify(exactly = 0) { client.isDependabotEnabled(any(), any(), any(), any()) }
        assertThat(result.reposWithAlertsDisabled).isEmpty()
    }

    @Test
    fun `two connections import side by side and the same owner and name on two instances gives two rows`() {
        val ghes = GithubAppConfig(
            id = 2, appId = "999", privateKeyPem = "pem", apiBaseUrl = "https://ghe.corp.example/api/v3",
            instanceHost = "ghe.corp.example"
        )
        every { configRepository.findByIsActive(true) } returns listOf(config, ghes)
        every { client.listInstallations(ghes) } returns listOf(userInstall)
        every { client.getInstallationToken(ghes, "100") } returns "ghes-token"
        listRepos(repoDto(1, "acme/payments"))
        every { client.listInstallationRepositories("ghes-token", "https://ghe.corp.example/api/v3") } returns
            listOf(repoDto(1, "acme/payments"))
        every { client.countOpenDependabotAlerts(any(), "acme", "payments", any()) } returns counts(critical = 1)

        val result = service.importRepositories()

        assertThat(result.reposNew).isEqualTo(2)
        assertThat(result.connections.map { it.instanceHost }).containsExactly("github.com", "ghe.corp.example")
        val saved = mutableListOf<GithubRepository>()
        verify(exactly = 2) { repoRepository.save(capture(saved)) }
        assertThat(saved.map { it.githubInstance }).containsExactlyInAnyOrder("github.com", "ghe.corp.example")
        assertThat(saved.map { it.githubConnectionId }).containsExactlyInAnyOrder(1L, 2L)
    }

    @Test
    fun `one failing connection does not stop the others`() {
        val broken = GithubAppConfig(id = 2, appId = "999", privateKeyPem = "pem", displayName = "Broken", instanceHost = "ghe.corp.example",
            apiBaseUrl = "https://ghe.corp.example/api/v3")
        every { configRepository.findByIsActive(true) } returns listOf(broken, config)
        every { client.listInstallations(broken) } throws GithubAppClientService.GithubApiException("Bad credentials", 401)
        listRepos(repoDto(1))
        every { client.countOpenDependabotAlerts("token", "org", "repo1", api) } returns counts()

        val result = service.importRepositories()

        assertThat(result.reposNew).isEqualTo(1)
        assertThat(result.errors).hasSize(1)
        assertThat(result.errors[0]).startsWith("Broken:")
        assertThat(result.connections.first { it.connectionId == 2L }.errors).isEqualTo(1)
    }

    @Test
    fun `repo with alerts disabled is listed, status stored, counts alerts and snapshots untouched`() {
        val existing = GithubRepository(
            id = 42, githubRepoId = 7, name = "repo7", owner = "org", fullName = "org/repo7",
            criticalCount = 3, highCount = 4, alertsStatus = AlertsStatus.READ_OK
        )
        every { repoRepository.findByGithubInstanceAndGithubRepoId("github.com", 7) } returns Optional.of(existing)
        every { entityManager.find(GithubRepository::class.java, 42L, LockModeType.PESSIMISTIC_WRITE) } returns existing
        listRepos(repoDto(7))
        every { client.countOpenDependabotAlerts("token", "org", "repo7", api) } returns
            GithubAppClientService.SeverityCounts(disabled = true, outcome = GithubResponseClass.DISABLED)

        val result = service.importRepositories()

        assertThat(result.reposWithAlertsDisabled).containsExactly("org/repo7")
        assertThat(result.errors).isEmpty()
        val updated = slot<GithubRepository>()
        verify { repoRepository.update(capture(updated)) }
        assertThat(updated.captured.alertsStatus).isEqualTo(AlertsStatus.DISABLED)
        assertThat(updated.captured.criticalCount).isEqualTo(3)
        assertThat(updated.captured.highCount).isEqualTo(4)
        assertNothingWrittenToAlertsOrSnapshots()
    }

    @Test
    fun `forbidden repo is reported as error, status stored, stored data untouched`() {
        listRepos(repoDto(7))
        every { client.countOpenDependabotAlerts("token", "org", "repo7", api) } returns
            GithubAppClientService.SeverityCounts(outcome = GithubResponseClass.FORBIDDEN, detail = "forbidden: no permission")

        val result = service.importRepositories()

        assertThat(result.errors).containsExactly("org/repo7: forbidden: no permission")
        val saved = slot<GithubRepository>()
        verify { repoRepository.save(capture(saved)) }
        assertThat(saved.captured.alertsStatus).isEqualTo(AlertsStatus.FORBIDDEN)
        assertThat(saved.captured.lastImportError).isEqualTo("forbidden: no permission")
        assertThat(saved.captured.lastAlertsOkAt).isNull()
        assertNothingWrittenToAlertsOrSnapshots()
    }

    private fun assertNothingWrittenToAlertsOrSnapshots() {
        verify(exactly = 0) { snapshotRepository.save(any()) }
        verify(exactly = 0) { alertRepository.saveAll(any<Iterable<GithubRepoDependabotAlert>>()) }
        verify(exactly = 0) { alertRepository.updateAll(any<Iterable<GithubRepoDependabotAlert>>()) }
        verify(exactly = 0) { alertRepository.deleteAll(any<Iterable<GithubRepoDependabotAlert>>()) }
        verify(exactly = 0) { alertRepository.deleteByGithubRepositoryId(any()) }
    }

    @Test
    fun `rate limit stops the installation, keeps stored data, reports the rest and does not mark removals`() {
        listRepos(repoDto(1, "org/first"), repoDto(2, "org/second"), repoDto(3, "org/third"))
        every { client.countOpenDependabotAlerts("token", "org", "first", api) } returns counts(critical = 1)
        every { client.countOpenDependabotAlerts("token", "org", "second", api) } throws
            GithubAppClientService.GithubRateLimitedException("rate limit reached", 403)

        val result = service.importRepositories()

        assertThat(result.reposNew).isEqualTo(1)
        assertThat(result.errors).hasSize(2)
        assertThat(result.errors[0]).contains("org/second")
        assertThat(result.errors[1]).isEqualTo("org/third: not processed (rate limited)")
        verify(exactly = 0) { client.countOpenDependabotAlerts("token", "org", "third", any()) }
        verify(exactly = 1) { snapshotRepository.save(any()) }
        verify(exactly = 0) { repoRepository.markUnlistedRemoved(any(), any(), any(), any()) }
    }

    @Test
    fun `rejected API host is reported for that connection and no GitHub call is made`() {
        every { hostPolicy.requireAllowed(any()) } throws IllegalStateException("GitHub API base URL rejected: nope")

        val result = service.importRepositories()

        assertThat(result.errors).hasSize(1)
        assertThat(result.errors[0]).contains("rejected")
        verify(exactly = 0) { client.listInstallations(any()) }
        verify(exactly = 0) { client.getInstallationToken(any(), any()) }
    }

    @Test
    fun `per-repo error does not abort the run and is stored as ERROR without the response body`() {
        listRepos(repoDto(1, "org/bad"), repoDto(2, "org/good"))
        every { client.countOpenDependabotAlerts("token", "org", "bad", api) } throws
            GithubAppClientService.GithubApiException("secret response body", 500)
        every { client.countOpenDependabotAlerts("token", "org", "good", api) } returns counts(critical = 1)

        val result = service.importRepositories()

        assertThat(result.reposDiscovered).isEqualTo(2)
        assertThat(result.errors).containsExactly("org/bad: read failed (HTTP 500)")
        val saved = mutableListOf<GithubRepository>()
        verify(exactly = 2) { repoRepository.save(capture(saved)) }
        val bad = saved.first { it.name == "bad" }
        assertThat(bad.alertsStatus).isEqualTo(AlertsStatus.ERROR)
        assertThat(bad.lastImportError).isEqualTo("read failed (HTTP 500)")
    }

    @Test
    fun `complete listing marks unlisted repos of that installation as removed`() {
        listRepos(repoDto(1))
        every { client.countOpenDependabotAlerts("token", "org", "repo1", api) } returns counts()
        every { repoRepository.markUnlistedRemoved(1L, "100", any(), any()) } returns 3

        val result = service.importRepositories()

        assertThat(result.reposRemoved).isEqualTo(3)
        verify(exactly = 1) { repoRepository.markUnlistedRemoved(1L, "100", result.importedAt, any()) }
    }

    @Test
    fun `a failure while persisting a listed repo prevents removal marking`() {
        listRepos(repoDto(1), repoDto(2))
        every { client.countOpenDependabotAlerts(any(), any(), any(), any()) } returns counts()
        every { repoRepository.save(match { it.githubRepoId == 2L }) } throws IllegalStateException("db down")

        val result = service.importRepositories()

        assertThat(result.errors).hasSize(1)
        verify(exactly = 0) { repoRepository.markUnlistedRemoved(any(), any(), any(), any()) }
    }

    @Test
    fun `a failed installation listing never marks removals`() {
        every { client.listInstallationRepositories("token", api) } throws GithubAppClientService.GithubApiException("down", 502)

        val result = service.importRepositories()

        assertThat(result.errors).hasSize(1)
        verify(exactly = 0) { repoRepository.markUnlistedRemoved(any(), any(), any(), any()) }
    }

    @Test
    fun `alert upsert keeps firstSeenAt of known alerts, stamps new ones and deletes closed ones`() {
        val firstSeen = Instant.parse("2026-02-01T00:00:00Z")
        val known = GithubRepoDependabotAlert(id = 1, githubRepositoryId = 7, alertNumber = 1, firstSeenAt = firstSeen, severity = "high")
        val closed = GithubRepoDependabotAlert(id = 2, githubRepositoryId = 7, alertNumber = 2, firstSeenAt = firstSeen)
        every { alertRepository.findByGithubRepositoryId(7) } returns listOf(known, closed)
        val updated = slot<Iterable<GithubRepoDependabotAlert>>()
        val inserted = slot<Iterable<GithubRepoDependabotAlert>>()
        val deleted = slot<Iterable<GithubRepoDependabotAlert>>()
        every { alertRepository.updateAll(capture(updated)) } answers { firstArg() }
        every { alertRepository.saveAll(capture(inserted)) } answers { firstArg() }
        every { alertRepository.deleteAll(capture(deleted)) } returns Unit
        listRepos(repoDto(7))
        every { client.countOpenDependabotAlerts("token", "org", "repo7", api) } returns
            GithubAppClientService.SeverityCounts.of(listOf(alert(1, "critical"), alert(3, "low")))

        service.importRepositories()

        assertThat(updated.captured.toList()).hasSize(1)
        assertThat(updated.captured.first().alertNumber).isEqualTo(1)
        assertThat(updated.captured.first().severity).isEqualTo("critical")
        assertThat(updated.captured.first().firstSeenAt).isEqualTo(firstSeen)
        assertThat(inserted.captured.toList()).hasSize(1)
        assertThat(inserted.captured.first().alertNumber).isEqualTo(3)
        assertThat(inserted.captured.first().firstSeenAt).isNotNull().isNotEqualTo(firstSeen)
        assertThat(deleted.captured.map { it.alertNumber }).containsExactly(2)
    }

    @Test
    fun `an OK read with no open alerts deletes every stored alert`() {
        val stale = GithubRepoDependabotAlert(id = 2, githubRepositoryId = 7, alertNumber = 2)
        every { alertRepository.findByGithubRepositoryId(7) } returns listOf(stale)
        listRepos(repoDto(7))
        every { client.countOpenDependabotAlerts("token", "org", "repo7", api) } returns counts()

        service.importRepositories()

        verify { alertRepository.deleteAll(listOf(stale)) }
        verify(exactly = 0) { alertRepository.saveAll(any<Iterable<GithubRepoDependabotAlert>>()) }
    }

    @Test
    fun `auto-fills ownerEmail from mapping for new repo with blank ownerEmail`() {
        listRepos(repoDto(7))
        every { client.countOpenDependabotAlerts("token", "org", "repo7", api) } returns counts()
        every { ownerEmailMappingRepository.findByOwnerIgnoreCase("org") } returns
            Optional.of(GithubOwnerEmailMapping(id = 1, owner = "org", email = "org-default@example.com", createdBy = "admin"))

        service.importRepositories()

        val savedRepo = slot<GithubRepository>()
        verify { repoRepository.save(capture(savedRepo)) }
        assertThat(savedRepo.captured.ownerEmail).isEqualTo("org-default@example.com")
    }

    @Test
    fun `new repo without a mapping stays unmapped`() {
        listRepos(repoDto(7))
        every { client.countOpenDependabotAlerts("token", "org", "repo7", api) } returns counts()

        service.importRepositories()

        val savedRepo = slot<GithubRepository>()
        verify { repoRepository.save(capture(savedRepo)) }
        assertThat(savedRepo.captured.ownerEmail).isNull()
    }

    @Test
    fun `re-import does not overwrite a manually-set ownerEmail even when a mapping now exists`() {
        val existing = GithubRepository(
            id = 42, githubRepoId = 7, name = "repo7", owner = "org", fullName = "org/repo7",
            ownerEmail = "manual@example.com"
        )
        every { repoRepository.findByGithubInstanceAndGithubRepoId("github.com", 7) } returns Optional.of(existing)
        every { entityManager.find(GithubRepository::class.java, 42L, LockModeType.PESSIMISTIC_WRITE) } returns existing
        listRepos(repoDto(7))
        every { client.countOpenDependabotAlerts("token", "org", "repo7", api) } returns counts()
        every { ownerEmailMappingRepository.findByOwnerIgnoreCase("org") } returns
            Optional.of(GithubOwnerEmailMapping(id = 1, owner = "org", email = "org-default@example.com", createdBy = "admin"))

        service.importRepositories()

        val updated = slot<GithubRepository>()
        verify { repoRepository.update(capture(updated)) }
        assertThat(updated.captured.ownerEmail).isEqualTo("manual@example.com")
        verify(exactly = 0) { ownerEmailMappingRepository.findByOwnerIgnoreCase(any()) }
    }

    @Test
    fun `stops the installation and flags the run when the API budget falls below the reserve`() {
        listRepos(repoDto(1), repoDto(2), repoDto(3))
        every { client.countOpenDependabotAlerts("token", "org", any(), api) } returns counts(high = 1)
        every { client.rateLimitRemaining() } returnsMany listOf(4000, 4000, 120)

        val result = service.importRepositories()

        assertThat(result.rateLimited).isTrue()
        assertThat(result.reposNew).isEqualTo(2)
        assertThat(result.reposFailed).isEqualTo(1)
        assertThat(result.errors).anyMatch { it.contains("rate limit reserve") && it.contains("1 repositories not processed") }
        // An incomplete read must never mark unlisted repos as removed.
        verify(exactly = 0) { repoRepository.markUnlistedRemoved(any(), any(), any(), any()) }
    }

    @Test
    fun `a rate-limit exception flags the run`() {
        listRepos(repoDto(1), repoDto(2))
        every { client.countOpenDependabotAlerts("token", "org", "repo1", api) } throws
            GithubAppClientService.GithubRateLimitedException("limit", 403)

        val result = service.importRepositories()

        assertThat(result.rateLimited).isTrue()
        assertThat(result.reposFailed).isEqualTo(2)
    }

    @Test
    fun `stops reading when the heartbeat reports a lost lease`() {
        listRepos(repoDto(1), repoDto(2))
        every { client.countOpenDependabotAlerts("token", "org", any(), api) } returns counts()

        val result = service.importRepositories(GithubImportProgress { false })

        assertThat(result.reposNew).isEqualTo(1)
        assertThat(result.errors).anyMatch { it.contains("lease was lost") }
    }

    @Test
    fun `counts ok and failed repositories for the run`() {
        listRepos(repoDto(1), repoDto(2))
        every { client.countOpenDependabotAlerts("token", "org", "repo1", api) } returns counts(critical = 1)
        every { client.countOpenDependabotAlerts("token", "org", "repo2", api) } returns
            GithubAppClientService.SeverityCounts(outcome = GithubResponseClass.FORBIDDEN, detail = "forbidden")

        val result = service.importRepositories()

        assertThat(result.reposOk).isEqualTo(1)
        assertThat(result.reposFailed).isEqualTo(1)
        assertThat(result.rateLimited).isFalse()
    }
}
