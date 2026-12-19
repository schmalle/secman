package com.secman.domain

import jakarta.persistence.*
import java.time.Instant

/**
 * One repository reported by a collector at one `collectedAt`. The unique key
 * (scanner, instance, collectedAt, repository) is what makes a byte-identical replay a no-op, and
 * the owner logins of one (scanner, collectedAt) bound where a complete run may mark repositories removed.
 */
@Entity
@Table(
    name = "github_collector_report",
    uniqueConstraints = [UniqueConstraint(name = "uk_ghcollector_report", columnNames = ["scanner_id", "instance", "collected_at", "github_repo_id"])],
    indexes = [Index(name = "idx_ghcollector_report_run", columnList = "scanner_id, collected_at")]
)
class GithubCollectorReport(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    @Column(name = "scanner_id", nullable = false) var scannerId: Long = 0,
    @Column(name = "instance", nullable = false, length = 255) var instance: String = "",
    @Column(name = "collected_at", nullable = false) var collectedAt: Instant = Instant.EPOCH,
    @Column(name = "github_repo_id", nullable = false) var githubRepoId: Long = 0,
    @Column(name = "owner_login", nullable = false, length = 255) var ownerLogin: String = "",
    @Column(name = "run_id", nullable = false) var runId: Long = 0,
    @Column(name = "created_at", nullable = false) var createdAt: Instant = Instant.now()
)
