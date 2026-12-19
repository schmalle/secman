package com.secman.service

import com.secman.domain.GithubAppConfig
import com.secman.domain.GithubWebhookDelivery
import com.secman.domain.GithubWebhookRouting
import com.secman.domain.GithubWebhookStatus
import com.secman.repository.GithubAppConfigRepository
import com.secman.repository.GithubRepositoryRepository
import com.secman.repository.GithubWebhookDeliveryRepository
import io.micronaut.data.model.Pageable
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.Optional

/** Queue draining, routing to GitHub re-reads, the persist path and the cleanup, with GitHub and the database mocked. */
class GithubWebhookWorkerTest {

    private val config = GithubAppConfig(id = 1, appId = "1", privateKeyPem = "pem", isActive = true)
    private val installation = GithubAppClientService.InstallationDto(9, "acme", "Organization")
    private val repoDto = GithubAppClientService.GithubRepoDto(7, "svc", "acme", "acme/svc", "https://github.com/acme/svc", false, "private", "main", null)

    private lateinit var deliveriesRepo: GithubWebhookDeliveryRepository
    private lateinit var repositories: GithubRepositoryRepository
    private lateinit var importer: GithubRepoImportService
    private lateinit var client: GithubAppClientService
    private lateinit var configs: GithubAppConfigRepository
    private lateinit var store: GithubWebhookStore
    private lateinit var worker: GithubWebhookWorker
    private val finished = mutableMapOf<Long, Pair<String, String?>>()

    @BeforeEach
    fun setUp() {
        deliveriesRepo = mockk()
        repositories = mockk()
        importer = mockk()
        client = mockk()
        configs = mockk()
        store = GithubWebhookStore(deliveriesRepo, repositories)
        val refresh = GithubWebhookRefreshService(client, importer, store)
        worker = GithubWebhookWorker(store, refresh, configs, client, mockk(relaxed = true), GithubWebhookSettings(true, 1024 * 1024, 1000, 50, 7))

        finished.clear()
        every { deliveriesRepo.requeueStale(any()) } returns 0
        every { deliveriesRepo.purgeReceivedBefore(any()) } returns 0
        every { deliveriesRepo.claim(any(), any()) } returns 1
        every { deliveriesRepo.findById(any<Long>()) } answers {
            Optional.of(GithubWebhookDelivery(id = firstArg(), status = GithubWebhookStatus.PROCESSING))
        }
        every { deliveriesRepo.update(any<GithubWebhookDelivery>()) } answers {
            firstArg<GithubWebhookDelivery>().also { finished[it.id!!] = it.status to it.detail }
        }
        every { configs.findById(1L) } returns Optional.of(config)
        every { client.listInstallations(config) } returns listOf(installation)
        every { client.selectInstallations(config, any()) } answers { secondArg() }
        every { client.getInstallationToken(config, "9") } returns "token"
        every { client.getRepositoryById("token", 7, any()) } returns repoDto
        every { client.countOpenDependabotAlerts("token", "acme", "svc", any()) } returns
            GithubAppClientService.SeverityCounts(critical = 2, high = 1)
        every { importer.persistRepo(any(), any(), any(), any(), any(), any(), any()) } returns false
    }

    private fun queue(vararg rows: GithubWebhookDelivery) {
        every { deliveriesRepo.findByStatusOrderByIdAsc(GithubWebhookStatus.QUEUED, any<Pageable>()) } returns rows.toList()
    }

    private fun alert(id: Long, repo: Long? = 7, action: String = "created") = GithubWebhookDelivery(
        id = id, deliveryId = "delivery-$id", connectionId = 1, event = "dependabot_alert", action = action,
        routing = GithubWebhookRouting.REFRESH_REPO, repoGithubId = repo, installationId = 9, status = GithubWebhookStatus.QUEUED
    )

