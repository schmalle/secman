package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.GithubImportRun
import com.secman.domain.GithubImportStatus
import com.secman.domain.GithubImportTrigger
import com.secman.repository.GithubImportRunRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.Optional
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Run lifecycle, lease handling and status mapping of the import coordinator, with every collaborator mocked. */
class GithubImportCoordinatorTest {

    private lateinit var runs: GithubImportRunRepository
    private lateinit var lease: GithubImportLeaseService
    private lateinit var importer: GithubRepoImportService
    private lateinit var hook: GithubPostImportHook
    private lateinit var coordinator: GithubImportCoordinator
    private val executor = Executors.newSingleThreadExecutor()
    private val mapper = ObjectMapper()
    private val stored = mutableMapOf<Long, GithubImportRun>()

    @BeforeEach
    fun setUp() {
        runs = mockk()
        lease = mockk()
        importer = mockk()
        hook = mockk(relaxed = true)
        coordinator = GithubImportCoordinator(runs, lease, importer, hook, mapper, executor)
        stored.clear()
        every { importer.hasEnabledConnection() } returns true
        every { runs.save(any<GithubImportRun>()) } answers {
            firstArg<GithubImportRun>().also { it.id = 11; stored[11] = it }
        }
        every { runs.update(any<GithubImportRun>()) } answers { firstArg() }
        every { runs.findById(any<Long>()) } answers { Optional.ofNullable(stored[firstArg<Long>()]) }
        every { runs.findByStatus(GithubImportStatus.RUNNING) } returns emptyList()
        every { runs.deleteById(any<Long>()) } returns Unit
        every { lease.tryAcquire(11) } returns "holder-11"
        every { lease.release(any()) } returns Unit
        every { lease.renew(any()) } returns true
    }

    private fun result(
        discovered: Int = 3, errors: List<String> = emptyList(), rateLimited: Boolean = false, failed: Int = 0
    ) = GithubRepoImportService.ImportResult(
        reposDiscovered = discovered, reposNew = discovered, reposUpdated = 0, totalCritical = 1, totalHigh = 2,
        reposWithAlertsDisabled = emptyList(), errors = errors, importedAt = Instant.now(),
        totalMedium = 3, totalLow = 4, reposRemoved = 1, rateLimited = rateLimited,
        reposOk = discovered - failed, reposFailed = failed
    )

    @Test
    fun `a clean run ends SUCCESS with totals, releases the lease and calls the hook`() {
        every { importer.importRepositories(any()) } returns result()

        val outcome = coordinator.runSync(GithubImportTrigger.CLI, "alice@example.com")

        val done = (outcome as GithubImportCoordinator.SyncOutcome.Completed).run
        assertThat(done.status).isEqualTo("SUCCESS")
        assertThat(done.reposSeen).isEqualTo(3)
        assertThat(done.alertsOpen).isEqualTo(10)
        assertThat(done.reposRemoved).isEqualTo(1)
        assertThat(done.trigger).isEqualTo("CLI")
        assertThat(done.actor).isEqualTo("alice@example.com")
        verifyOrder { runs.update(any<GithubImportRun>()); hook.afterImport(any()); lease.release("holder-11") }
    }

    @Test
    fun `a rate-limited run ends PARTIAL and keeps the flag`() {
        every { importer.importRepositories(any()) } returns result(rateLimited = true, failed = 1, errors = listOf("stopped"))

        val done = (coordinator.runSync(GithubImportTrigger.SCHEDULER, "scheduler") as GithubImportCoordinator.SyncOutcome.Completed).run

        assertThat(done.status).isEqualTo("PARTIAL")
        assertThat(done.rateLimited).isTrue()
        assertThat(done.errors).containsExactly("stopped")
        verify { hook.afterImport(any()) }
    }

    @Test
    fun `errors and nothing discovered is FAILURE and skips the hook`() {
        every { importer.importRepositories(any()) } returns result(discovered = 0, errors = listOf("connection failed"))

        val done = (coordinator.runSync(GithubImportTrigger.CLI, "a") as GithubImportCoordinator.SyncOutcome.Completed).run

        assertThat(done.status).isEqualTo("FAILURE")
        verify(exactly = 0) { hook.afterImport(any()) }
    }

    @Test
    fun `an exception marks the run FAILURE, releases the lease and is rethrown`() {
        every { importer.importRepositories(any()) } throws RuntimeException("boom\nsecond line")

        assertThatThrownBy { coordinator.runSync(GithubImportTrigger.CLI, "a") }.hasMessageContaining("boom")

        val run = stored.getValue(11)
        assertThat(run.status).isEqualTo(GithubImportStatus.FAILURE)
        assertThat(run.errors).doesNotContain("\n")
        verify { lease.release("holder-11") }
    }

