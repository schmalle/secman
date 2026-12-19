package com.secman.repository

import com.secman.domain.GithubRepository
import io.micronaut.data.annotation.Query
import io.micronaut.data.annotation.Repository
import io.micronaut.data.jpa.repository.JpaRepository
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import java.util.Optional

/**
 * Repository for imported GitHub repositories. The import upserts by the
 * instance plus numeric [GithubRepository.githubRepoId] (rename-safe).
 * A reused name must never replace a different repository's identity.
 */
@Repository
interface GithubRepositoryRepository : JpaRepository<GithubRepository, Long> {
    fun findByGithubInstanceAndGithubRepoId(githubInstance: String, githubRepoId: Long): Optional<GithubRepository>

    /** Batch read by id for on-demand owner discovery. */
    fun findByIdIn(ids: Collection<Long>): List<GithubRepository>

    fun findByGithubRepoId(githubRepoId: Long): Optional<GithubRepository>

    fun findByFullName(fullName: String): Optional<GithubRepository>

    fun findByFullNameContainingIgnoreCaseOrOwnerContainingIgnoreCaseOrOwnerEmailContainingIgnoreCase(
        fullName: String,
        owner: String,
        ownerEmail: String,
        pageable: Pageable
    ): Page<GithubRepository>

    fun findByOwnerIgnoreCase(owner: String): List<GithubRepository>

    /** One page of the repos whose notification address matches (case-insensitive); bound parameter only. */
    fun findByOwnerEmailIgnoreCase(ownerEmail: String, pageable: Pageable): Page<GithubRepository>

    fun countByOwnerIgnoreCase(owner: String): Long

    /** Repos with no notification email set yet — candidates for owner-email auto-discovery. */
    fun findByOwnerEmailIsNull(): List<GithubRepository>

    /** Repos of one connection with no notification email set (owner discovery runs per connection). */
    fun findByOwnerEmailIsNullAndGithubConnectionId(githubConnectionId: Long): List<GithubRepository>

    @Query("SELECT COALESCE(SUM(r.criticalCount), 0) FROM GithubRepository r WHERE r.removedAt IS NULL")
    fun sumCriticalCount(): Long

    @Query("SELECT COALESCE(SUM(r.highCount), 0) FROM GithubRepository r WHERE r.removedAt IS NULL")
    fun sumHighCount(): Long

    @Query("SELECT COUNT(r) FROM GithubRepository r WHERE r.removedAt IS NULL")
    fun countActive(): Long

    /**
     * One page for the inventory views. Empty strings mean "no filter" (a bound parameter either way):
     * [instance] exact web host, [status] an alerts status, [search] a lower-cased `%term%` pattern
     * over full name, owner and owner email. [unownedOnly] keeps repos without a notification email,
     * [minSeverityRank] is 0 (all) or 1..4 for low..critical, [includeRemoved] adds repos a complete
     * listing no longer contained.
     */
    @Query(
        value = """
            SELECT r FROM GithubRepository r
            WHERE (:includeRemoved = true OR r.removedAt IS NULL)
            AND (:instance = '' OR r.githubInstance = :instance)
            AND (:status = '' OR r.alertsStatus = :status)
            AND (:unownedOnly = false OR r.unowned = true)
            AND (:minSeverityRank = 0
                OR (:minSeverityRank = 4 AND r.criticalCount > 0)
                OR (:minSeverityRank = 3 AND (r.criticalCount > 0 OR r.highCount > 0))
                OR (:minSeverityRank = 2 AND (r.criticalCount > 0 OR r.highCount > 0 OR r.mediumCount > 0))
                OR (:minSeverityRank = 1 AND (r.criticalCount > 0 OR r.highCount > 0 OR r.mediumCount > 0 OR r.lowCount > 0)))
            AND (:search = '' OR LOWER(r.fullName) LIKE :search OR LOWER(r.owner) LIKE :search
                OR LOWER(COALESCE(r.ownerEmail, '')) LIKE :search OR LOWER(COALESCE(r.recipients, '')) LIKE :search)
        """,
        countQuery = """
            SELECT COUNT(r) FROM GithubRepository r
            WHERE (:includeRemoved = true OR r.removedAt IS NULL)
            AND (:instance = '' OR r.githubInstance = :instance)
            AND (:status = '' OR r.alertsStatus = :status)
            AND (:unownedOnly = false OR r.unowned = true)
            AND (:minSeverityRank = 0
                OR (:minSeverityRank = 4 AND r.criticalCount > 0)
                OR (:minSeverityRank = 3 AND (r.criticalCount > 0 OR r.highCount > 0))
                OR (:minSeverityRank = 2 AND (r.criticalCount > 0 OR r.highCount > 0 OR r.mediumCount > 0))
                OR (:minSeverityRank = 1 AND (r.criticalCount > 0 OR r.highCount > 0 OR r.mediumCount > 0 OR r.lowCount > 0)))
            AND (:search = '' OR LOWER(r.fullName) LIKE :search OR LOWER(r.owner) LIKE :search
                OR LOWER(COALESCE(r.ownerEmail, '')) LIKE :search OR LOWER(COALESCE(r.recipients, '')) LIKE :search)
        """
    )
    fun search(
        instance: String,
        status: String,
        unownedOnly: Boolean,
        minSeverityRank: Int,
        search: String,
        includeRemoved: Boolean,
        pageable: Pageable
    ): Page<GithubRepository>

