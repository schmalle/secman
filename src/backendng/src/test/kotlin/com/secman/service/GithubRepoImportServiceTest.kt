package com.secman.service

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
import java.util.Optional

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
        service = GithubRepoImportService(configRepository, repoRepository, snapshotRepository, alertRepository, client, ownerEmailMappingRepository, entityManager, hostPolicy)
        // Production gets the AOP self-proxy injected; the plain instance suffices in unit tests.
        // The field is private (public/internal visibility crashes the bean graph), so set via reflection.
        GithubRepoImportService::class.java.getDeclaredField("selfProvider").apply {
            isAccessible = true
            set(service, jakarta.inject.Provider { service })
        }

        every { configRepository.findActiveConfig() } returns Optional.of(config)
        every { client.getInstallationToken(config) } returns "token"
        every { snapshotRepository.save(any()) } answers { firstArg() }
        every { repoRepository.findByGithubInstanceAndGithubRepoId(any(), any()) } returns Optional.empty()
        every { repoRepository.save(any()) } answers {
            firstArg<GithubRepository>().also { it.id = it.id ?: it.githubRepoId }
        }
        every { repoRepository.update(any<GithubRepository>()) } answers { firstArg() }
        every { alertRepository.deleteByGithubRepositoryId(any()) } returns 0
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

    @Test
    fun `fails without active configuration`() {
        every { configRepository.findActiveConfig() } returns Optional.empty()

        assertThatThrownBy { service.importRepositories() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("No active GitHub App configuration")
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
        service.persistRepo(repoDto(7), GithubAppClientService.SeverityCounts(critical = 0, high = 0), Instant.now(), "code.example.com")
        assertThat(saved.captured.githubInstance).isEqualTo("code.example.com")
        verify { repoRepository.findByGithubInstanceAndGithubRepoId("code.example.com", 7) }
        verify(exactly = 0) { repoRepository.findByGithubRepoId(any()) }
        verify(exactly = 0) { repoRepository.findByFullName(any()) }
    }

    @Test
    fun `creates new repo with counts and snapshot`() {
        every { client.listInstallationRepositories("token", "https://api.github.com") } returns listOf(repoDto(7))
        every { client.countOpenDependabotAlerts("token", "org", "repo7", "https://api.github.com") } returns
            GithubAppClientService.SeverityCounts(critical = 2, high = 5)

        val result = service.importRepositories()

        assertThat(result.reposDiscovered).isEqualTo(1)
        assertThat(result.reposNew).isEqualTo(1)
        assertThat(result.reposUpdated).isEqualTo(0)
        assertThat(result.totalCritical).isEqualTo(2)
        assertThat(result.totalHigh).isEqualTo(5)

        val savedRepo = slot<GithubRepository>()
        verify { repoRepository.save(capture(savedRepo)) }
        assertThat(savedRepo.captured.criticalCount).isEqualTo(2)
        assertThat(savedRepo.captured.highCount).isEqualTo(5)
        assertThat(savedRepo.captured.lastImportAt).isNotNull()
        assertThat(savedRepo.captured.lastHighCriticalFindingAt).isNotNull()

        val savedSnapshot = slot<GithubRepoFindingSnapshot>()
        verify { snapshotRepository.save(capture(savedSnapshot)) }
        assertThat(savedSnapshot.captured.criticalCount).isEqualTo(2)
        assertThat(savedSnapshot.captured.highCount).isEqualTo(5)
    }

    @Test
    fun `update preserves ownerEmail and does not stamp finding time for clean repos`() {
        val existing = GithubRepository(
            id = 42, githubRepoId = 7, name = "repo7", owner = "org", fullName = "org/repo7",
            ownerEmail = "keeper@example.com", criticalCount = 9, highCount = 9,
            lastHighCriticalFindingAt = null
        )
        every { repoRepository.findByGithubInstanceAndGithubRepoId("github.com", 7) } returns Optional.of(existing)
        every { entityManager.find(GithubRepository::class.java, 42L, LockModeType.PESSIMISTIC_WRITE) } returns existing
        every { client.listInstallationRepositories("token", "https://api.github.com") } returns listOf(repoDto(7))
        every { client.countOpenDependabotAlerts("token", "org", "repo7", "https://api.github.com") } returns
            GithubAppClientService.SeverityCounts(critical = 0, high = 0)

        val result = service.importRepositories()

        assertThat(result.reposNew).isEqualTo(0)
        assertThat(result.reposUpdated).isEqualTo(1)

        val updated = slot<GithubRepository>()
        verify { repoRepository.update(capture(updated)) }
        assertThat(updated.captured.ownerEmail).isEqualTo("keeper@example.com")
        assertThat(updated.captured.criticalCount).isEqualTo(0)
        assertThat(updated.captured.highCount).isEqualTo(0)
        assertThat(updated.captured.lastHighCriticalFindingAt).isNull()
    }

    @Test
    fun `repo with alerts disabled is listed and neither stored nor snapshotted nor cleared`() {
        every { client.listInstallationRepositories("token", "https://api.github.com") } returns listOf(repoDto(7))
        every { client.countOpenDependabotAlerts("token", "org", "repo7", "https://api.github.com") } returns
            GithubAppClientService.SeverityCounts(disabled = true, outcome = GithubResponseClass.DISABLED)

        val result = service.importRepositories()

        assertThat(result.reposWithAlertsDisabled).containsExactly("org/repo7")
        assertThat(result.errors).isEmpty()
        assertThat(result.reposNew).isEqualTo(0)
        verify(exactly = 0) { repoRepository.save(any()) }
        verify(exactly = 0) { repoRepository.update(any<GithubRepository>()) }
        verify(exactly = 0) { snapshotRepository.save(any()) }
        verify(exactly = 0) { alertRepository.deleteByGithubRepositoryId(any()) }
    }

    @Test
    fun `forbidden repo is reported as error and leaves stored data untouched`() {
        every { client.listInstallationRepositories("token", "https://api.github.com") } returns listOf(repoDto(7))
        every { client.countOpenDependabotAlerts("token", "org", "repo7", "https://api.github.com") } returns
            GithubAppClientService.SeverityCounts(outcome = GithubResponseClass.FORBIDDEN, detail = "forbidden: no permission")

        val result = service.importRepositories()

        assertThat(result.errors).containsExactly("org/repo7: forbidden: no permission")
        verify(exactly = 0) { snapshotRepository.save(any()) }
        verify(exactly = 0) { alertRepository.deleteByGithubRepositoryId(any()) }
    }

    @Test
    fun `rate limit stops the run, keeps stored data and reports the remaining repos`() {
        every { client.listInstallationRepositories("token", "https://api.github.com") } returns
            listOf(repoDto(1, "org/first"), repoDto(2, "org/second"), repoDto(3, "org/third"))
        every { client.countOpenDependabotAlerts("token", "org", "first", "https://api.github.com") } returns
            GithubAppClientService.SeverityCounts(critical = 1, high = 0)
        every { client.countOpenDependabotAlerts("token", "org", "second", "https://api.github.com") } throws
            GithubAppClientService.GithubRateLimitedException("rate limit reached", 403)

        val result = service.importRepositories()

        assertThat(result.reposNew).isEqualTo(1)
        assertThat(result.errors).hasSize(2)
        assertThat(result.errors[0]).contains("org/second")
        assertThat(result.errors[1]).isEqualTo("org/third: not processed (rate limited)")
        verify(exactly = 0) { client.countOpenDependabotAlerts("token", "org", "third", any()) }
        verify(exactly = 1) { snapshotRepository.save(any()) }
        verify(exactly = 1) { alertRepository.deleteByGithubRepositoryId(any()) }
    }

    @Test
    fun `rejected API host aborts before any GitHub call`() {
        every { hostPolicy.requireAllowed(any()) } throws IllegalStateException("GitHub API base URL rejected: nope")

        assertThatThrownBy { service.importRepositories() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("rejected")
        verify(exactly = 0) { client.getInstallationToken(any()) }
    }

    @Test
    fun `per-repo error does not abort the run`() {
        every { client.listInstallationRepositories("token", "https://api.github.com") } returns listOf(repoDto(1, "org/bad"), repoDto(2, "org/good"))
        every { client.countOpenDependabotAlerts("token", "org", "bad", "https://api.github.com") } throws
            GithubAppClientService.GithubApiException("boom", 500)
        every { client.countOpenDependabotAlerts("token", "org", "good", "https://api.github.com") } returns
            GithubAppClientService.SeverityCounts(critical = 1, high = 0)

        val result = service.importRepositories()

        assertThat(result.reposDiscovered).isEqualTo(2)
        assertThat(result.reposNew).isEqualTo(1)
        assertThat(result.errors).hasSize(1)
        assertThat(result.errors[0]).contains("org/bad")
    }

    @Test
    fun `replaces alert rows on each import`() {
        val alertDto = GithubAppClientService.AlertDto(
            alertNumber = 3,
            packageName = "lodash",
            ecosystem = "npm",
            manifestPath = "package.json",
            severity = "critical",
            ghsaId = "GHSA-xxxx",
            cveId = "CVE-2024-1",
            summary = "desc",
            vulnerableVersionRange = "< 4.17.21",
            firstPatchedVersion = "4.17.21",
            htmlUrl = "https://github.com/org/repo7/security/dependabot/3",
            alertCreatedAt = Instant.parse("2026-01-01T00:00:00Z"),
            alertUpdatedAt = Instant.parse("2026-01-02T00:00:00Z")
        )
        val savedAlerts = slot<List<GithubRepoDependabotAlert>>()
        every { alertRepository.saveAll(capture(savedAlerts)) } answers { firstArg() }
        every { client.listInstallationRepositories("token", "https://api.github.com") } returns listOf(repoDto(7))
        every { client.countOpenDependabotAlerts("token", "org", "repo7", "https://api.github.com") } returns
            GithubAppClientService.SeverityCounts(critical = 1, high = 0, alerts = listOf(alertDto))

        service.importRepositories()

        verify { alertRepository.deleteByGithubRepositoryId(7) }
        assertThat(savedAlerts.captured).hasSize(1)
        assertThat(savedAlerts.captured[0].githubRepositoryId).isEqualTo(7)
        assertThat(savedAlerts.captured[0].packageName).isEqualTo("lodash")
        assertThat(savedAlerts.captured[0].cveId).isEqualTo("CVE-2024-1")
    }

    @Test
    fun `deletes stale alert rows even when the repo now has none`() {
        every { client.listInstallationRepositories("token", "https://api.github.com") } returns listOf(repoDto(7))
        every { client.countOpenDependabotAlerts("token", "org", "repo7", "https://api.github.com") } returns
            GithubAppClientService.SeverityCounts(critical = 0, high = 0, alerts = emptyList())

        service.importRepositories()

        verify { alertRepository.deleteByGithubRepositoryId(7) }
        verify(exactly = 0) { alertRepository.saveAll(any<Iterable<GithubRepoDependabotAlert>>()) }
    }

    @Test
    fun `auto-fills ownerEmail from mapping for new repo with blank ownerEmail`() {
        every { client.listInstallationRepositories("token", "https://api.github.com") } returns listOf(repoDto(7))
        every { client.countOpenDependabotAlerts("token", "org", "repo7", "https://api.github.com") } returns
            GithubAppClientService.SeverityCounts(critical = 0, high = 0)
        every { ownerEmailMappingRepository.findByOwnerIgnoreCase("org") } returns
            Optional.of(GithubOwnerEmailMapping(id = 1, owner = "org", email = "org-default@example.com", createdBy = "admin"))

        service.importRepositories()

        val savedRepo = slot<GithubRepository>()
        verify { repoRepository.save(capture(savedRepo)) }
        assertThat(savedRepo.captured.ownerEmail).isEqualTo("org-default@example.com")
    }

    @Test
    fun `new repo without a mapping stays unmapped`() {
        every { client.listInstallationRepositories("token", "https://api.github.com") } returns listOf(repoDto(7))
        every { client.countOpenDependabotAlerts("token", "org", "repo7", "https://api.github.com") } returns
            GithubAppClientService.SeverityCounts(critical = 0, high = 0)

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
        every { client.listInstallationRepositories("token", "https://api.github.com") } returns listOf(repoDto(7))
        every { client.countOpenDependabotAlerts("token", "org", "repo7", "https://api.github.com") } returns
            GithubAppClientService.SeverityCounts(critical = 0, high = 0)
        every { ownerEmailMappingRepository.findByOwnerIgnoreCase("org") } returns
            Optional.of(GithubOwnerEmailMapping(id = 1, owner = "org", email = "org-default@example.com", createdBy = "admin"))

        service.importRepositories()

        val updated = slot<GithubRepository>()
        verify { repoRepository.update(capture(updated)) }
        assertThat(updated.captured.ownerEmail).isEqualTo("manual@example.com")
        verify(exactly = 0) { ownerEmailMappingRepository.findByOwnerIgnoreCase(any()) }
    }

    @Test
    fun `re-import does not re-touch a previously auto-filled ownerEmail`() {
        val existing = GithubRepository(
            id = 42, githubRepoId = 7, name = "repo7", owner = "org", fullName = "org/repo7",
            ownerEmail = "org-default@example.com"
        )
        every { repoRepository.findByGithubInstanceAndGithubRepoId("github.com", 7) } returns Optional.of(existing)
        every { entityManager.find(GithubRepository::class.java, 42L, LockModeType.PESSIMISTIC_WRITE) } returns existing
        every { client.listInstallationRepositories("token", "https://api.github.com") } returns listOf(repoDto(7))
        every { client.countOpenDependabotAlerts("token", "org", "repo7", "https://api.github.com") } returns
            GithubAppClientService.SeverityCounts(critical = 0, high = 0)

        service.importRepositories()

        val updated = slot<GithubRepository>()
        verify { repoRepository.update(capture(updated)) }
        assertThat(updated.captured.ownerEmail).isEqualTo("org-default@example.com")
        verify(exactly = 0) { ownerEmailMappingRepository.findByOwnerIgnoreCase(any()) }
    }
}
