package com.secman.domain

import io.micronaut.serde.annotation.Serdeable
import jakarta.persistence.*
import java.time.Instant

/** What started an import run. */
enum class GithubImportTrigger { SCHEDULER, UI, CLI, MCP, COLLECTOR }

/** Lifecycle of an import run; everything but RUNNING is final. */
enum class GithubImportStatus { RUNNING, SUCCESS, PARTIAL, FAILURE }

/**
 * One execution of the GitHub import: who started it, how it ended and the totals. [errors] holds a
 * JSON array of at most 200 sanitised one-line messages and never an upstream response body.
 */
@Entity
@Table(
    name = "github_import_run",
    indexes = [
        Index(name = "idx_ghrun_started", columnList = "started_at"),
        Index(name = "idx_ghrun_status", columnList = "status")
    ]
)
@Serdeable
/** A row of the import history; see the class comment above for the fields' meaning. */
data class GithubImportRun(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_type", nullable = false, length = 16)
    var trigger: GithubImportTrigger = GithubImportTrigger.CLI,

    @Column(name = "actor", length = 255)
    var actor: String? = null,

    @Column(name = "started_at", nullable = false)
    var startedAt: Instant = Instant.now(),

    @Column(name = "finished_at")
    var finishedAt: Instant? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    var status: GithubImportStatus = GithubImportStatus.RUNNING,

    @Column(name = "repos_seen", nullable = false)
    var reposSeen: Int = 0,

    @Column(name = "repos_ok", nullable = false)
    var reposOk: Int = 0,

    @Column(name = "repos_failed", nullable = false)
    var reposFailed: Int = 0,

    @Column(name = "repos_removed", nullable = false)
    var reposRemoved: Int = 0,

    @Column(name = "alerts_open", nullable = false)
    var alertsOpen: Int = 0,

    @Column(name = "rate_limited", nullable = false)
    var rateLimited: Boolean = false,

    @Column(name = "errors", columnDefinition = "TEXT")
    var errors: String? = null,

    /** Collector runs only: the scanner and the shared `collectedAt` of all its pages; unique together. */
    @Column(name = "collector_scanner_id")
    var collectorScannerId: Long? = null,

    @Column(name = "collected_at")
    var collectedAt: Instant? = null
)
