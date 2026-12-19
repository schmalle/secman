package com.secman.repository

import com.secman.domain.GithubImportLease
import io.micronaut.data.annotation.Query
import io.micronaut.data.annotation.Repository
import io.micronaut.data.jpa.repository.JpaRepository
import java.time.Instant
import java.util.Optional

/**
 * The single lease row. Every state change is one conditional UPDATE, so two instances racing for
 * it cannot both win: the database serialises the row and only one statement matches the WHERE.
 */
@Repository
interface GithubImportLeaseRepository : JpaRepository<GithubImportLease, Long> {

    fun findByName(name: String): Optional<GithubImportLease>

    /** Takes the lease when it is free or expired; returns the number of rows changed (1 = acquired). */
    @Query(
        """UPDATE GithubImportLease l SET l.holder = :holder, l.runId = :runId, l.lockedUntil = :until
           WHERE l.name = :name AND (l.lockedUntil IS NULL OR l.lockedUntil < :now)"""
    )
    fun acquire(name: String, holder: String, runId: Long?, until: Instant, now: Instant): Int

    /** Extends the lease, but only for the holder that still owns it. */
    @Query(
        """UPDATE GithubImportLease l SET l.lockedUntil = :until
           WHERE l.name = :name AND l.holder = :holder AND l.lockedUntil IS NOT NULL"""
    )
    fun renew(name: String, holder: String, until: Instant): Int

    /** Records the run id once the run row exists; holder-checked like [renew]. */
    @Query("UPDATE GithubImportLease l SET l.runId = :runId WHERE l.name = :name AND l.holder = :holder")
    fun attachRun(name: String, holder: String, runId: Long): Int

    /** Frees the lease, but only for its holder. */
    @Query(
        """UPDATE GithubImportLease l SET l.holder = NULL, l.runId = NULL, l.lockedUntil = NULL
           WHERE l.name = :name AND l.holder = :holder"""
    )
    fun release(name: String, holder: String): Int
}
