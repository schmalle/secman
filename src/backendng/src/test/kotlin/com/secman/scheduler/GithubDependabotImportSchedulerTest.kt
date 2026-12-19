package com.secman.scheduler

import com.secman.domain.GithubImportTrigger
import com.secman.dto.GithubImportRunDto
import com.secman.service.GithubImportCoordinator
import com.secman.service.GithubImportCoordinator.SyncOutcome
import com.secman.service.GithubRepoImportService
import io.micronaut.scheduling.annotation.Scheduled
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.Test
import java.time.Instant

/** The scheduled import only runs when enabled, shares the lease and never throws out of the cron method. */
class GithubDependabotImportSchedulerTest {

    private val coordinator = mockk<GithubImportCoordinator>()

    private fun completed() = SyncOutcome.Completed(
        GithubImportRunDto(1, "SCHEDULER", "scheduler", Instant.now(), Instant.now(), "SUCCESS", 1, 1, 0, 0, 0, false, emptyList()),
        GithubRepoImportService.ImportResult(1, 1, 0, 0, 0, emptyList(), emptyList(), Instant.now())
    )

    @Test
    fun `does nothing unless enabled`() {
        GithubDependabotImportScheduler(coordinator, false).runScheduledImport()
        verify(exactly = 0) { coordinator.runSync(any(), any()) }
    }

    @Test
    fun `runs as the scheduler when enabled`() {
        every { coordinator.runSync(GithubImportTrigger.SCHEDULER, "scheduler") } returns completed()
        GithubDependabotImportScheduler(coordinator, true).runScheduledImport()
        verify { coordinator.runSync(GithubImportTrigger.SCHEDULER, "scheduler") }
    }

    @Test
    fun `skips quietly when another instance holds the lease`() {
        every { coordinator.runSync(any(), any()) } returns SyncOutcome.Busy(9)
        assertThatCode { GithubDependabotImportScheduler(coordinator, true).runScheduledImport() }.doesNotThrowAnyException()
    }

    @Test
    fun `never throws out of the scheduled method`() {
        every { coordinator.runSync(any(), any()) } throws RuntimeException("db down")
        assertThatCode { GithubDependabotImportScheduler(coordinator, true).runScheduledImport() }.doesNotThrowAnyException()

        every { coordinator.runSync(any(), any()) } throws IllegalStateException("No enabled GitHub App connection")
        assertThatCode { GithubDependabotImportScheduler(coordinator, true).runScheduledImport() }.doesNotThrowAnyException()
    }

    @Test
    fun `cron is configurable with a daily default`() {
        val cron = GithubDependabotImportScheduler::class.java.getMethod("runScheduledImport")
            .getAnnotation(Scheduled::class.java).cron
        assertThat(cron).isEqualTo("\${secman.github.import.cron:0 40 5 * * ?}")
    }
}