    @Test
    fun `a dependabot_alert delivery re-reads GitHub and persists what GitHub returned`() {
        queue(alert(1))
        val counts = slot<GithubAppClientService.SeverityCounts>()
        val repo = slot<GithubAppClientService.GithubRepoDto>()
        every { importer.persistRepo(capture(repo), capture(counts), any(), "github.com", 1, "9", false) } returns false

        val result = worker.drain()

        assertThat(result.claimed).isEqualTo(1)
        assertThat(result.done).isEqualTo(1)
        assertThat(finished[1]).isEqualTo(GithubWebhookStatus.DONE to "refreshed")
        assertThat(repo.captured).isEqualTo(repoDto)
        // The counts are GitHub's answer: nothing about them was ever read from the webhook body.
        assertThat(counts.captured.critical).isEqualTo(2)
        assertThat(counts.captured.high).isEqualTo(1)
        verify(exactly = 1) { client.countOpenDependabotAlerts("token", "acme", "svc", any()) }
    }

    @Test
    fun `several deliveries for one repository in a pass refresh it once`() {
        queue(alert(1), alert(2, action = "fixed"), alert(3, action = "dismissed"))

        val result = worker.drain()

        assertThat(result.done).isEqualTo(3)
        assertThat(result.coalesced).isEqualTo(2)
        verify(exactly = 1) { client.getRepositoryById(any(), any(), any()) }
        verify(exactly = 1) { importer.persistRepo(any(), any(), any(), any(), any(), any(), any()) }
        assertThat(finished.values.map { it.first }).containsOnly(GithubWebhookStatus.DONE)
    }

    @Test
    fun `a repository GitHub no longer shows is marked removed, only that one`() {
        queue(alert(1, action = "deleted"))
        every { client.getRepositoryById("token", 7, any()) } returns null
        every { repositories.markRemovedByRepoId(1, "github.com", 7, any()) } returns 1

        worker.drain()

        verify(exactly = 1) { repositories.markRemovedByRepoId(1, "github.com", 7, any()) }
        verify(exactly = 0) { importer.persistRepo(any(), any(), any(), any(), any(), any(), any()) }
        assertThat(finished[1]).isEqualTo(GithubWebhookStatus.DONE to "removed")
    }

    @Test
    fun `an installation_repositories delivery refreshes listed repositories and removes the unlisted ones`() {
        val row = alert(1).copy(
            event = "installation_repositories", action = "removed", routing = GithubWebhookRouting.INSTALLATION_REPOS,
            repoGithubId = null, repoIds = "7,8"
        )
        queue(row)
        every { client.listInstallationRepositories("token", any()) } returns listOf(repoDto)
        every { repositories.markRemovedByRepoId(1, "github.com", 8, any()) } returns 1

        worker.drain()

        verify(exactly = 1) { importer.persistRepo(repoDto, any(), any(), any(), any(), any(), any()) }
        verify(exactly = 1) { repositories.markRemovedByRepoId(1, "github.com", 8, any()) }
        verify(exactly = 0) { repositories.markRemovedByRepoId(1, "github.com", 7, any()) }
        assertThat(finished[1]).isEqualTo(GithubWebhookStatus.DONE to "refreshed 1, removed 1")
    }

    @Test
    fun `custom_property_values marks the repository for rediscovery without reading GitHub`() {
        val row = alert(1).copy(event = "custom_property_values", routing = GithubWebhookRouting.REDISCOVER, installationId = null)
        queue(row)
        every { repositories.clearOwnerDiscovery(1, "github.com", 7) } returns 1

        worker.drain()

        verify(exactly = 1) { repositories.clearOwnerDiscovery(1, "github.com", 7) }
        verify(exactly = 0) { client.getInstallationToken(any(), any()) }
        assertThat(finished[1]).isEqualTo(GithubWebhookStatus.DONE to "marked for rediscovery")
    }

