package com.secman.service

import com.secman.domain.GithubImportLease
import com.secman.repository.GithubImportLeaseRepository
import io.micronaut.context.annotation.Value
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * The cross-instance lock around the GitHub import. One conditional UPDATE acquires it, so of two
 * backend pods (or a scheduled and a manual trigger) exactly one wins. The holder is renewed while
 * the import runs and released in a `finally`; a crashed holder simply stops renewing and the lease
 * expires after `secman.github.import.lease-ttl`.
 */
@Singleton
open class GithubImportLeaseService(
    private val repository: GithubImportLeaseRepository,
    @Value("\${secman.github.import.lease-ttl:2h}") private val ttl: Duration = Duration.ofHours(2)
) {
    private val logger = LoggerFactory.getLogger(GithubImportLeaseService::class.java)

    /** Identifies this backend process; two pods never share it. */
    private val processId = UUID.randomUUID().toString().take(8)

    /** The holder string stored on the lease: process id plus run id. */
    open fun holderFor(runId: Long): String = "proc-$processId/run-$runId"

    /** Takes the lease for [runId]; returns the holder string, or null when someone else holds it. */
    open fun tryAcquire(runId: Long): String? {
        val holder = holderFor(runId)
        if (acquire(holder, runId)) return holder
        // Defensive: the row is seeded by V322; recreate it if an operator removed it.
        if (repository.findByName(GithubImportLease.LEASE_NAME).isEmpty) {
            try {
                repository.save(GithubImportLease())
            } catch (e: Exception) {
                logger.debug("GitHub import lease row was created concurrently")
            }
            if (acquire(holder, runId)) return holder
        }
        return null
    }

    private fun acquire(holder: String, runId: Long): Boolean {
        val now = Instant.now()
        return repository.acquire(GithubImportLease.LEASE_NAME, holder, runId, now.plus(ttl), now) == 1
    }

    /** Pushes the expiry out by one TTL; false when the lease is no longer held by [holder]. */
    open fun renew(holder: String): Boolean =
        repository.renew(GithubImportLease.LEASE_NAME, holder, Instant.now().plus(ttl)) == 1

    /** Frees the lease if [holder] still owns it; a lease lost to expiry is left to its new owner. */
    open fun release(holder: String) {
        repository.release(GithubImportLease.LEASE_NAME, holder)
    }

    /** The run that currently holds an unexpired lease, or null. */
    open fun runningRunId(): Long? {
        val lease = repository.findByName(GithubImportLease.LEASE_NAME).orElse(null) ?: return null
        val until = lease.lockedUntil ?: return null
        return if (until.isAfter(Instant.now())) lease.runId else null
    }
}
