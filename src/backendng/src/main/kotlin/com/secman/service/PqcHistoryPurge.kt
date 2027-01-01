package com.secman.service

import com.secman.repository.IntegrationRepository
import io.micronaut.context.annotation.Requires
import io.micronaut.context.annotation.Value
import io.micronaut.scheduling.annotation.Scheduled
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant

/** Daily removal of ended PQC status periods older than the configured history. */
@Singleton
@Requires(notEnv = ["cli"])
open class PqcHistoryPurge(
    private val repository: IntegrationRepository,
    @Value("\${secman.pqc.history-days:730}") private val historyDays: Long
) {
    private val log = LoggerFactory.getLogger(PqcHistoryPurge::class.java)

    /** Scheduled entry point. */
    @Scheduled(cron = "0 20 3 * * *")
    @Transactional
    open fun purge() {
        // A non-positive setting would erase the whole history, so it is read as one day.
        val removed = repository.deletePqcPeriodsEndedBefore(Instant.now().minus(Duration.ofDays(historyDays.coerceAtLeast(1))))
        if (removed > 0) log.info("PQC status periods purged: rows={} historyDays={}", removed, historyDays)
    }
}