    @Test
    fun `an installation the connection does not import is IGNORED and nothing is read`() {
        queue(alert(1).copy(installationId = 12345))

        val result = worker.drain()

        assertThat(result.ignored).isEqualTo(1)
        assertThat(finished[1]?.first).isEqualTo(GithubWebhookStatus.IGNORED)
        verify(exactly = 0) { client.getInstallationToken(any(), any()) }
    }

    @Test
    fun `deliveries of a disabled or deleted connection are IGNORED`() {
        every { configs.findById(1L) } returns Optional.of(config.copy(isActive = false))
        every { configs.findById(2L) } returns Optional.empty()
        queue(alert(1), alert(2).copy(connectionId = 2))

        worker.drain()

        assertThat(finished[1]).isEqualTo(GithubWebhookStatus.IGNORED to "connection disabled")
        assertThat(finished[2]).isEqualTo(GithubWebhookStatus.IGNORED to "connection no longer exists")
        verify(exactly = 0) { client.getInstallationToken(any(), any()) }
    }

    @Test
    fun `a GitHub failure fails that delivery with a short code and the pass goes on`() {
        queue(alert(1), alert(2, repo = 8))
        every { client.getRepositoryById("token", 7, any()) } throws GithubAppClientService.GithubApiException("secret upstream body", 502)
        every { client.getRepositoryById("token", 8, any()) } returns repoDto.copy(repoId = 8, name = "other", fullName = "acme/other")
        every { client.countOpenDependabotAlerts("token", "acme", "other", any()) } returns GithubAppClientService.SeverityCounts()

        val result = worker.drain()

        assertThat(result.failed).isEqualTo(1)
        assertThat(result.done).isEqualTo(1)
        assertThat(finished[1]).isEqualTo(GithubWebhookStatus.FAILED to "GitHub read failed (HTTP 502)")
        assertThat(finished[1]?.second).doesNotContain("secret upstream body")
    }

    @Test
    fun `a rate limit fails the delivery as rate limited`() {
        queue(alert(1))
        every { client.getRepositoryById(any(), any(), any()) } throws GithubAppClientService.GithubRateLimitedException("limit", 429)

        worker.drain()

        assertThat(finished[1]).isEqualTo(GithubWebhookStatus.FAILED to "rate limited")
    }

    @Test
    fun `an unexpected error never escapes the pass`() {
        queue(alert(1))
        every { client.getInstallationToken(config, "9") } throws IllegalStateException("boom")

        assertThat(worker.drain().failed).isEqualTo(1)
        assertThat(finished[1]).isEqualTo(GithubWebhookStatus.FAILED to "processing error")
    }

    @Test
    fun `a row another instance already claimed is skipped`() {
        queue(alert(1), alert(2))
        every { deliveriesRepo.claim(1, any()) } returns 0

        val result = worker.drain()

        assertThat(result.claimed).isEqualTo(1)
        assertThat(finished.keys).containsExactly(2)
    }

    @Test
    fun `old deliveries are deleted after the retention and stale claims are queued again`() {
        queue()
        val cutoff = slot<Instant>()
        val staleBefore = slot<Instant>()
        every { deliveriesRepo.purgeReceivedBefore(capture(cutoff)) } returns 4
        every { deliveriesRepo.requeueStale(capture(staleBefore)) } returns 2
        val now = Instant.parse("2026-12-19T10:00:00Z")

        val result = worker.drain(now)

        assertThat(cutoff.captured).isEqualTo(now.minus(Duration.ofDays(7)))
        assertThat(staleBefore.captured).isEqualTo(now.minus(GithubWebhookWorker.STALE_AFTER))
        assertThat(result.purged).isEqualTo(4)
        assertThat(result.requeued).isEqualTo(2)
    }

    @Test
    fun `the batch size is the configured one`() {
        val pageable = slot<Pageable>()
        every { deliveriesRepo.findByStatusOrderByIdAsc(any(), capture(pageable)) } returns emptyList()
        worker.drain()
        assertThat(pageable.captured.size).isEqualTo(50)
    }
}
