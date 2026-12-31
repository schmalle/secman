package com.secman.service

import com.secman.dto.PqcSendRequest
import io.micronaut.context.annotation.Requires
import io.micronaut.context.annotation.Value
import io.micronaut.scheduling.annotation.Scheduled
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory

/** Daily owner mail, off unless `secman.pqc.owner-mail.enabled` is set. */
@Singleton
@Requires(notEnv = ["cli"])
open class PqcOwnerMailScheduler(
    private val mail: PqcOwnerMailService,
    @Value("\${secman.pqc.owner-mail.enabled:false}") private val enabled: Boolean
) {
    private val log = LoggerFactory.getLogger(PqcOwnerMailScheduler::class.java)

    /** Scheduled entry point; a failure is logged and swallowed so the scheduler keeps running. */
    @Scheduled(cron = "\${secman.pqc.owner-mail.cron:0 50 6 * * *}")
    open fun run() {
        if (!enabled) return
        try {
            mail.send(PqcSendRequest(dryRun = false), "scheduler")
        } catch (e: Exception) {
            log.warn("Scheduled PQC owner mail failed ({})", e.javaClass.simpleName)
        }
    }
}