    /**
     * Owner-discovery candidates of one connection after [afterId] (keyset, ascending): repositories that
     * were never resolved, were pushed since the last resolution, or whose resolution is older than
     * [refreshBefore]. Archived and removed repositories are left alone.
     */
    @Query(
        """SELECT r FROM GithubRepository r
           WHERE r.githubConnectionId = :connectionId AND r.id > :afterId
           AND r.removedAt IS NULL AND r.archived = false AND r.installationId IS NOT NULL
           AND (r.ownerDiscoveredAt IS NULL OR r.ownerDiscoveredAt < :refreshBefore
                OR (r.pushedAt IS NOT NULL AND r.pushedAt > r.ownerDiscoveredAt))
           ORDER BY r.id ASC"""
    )
    fun findDiscoveryCandidates(connectionId: Long, afterId: Long, refreshBefore: java.time.Instant, pageable: Pageable): List<GithubRepository>

    /** Web hosts of the imported repositories that are still listed, for the per-instance summary. */
    @Query("SELECT DISTINCT r.githubInstance FROM GithubRepository r WHERE r.removedAt IS NULL ORDER BY r.githubInstance")
    fun findActiveInstances(): List<String>

    @Query("SELECT COUNT(r) FROM GithubRepository r WHERE r.removedAt IS NULL AND r.githubInstance = :instance")
    fun countActiveByInstance(instance: String): Long

    @Query("SELECT COALESCE(SUM(r.criticalCount), 0) FROM GithubRepository r WHERE r.removedAt IS NULL AND r.githubInstance = :instance")
    fun sumCriticalByInstance(instance: String): Long

    @Query("SELECT COALESCE(SUM(r.highCount), 0) FROM GithubRepository r WHERE r.removedAt IS NULL AND r.githubInstance = :instance")
    fun sumHighByInstance(instance: String): Long

    @Query("SELECT COALESCE(SUM(r.mediumCount), 0) FROM GithubRepository r WHERE r.removedAt IS NULL AND r.githubInstance = :instance")
    fun sumMediumByInstance(instance: String): Long

    @Query("SELECT COALESCE(SUM(r.lowCount), 0) FROM GithubRepository r WHERE r.removedAt IS NULL AND r.githubInstance = :instance")
    fun sumLowByInstance(instance: String): Long

    @Query("SELECT COUNT(r) FROM GithubRepository r WHERE r.removedAt IS NULL AND r.githubInstance = :instance AND r.unowned = true")
    fun countUnownedByInstance(instance: String): Long

    @Query("SELECT COUNT(r) FROM GithubRepository r WHERE r.removedAt IS NULL AND r.alertsStatus <> 'OK'")
    fun countNotOk(): Long

    /**
     * Marks the repositories of one installation that an import did not list as removed. The import
     * stamps `lastSeenAt = :runStart` on every repository it lists, so "not listed" means an older
     * (or missing) stamp. Only called after a complete listing with every listed repo persisted.
     */
    @Query(
        """UPDATE GithubRepository r SET r.removedAt = :removedAt
           WHERE r.githubConnectionId = :connectionId AND r.installationId = :installationId
           AND r.removedAt IS NULL AND (r.lastSeenAt IS NULL OR r.lastSeenAt < :runStart)"""
    )
    fun markUnlistedRemoved(connectionId: Long, installationId: String, runStart: java.time.Instant, removedAt: java.time.Instant): Int

    /** Webhook: marks one repository of one connection as removed (deleted, or no longer in its installation). */
    @Query(
        """UPDATE GithubRepository r SET r.removedAt = :removedAt
           WHERE r.githubConnectionId = :connectionId AND r.githubInstance = :instance
           AND r.githubRepoId = :repoId AND r.removedAt IS NULL"""
    )
    fun markRemovedByRepoId(connectionId: Long, instance: String, repoId: Long, removedAt: java.time.Instant): Int

    /** Webhook: forgets when the owner was last resolved, so the next discovery run resolves this repository again. */
    @Query(
        """UPDATE GithubRepository r SET r.ownerDiscoveredAt = NULL
           WHERE r.githubConnectionId = :connectionId AND r.githubInstance = :instance AND r.githubRepoId = :repoId"""
    )
    fun clearOwnerDiscovery(connectionId: Long, instance: String, repoId: Long): Int

    /**
     * Collector removal: marks the repositories this collector scanner last wrote, on [instance], whose owner is one of
     * [owners] (lower-case) and which were not reported at [collectedAt] (a report stamps `lastSeenAt` with it). Repositories
     * written by APP or WEBHOOK never match: `source = 'COLLECTOR'` and the scanner id both have to hold.
     */
    @Query(
        """UPDATE GithubRepository r SET r.removedAt = :removedAt
           WHERE r.collectorScannerId = :scannerId AND r.source = 'COLLECTOR' AND r.githubInstance = :instance
           AND r.removedAt IS NULL AND LOWER(r.owner) IN (:owners)
           AND (r.lastSeenAt IS NULL OR r.lastSeenAt < :collectedAt)"""
    )
    fun markCollectorUnreportedRemoved(scannerId: Long, instance: String, owners: Collection<String>, collectedAt: java.time.Instant, removedAt: java.time.Instant): Int

    @Query("SELECT COUNT(r) FROM GithubRepository r WHERE r.collectorScannerId = :scannerId AND r.source = 'COLLECTOR' AND r.removedAt IS NULL")
    fun countActiveByCollector(scannerId: Long): Long
}
