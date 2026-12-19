package com.secman.repository

import com.secman.domain.GithubRepoFindingSnapshot
import io.micronaut.data.annotation.Query
import io.micronaut.data.annotation.Repository
import io.micronaut.data.jpa.repository.JpaRepository
import java.time.Instant
import java.util.Optional

/**
 * Per-import finding-count history. The 30-day non-decrease alert uses the
 * newest snapshot at least `thresholdDays` old as its baseline.
 */
@Repository
interface GithubRepoFindingSnapshotRepository : JpaRepository<GithubRepoFindingSnapshot, Long> {

    /** Baseline for the non-decrease check: newest snapshot at or before [cutoff]. */
    fun findFirstByGithubRepositoryIdAndSnapshotAtLessThanEqualOrderBySnapshotAtDesc(
        githubRepositoryId: Long,
        cutoff: Instant
    ): Optional<GithubRepoFindingSnapshot>

    /**
     * Baselines for many repos in one query: per repo, the newest snapshot at or before [cutoff].
     * A tie on `snapshotAt` can return two rows for one repo; the caller keeps the highest id.
     */
    @Query(
        """SELECT s FROM GithubRepoFindingSnapshot s WHERE s.githubRepositoryId IN (:repoIds)
           AND s.snapshotAt = (SELECT MAX(s2.snapshotAt) FROM GithubRepoFindingSnapshot s2
                               WHERE s2.githubRepositoryId = s.githubRepositoryId AND s2.snapshotAt <= :cutoff)"""
    )
    fun findBaselines(repoIds: Collection<Long>, cutoff: Instant): List<GithubRepoFindingSnapshot>
}
