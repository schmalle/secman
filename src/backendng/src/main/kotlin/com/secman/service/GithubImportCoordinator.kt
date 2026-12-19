package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.GithubImportRun
import com.secman.domain.GithubImportStatus
import com.secman.domain.GithubImportTrigger
import com.secman.dto.GithubImportRunDto
import com.secman.repository.GithubImportRunRepository
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.micronaut.scheduling.TaskExecutors
import jakarta.inject.Named
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.time.Instant
import java.util.concurrent.ExecutorService

/**
 * Starts and records GitHub import runs. Every trigger (scheduler, REST, CLI, MCP) goes through
 * here: the cross-instance lease is taken first, a run row records the outcome, and the existing
 * [GithubRepoImportService] does the work. Run rows are written in short repository calls; no HTTP
 * call to GitHub happens inside a database transaction.
 */
@Singleton
open class GithubImportCoordinator(
    private val runRepository: GithubImportRunRepository,
    private val leaseService: GithubImportLeaseService,
    private val importService: GithubRepoImportService,
    private val postImportHook: GithubPostImportHook,
    private val objectMapper: ObjectMapper,
    @Named(TaskExecutors.IO) private val executor: ExecutorService
) {
    private val logger = LoggerFactory.getLogger(GithubImportCoordinator::class.java)

    /** Outcome of [startAsync]. */
    sealed interface Start {
        /** The run was recorded and the import is running in the background. */
        data class Started(val runId: Long) : Start
        /** The lease is held; [runningRunId] is the run that holds it, when known. */
        data class Busy(val runningRunId: Long?) : Start
    }

    /** Outcome of [runSync]. */
    sealed interface SyncOutcome {
        /** The import ran on this thread and the run row holds its outcome. */
        data class Completed(val run: GithubImportRunDto, val result: GithubRepoImportService.ImportResult) : SyncOutcome
        /** Another run holds the lease; nothing ran. */
        data class Busy(val runningRunId: Long?) : SyncOutcome
    }

    /** A run row plus the lease holder that protects it. */
    private class Begun(val run: GithubImportRun, val holder: String)

    /** Renews the lease at most once a minute; false once the lease has been lost. */
    private inner class Heartbeat(private val holder: String) : GithubImportProgress {
        private var lastRenewal = System.currentTimeMillis()

        override fun heartbeat(): Boolean {
            val now = System.currentTimeMillis()
            if (now - lastRenewal < RENEW_INTERVAL_MILLIS) return true
            lastRenewal = now
            return try {
                leaseService.renew(holder)
            } catch (e: Exception) {
                logger.warn("GitHub import lease renewal failed, continuing: {}", e.message)
                true
            }
        }
    }

    /**
     * Takes the lease and returns at once; the import continues on the IO executor.
     *
     * @throws IllegalStateException when no connection is enabled
     */
    open fun startAsync(trigger: GithubImportTrigger, actor: String?): Start {
        val begun = begin(trigger, actor) ?: return Start.Busy(runningRunId())
        try {
            executor.submit {
                try {
                    runUnderLease(begun)
                } catch (e: Exception) {
                    logger.warn("GitHub import run {} ended with an error: {}", begun.run.id, e.message)
                }
            }
        } catch (e: Exception) {
            fail(begun.run, e)
            leaseService.release(begun.holder)
            throw e
        }
        return Start.Started(begun.run.id!!)
    }

    /**
     * Runs the import on the calling thread under the lease.
     *
     * @throws IllegalStateException when no connection is enabled (before any run is recorded)
     */
    open fun runSync(trigger: GithubImportTrigger, actor: String?): SyncOutcome {
        val begun = begin(trigger, actor) ?: return SyncOutcome.Busy(runningRunId())
        val result = runUnderLease(begun)
        return SyncOutcome.Completed(toDto(runRepository.findById(begun.run.id!!).orElse(begun.run)), result)
    }

    open fun getRun(id: Long): GithubImportRunDto? = runRepository.findById(id).map { toDto(it) }.orElse(null)

    open fun latestRun(): GithubImportRunDto? =
        runRepository.findAllOrderByStartedAtDesc(Pageable.from(0, 1)).content.firstOrNull()?.let { toDto(it) }

    open fun listRuns(page: Int, size: Int): Page<GithubImportRunDto> =
        runRepository.findAllOrderByStartedAtDesc(Pageable.from(page.coerceAtLeast(0), size.coerceIn(1, MAX_PAGE_SIZE)))
            .map { toDto(it) }

    private fun begin(trigger: GithubImportTrigger, actor: String?): Begun? {
        check(importService.hasEnabledConnection()) { NO_CONNECTION_MESSAGE }
        val cleanActor = sanitizeLine(actor, MAX_ACTOR_LENGTH)
        val run = runRepository.save(GithubImportRun(trigger = trigger, actor = cleanActor))
        val holder = leaseService.tryAcquire(run.id!!)
        if (holder == null) {
            runRepository.deleteById(run.id!!)
            logger.info("GitHub import not started, another run holds the lease: trigger={} actor={}", trigger, cleanActor)
            return null
        }
        failAbandonedRuns(run.id!!)
        logger.info("AUDIT: operation=GITHUB_IMPORT_STARTED, actor={}, trigger={}, runId={}", cleanActor, trigger, run.id)
        return Begun(run, holder)
    }

    /** Runs left RUNNING by a process that died: its lease expired, which is how we got ours. */
    private fun failAbandonedRuns(ownRunId: Long) {
        runRepository.findByStatus(GithubImportStatus.RUNNING).filter { it.id != ownRunId }.forEach {
            it.status = GithubImportStatus.FAILURE
            it.finishedAt = Instant.now()
            it.errors = encodeErrors(listOf("abandoned: the process running it stopped before it finished"))
            runRepository.update(it)
        }
    }

    private fun runUnderLease(begun: Begun): GithubRepoImportService.ImportResult {
        try {
            val result = importService.importRepositories(Heartbeat(begun.holder))
            finish(begun.run, result)
            runHook(begun.run)
            return result
        } catch (e: Exception) {
            fail(begun.run, e)
            throw e
        } finally {
            try {
                leaseService.release(begun.holder)
            } catch (e: Exception) {
                logger.warn("Releasing the GitHub import lease failed (it expires on its own): {}", e.message)
            }
        }
    }

    private fun finish(run: GithubImportRun, result: GithubRepoImportService.ImportResult) {
        run.status = statusOf(result)
        run.finishedAt = Instant.now()
        run.reposSeen = result.reposDiscovered
        run.reposOk = result.reposOk
        run.reposFailed = result.reposFailed
        run.reposRemoved = result.reposRemoved
        run.alertsOpen = result.totalCritical + result.totalHigh + result.totalMedium + result.totalLow
        run.rateLimited = result.rateLimited
        run.errors = encodeErrors(result.errors)
        runRepository.update(run)
        logger.info(
            "AUDIT: operation=GITHUB_IMPORT_FINISHED, actor={}, trigger={}, runId={}, outcome={}, seen={}, failed={}, rateLimited={}",
            run.actor, run.trigger, run.id, run.status, run.reposSeen, run.reposFailed, run.rateLimited
        )
    }

    private fun fail(run: GithubImportRun, e: Exception) {
        try {
            run.status = GithubImportStatus.FAILURE
            run.finishedAt = Instant.now()
            run.errors = encodeErrors(listOf(e.message ?: "import failed"))
            runRepository.update(run)
            logger.warn("AUDIT: operation=GITHUB_IMPORT_FINISHED, actor={}, trigger={}, runId={}, outcome=FAILURE", run.actor, run.trigger, run.id)
        } catch (inner: Exception) {
            logger.error("Could not record the failure of GitHub import run {}", run.id, inner)
        }
    }

    private fun runHook(run: GithubImportRun) {
        if (run.status == GithubImportStatus.FAILURE) return
        try {
            postImportHook.afterImport(run)
        } catch (e: Exception) {
            logger.warn("GitHub post-import hook failed for run {}: {}", run.id, e.message)
        }
    }

    private fun runningRunId(): Long? =
        leaseService.runningRunId() ?: runRepository.findByStatus(GithubImportStatus.RUNNING).maxOfOrNull { it.id ?: 0 }

    private fun toDto(run: GithubImportRun): GithubImportRunDto = GithubImportRunDto.of(run, decodeErrors(run.errors))

    private fun encodeErrors(errors: List<String>): String {
        val clean = errors.map { sanitizeLine(it, MAX_ERROR_LENGTH) ?: "" }.filter { it.isNotEmpty() }
        val kept = if (clean.size > MAX_ERRORS) clean.take(MAX_ERRORS - 1) + "… ${clean.size - MAX_ERRORS + 1} more errors omitted" else clean
        return objectMapper.writeValueAsString(kept)
    }

    private fun decodeErrors(json: String?): List<String> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            objectMapper.readValue(json, Array<String>::class.java).toList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    companion object {
        const val NO_CONNECTION_MESSAGE = "No enabled GitHub App connection — configure one under Admin → GitHub App"
        const val MAX_PAGE_SIZE = 100
        private const val RENEW_INTERVAL_MILLIS = 60_000L
        private const val MAX_ERRORS = 200
        private const val MAX_ERROR_LENGTH = 300
        private const val MAX_ACTOR_LENGTH = 255

        /** SUCCESS, PARTIAL (anything skipped, failed or rate-limited) or FAILURE (errors and nothing read). */
        fun statusOf(result: GithubRepoImportService.ImportResult): GithubImportStatus = when {
            result.errors.isNotEmpty() && result.reposDiscovered == 0 -> GithubImportStatus.FAILURE
            result.rateLimited || result.reposFailed > 0 || result.errors.isNotEmpty() -> GithubImportStatus.PARTIAL
            else -> GithubImportStatus.SUCCESS
        }

        /** One bounded line without control characters (log forging, stored text). */
        fun sanitizeLine(text: String?, max: Int): String? =
            text?.replace(Regex("[\\p{Cntrl}]+"), " ")?.trim()?.take(max)?.takeIf { it.isNotEmpty() }
    }
}
