package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.GithubCollectorReport
import com.secman.domain.GithubImportRun
import com.secman.domain.GithubImportStatus
import com.secman.repository.GithubCollectorReportRepository
import com.secman.repository.GithubImportRunRepository
import com.secman.repository.GithubRepositoryRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** Idempotency key, stale protection and the removal scope of the collector store (repositories mocked). */
class GithubCollectorStoreTest {

    private val reports = mockk<GithubCollectorReportRepository>(relaxed = true)
    private val repositories = mockk<GithubRepositoryRepository>(relaxed = true)
    private val importer = mockk<GithubRepoImportService>()
    private val entityManager = mockk<EntityManager>()
    private val runs = mockk<GithubImportRunRepository>()
    private val store = GithubCollectorStore(entityManager, runs, reports, repositories, importer, ObjectMapper())
    private val collectedAt = Instant.parse("2026-12-19T05:40:00Z")
    private val page = CollectorPage(12, "ghe.corp.example.com", collectedAt, 99)

    private fun repo(status: String = "OK") = ValidatedCollectedRepo(
        4711, "Platform", "payments", "Platform/payments", "https://ghe.corp.example.com/Platform/payments", false, "internal", "main", null,
        status, 1, 2, 1, 1, emptyList(), CollectedEvidence.EMPTY
    )

    @Test
    fun `a repository reported before writes nothing`() {
        every { reports.existsByScannerIdAndInstanceAndCollectedAtAndGithubRepoId(12, "ghe.corp.example.com", collectedAt, 4711) } returns true

        val stored = store.storeRepo(page, repo())

        assertThat(stored.status).isEqualTo(CollectedStatus.DUPLICATE)
        verify(exactly = 0) { importer.persistCollected(any(), any(), any(), any(), any(), any()) }
        verify(exactly = 0) { reports.save(any()) }
    }

    @Test
    fun `a new repository is written through the shared persist path with source COLLECTOR data and a report row`() {
        every { reports.existsByScannerIdAndInstanceAndCollectedAtAndGithubRepoId(any(), any(), any(), any()) } returns false
        every { importer.persistCollected(any(), any(), collectedAt, "ghe.corp.example.com", 12, "OK") } returns
            GithubRepoImportService.CollectedResult(GithubRepoImportService.CollectedOutcome.NEW, 500)
        val saved = slot<GithubCollectorReport>()
        every { reports.save(capture(saved)) } answers { firstArg() }

        val stored = store.storeRepo(page, repo())

        assertThat(stored.status).isEqualTo(CollectedStatus.ACCEPTED)
        assertThat(stored.repositoryId).isEqualTo(500)
        assertThat(saved.captured.scannerId).isEqualTo(12)
        assertThat(saved.captured.githubRepoId).isEqualTo(4711)
        assertThat(saved.captured.ownerLogin).isEqualTo("Platform")
        assertThat(saved.captured.runId).isEqualTo(99)
    }

    @Test
    fun `a stored repository newer than collectedAt is left alone and counts as a duplicate, with a report row so a replay stays quiet`() {
        every { reports.existsByScannerIdAndInstanceAndCollectedAtAndGithubRepoId(any(), any(), any(), any()) } returns false
        every { importer.persistCollected(any(), any(), any(), any(), any(), any()) } returns
            GithubRepoImportService.CollectedResult(GithubRepoImportService.CollectedOutcome.STALE, 500)
        every { reports.save(any()) } answers { firstArg() }

        assertThat(store.storeRepo(page, repo()).status).isEqualTo(CollectedStatus.DUPLICATE)
        verify { reports.save(any()) }
    }

    @Test
    fun `removal is limited to the owner logins the run reported, lower-cased`() {
        every { reports.findOwnerLogins(12, "ghe.corp.example.com", collectedAt) } returns listOf("platform", "data")
        every { repositories.markCollectorUnreportedRemoved(12, "ghe.corp.example.com", listOf("platform", "data"), collectedAt, any()) } returns 4

        assertThat(store.removeUnreported(12, "ghe.corp.example.com", collectedAt)).isEqualTo(4)
    }

    @Test
    fun `a run that reported no owner removes nothing`() {
        every { reports.findOwnerLogins(any(), any(), any()) } returns emptyList()

        assertThat(store.removeUnreported(12, "ghe.corp.example.com", collectedAt)).isZero()
        verify(exactly = 0) { repositories.markCollectorUnreportedRemoved(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `only an OK status carries counts and alerts, every other status is a status alone`() {
        assertThat(GithubCollectorMapping.counts(repo("OK")).critical).isEqualTo(1)
        assertThat(GithubCollectorMapping.counts(repo("OK")).effectiveOutcome).isEqualTo(GithubResponseClass.OK)
        assertThat(GithubCollectorMapping.counts(repo("DISABLED")).effectiveOutcome).isEqualTo(GithubResponseClass.DISABLED)
        assertThat(GithubCollectorMapping.counts(repo("FORBIDDEN")).effectiveOutcome).isEqualTo(GithubResponseClass.FORBIDDEN)
        assertThat(GithubCollectorMapping.counts(repo("ERROR")).effectiveOutcome).isEqualTo(GithubResponseClass.ERROR)
        assertThat(GithubCollectorMapping.counts(repo("UNKNOWN")).effectiveOutcome).isEqualTo(GithubResponseClass.ERROR)
        assertThat(GithubCollectorMapping.counts(repo("DISABLED")).alerts).isEmpty()
    }

    @Test
    fun `a run adds up its pages and its status follows the totals`() {
        val run = GithubImportRun(id = 99)
        every { entityManager.find(GithubImportRun::class.java, 99L, LockModeType.PESSIMISTIC_WRITE) } returns run
        every { runs.update(any<GithubImportRun>()) } answers { firstArg() }

        store.addToRun(99, RunDelta(500, 500, 0, 0, 40, emptyList()))
        assertThat(run.status).isEqualTo(GithubImportStatus.SUCCESS)

        store.addToRun(99, RunDelta(10, 8, 2, 5, 3, listOf("a/b: could not be stored (X)")))

        assertThat(run.reposSeen).isEqualTo(510)
        assertThat(run.reposOk).isEqualTo(508)
        assertThat(run.reposFailed).isEqualTo(2)
        assertThat(run.reposRemoved).isEqualTo(5)
        assertThat(run.alertsOpen).isEqualTo(43)
        assertThat(run.status).isEqualTo(GithubImportStatus.PARTIAL)
        assertThat(run.errors).contains("a/b")
    }

    @Test
    fun `a run where nothing could be stored is a failure`() {
        val run = GithubImportRun(id = 99)
        every { entityManager.find(GithubImportRun::class.java, 99L, LockModeType.PESSIMISTIC_WRITE) } returns run
        every { runs.update(any<GithubImportRun>()) } answers { firstArg() }

        store.addToRun(99, RunDelta(3, 0, 3, 0, 0, emptyList()))

        assertThat(run.status).isEqualTo(GithubImportStatus.FAILURE)
    }
}
