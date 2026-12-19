package com.secman.repository

import com.secman.domain.GithubCollectorReport
import io.micronaut.data.annotation.Query
import io.micronaut.data.annotation.Repository
import io.micronaut.data.jpa.repository.JpaRepository
import java.time.Instant

/** What each collector run reported; the unique key is the idempotency control. */
@Repository
interface GithubCollectorReportRepository : JpaRepository<GithubCollectorReport, Long> {

    fun existsByScannerIdAndInstanceAndCollectedAtAndGithubRepoId(scannerId: Long, instance: String, collectedAt: Instant, githubRepoId: Long): Boolean

    /** Lower-case owner logins that appear in the run: removal is limited to them (an --org-filtered run is complete for its orgs only). */
    @Query("SELECT DISTINCT LOWER(r.ownerLogin) FROM GithubCollectorReport r WHERE r.scannerId = :scannerId AND r.instance = :instance AND r.collectedAt = :collectedAt")
    fun findOwnerLogins(scannerId: Long, instance: String, collectedAt: Instant): List<String>

    /** Retention: the rows only matter while a run's pages can still arrive or be replayed. */
    @Query("DELETE FROM GithubCollectorReport r WHERE r.createdAt < :cutoff")
    fun deleteOlderThan(cutoff: Instant): Int
}
