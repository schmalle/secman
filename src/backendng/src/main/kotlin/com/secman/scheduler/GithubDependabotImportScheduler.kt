package com.secman.scheduler

import com.secman.domain.GithubImportTrigger
import com.secman.service.GithubImportCoordinator
import com.secman.service.GithubImportCoordinator.SyncOutcome
import io.micronaut.context.annotation.Value
import io.micronaut.scheduling.annotation.Scheduled
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory

/**
 * Scheduled GitHub import (repositories and open Dependabot alerts of every enabled connection).
 * Off unless `secman.github.import.enabled=true` (env `SECMAN_GITHUB_IMPORT_ENABLED`). Every backend
 * instance fires, but the import lease lets exactly one of them work; the others log and return.
 * The cron is `secman.github.import.cron` (default 05:40 daily).
 */
@Singleton
open class GithubDependabotImportScheduler(
    private val coordinator: GithubImportCoordinator,
    @Value("\${secman.github.import.enabled:false}") private val enabled: Boolean
) {
    private val logger = LoggerFactory.getLogger(GithubDependabotImportScheduler::class.java)

    /** Never throws: a failed night must not stop the next one from being scheduled. */
    @Scheduled(cron = "\${secman.github.import.cron:0 40 5 * * ?}")
    open fun runScheduledImport() {
        if (!enabled) {
            logger.debug("GitHub scheduled import is disabled (secman.github.import.enabled=false)")
            return
        }
        try {
            when (val outcome = coordinator.runSync(GithubImportTrigger.SCHEDULER, "scheduler")) {
                is SyncOutcome.Completed -> logger.info(
                    "GitHub scheduled import finished: runId={} status={} repos={} failed={} rateLimited={}",
                    outcome.run.id, outcome.run.status, outcome.run.reposSeen, outcome.run.reposFailed, outcome.run.rateLimited
                )
                is SyncOutcome.Busy ->
                    logger.info("GitHub scheduled import skipped: run {} holds the import lease", outcome.runningRunId)
            }
        } catch (e: IllegalStateException) {
            logger.info("GitHub scheduled import skipped: {}", e.message)
        } catch (e: Exception) {
            logger.error("GitHub scheduled import failed", e)
        }
    }
}
