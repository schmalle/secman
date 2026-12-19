package com.secman.scheduler

import com.secman.service.GithubWebhookSettings
import com.secman.service.GithubWebhookWorker
import io.micronaut.scheduling.annotation.Scheduled
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory

/**
 * Fires the webhook worker every few seconds. Does nothing while webhooks are off, so a deployment
 * that never enables them runs no query. Every backend instance fires; the worker's guarded claim
 * lets exactly one of them take each delivery.
 */
@Singleton
open class GithubWebhookDrainScheduler(
    private val worker: GithubWebhookWorker,
    private val settings: GithubWebhookSettings
) {
    private val logger = LoggerFactory.getLogger(GithubWebhookDrainScheduler::class.java)

    /** One scheduled pass; never throws so the next one still fires. */
    @Scheduled(fixedDelay = "\${secman.github.webhooks.drain-interval:10s}", initialDelay = "30s")
    open fun drain() {
        if (!settings.enabled) return
        try {
            val result = worker.drain()
            if (result.claimed > 0 || result.purged > 0 || result.requeued > 0) {
                logger.info("GitHub webhook drain: {}", result)
            }
        } catch (e: Exception) {
            logger.error("GitHub webhook drain failed", e)
        }
    }
}