    @Test
    fun `a busy lease discards the new run row and reports the running run`() {
        every { lease.tryAcquire(11) } returns null
        every { lease.runningRunId() } returns 4L

        val outcome = coordinator.runSync(GithubImportTrigger.UI, "a")

        assertThat(outcome).isEqualTo(GithubImportCoordinator.SyncOutcome.Busy(4L))
        verify { runs.deleteById(11L) }
        verify(exactly = 0) { importer.importRepositories(any()) }
    }

    @Test
    fun `without an enabled connection no run is recorded`() {
        every { importer.hasEnabledConnection() } returns false

        assertThatThrownBy { coordinator.runSync(GithubImportTrigger.CLI, "a") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("No enabled GitHub App connection")
        verify(exactly = 0) { runs.save(any<GithubImportRun>()) }
    }

    @Test
    fun `a run abandoned by a dead process is failed when the lease is taken over`() {
        val stale = GithubImportRun(id = 3, status = GithubImportStatus.RUNNING)
        every { runs.findByStatus(GithubImportStatus.RUNNING) } returns listOf(stale)
        every { importer.importRepositories(any()) } returns result()

        coordinator.runSync(GithubImportTrigger.SCHEDULER, "scheduler")

        assertThat(stale.status).isEqualTo(GithubImportStatus.FAILURE)
        assertThat(stale.errors).contains("abandoned")
    }

    @Test
    fun `startAsync answers at once and the import finishes on the executor`() {
        every { importer.importRepositories(any()) } returns result()

        val started = coordinator.startAsync(GithubImportTrigger.MCP, "bot@example.com")

        assertThat(started).isEqualTo(GithubImportCoordinator.Start.Started(11))
        executor.submit(Callable { }).get(10, TimeUnit.SECONDS)
        assertThat(stored.getValue(11).status).isEqualTo(GithubImportStatus.SUCCESS)
        verify { lease.release("holder-11") }
    }

    @Test
    fun `startAsync reports the running run while the lease is held`() {
        every { lease.tryAcquire(11) } returns null
        every { lease.runningRunId() } returns 2L

        assertThat(coordinator.startAsync(GithubImportTrigger.UI, "a")).isEqualTo(GithubImportCoordinator.Start.Busy(2L))
    }

    @Test
    fun `a failing hook does not change the run status`() {
        every { importer.importRepositories(any()) } returns result()
        every { hook.afterImport(any()) } throws RuntimeException("hook")

        val done = (coordinator.runSync(GithubImportTrigger.CLI, "a") as GithubImportCoordinator.SyncOutcome.Completed).run

        assertThat(done.status).isEqualTo("SUCCESS")
    }

    @Test
    fun `the heartbeat handed to the importer does not touch the lease within the first minute`() {
        val progress = slot<GithubImportProgress>()
        every { importer.importRepositories(capture(progress)) } answers {
            // Within the first minute nothing is renewed, so the importer is never slowed down.
            assertThat(progress.captured.heartbeat()).isTrue()
            result()
        }
        coordinator.runSync(GithubImportTrigger.CLI, "a")
        verify(exactly = 0) { lease.renew(any()) }
    }

    @Test
    fun `errors are bounded to 200 sanitised entries`() {
        val many = (1..250).map { "repo$it: failed\r\nwith detail" }
        every { importer.importRepositories(any()) } returns result(errors = many, failed = 250)

        val done = (coordinator.runSync(GithubImportTrigger.CLI, "a") as GithubImportCoordinator.SyncOutcome.Completed).run

        assertThat(done.errors).hasSize(200)
        assertThat(done.errors.last()).contains("more errors omitted")
        assertThat(done.errors).noneMatch { it.contains("\n") || it.contains("\r") }
    }

    @Test
    fun `status mapping`() {
        assertThat(GithubImportCoordinator.statusOf(result())).isEqualTo(GithubImportStatus.SUCCESS)
        assertThat(GithubImportCoordinator.statusOf(result(failed = 1))).isEqualTo(GithubImportStatus.PARTIAL)
        assertThat(GithubImportCoordinator.statusOf(result(rateLimited = true))).isEqualTo(GithubImportStatus.PARTIAL)
        assertThat(GithubImportCoordinator.statusOf(result(errors = listOf("x")))).isEqualTo(GithubImportStatus.PARTIAL)
        assertThat(GithubImportCoordinator.statusOf(result(discovered = 0, errors = listOf("x")))).isEqualTo(GithubImportStatus.FAILURE)
    }
}
