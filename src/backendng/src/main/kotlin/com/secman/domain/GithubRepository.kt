package com.secman.domain

import io.micronaut.serde.annotation.Serdeable
import jakarta.persistence.*
import java.time.Instant

/**
 * A GitHub repository accessible via the configured GitHub App.
 *
 * Rows are created/updated by the repo import (`import-github-repos` CLI /
 * `import_github_repos` MCP → `POST /api/github/import`), which upserts by
 * the [githubInstance] and stable numeric [githubRepoId] (rename-safe). `criticalCount` /
 * `highCount` hold the open Dependabot alert counts from the last import;
 * the per-import history lives in [GithubRepoFindingSnapshot].
 */
/** Result of the last Dependabot alert read of a repository. */
object AlertsStatus {
    const val READ_OK = "OK"
    const val DISABLED = "DISABLED"
    const val FORBIDDEN = "FORBIDDEN"
    const val ERROR = "ERROR"
    const val UNKNOWN = "UNKNOWN"
    val ALL = setOf(READ_OK, DISABLED, FORBIDDEN, ERROR, UNKNOWN)
}

@Entity
@Table(
    name = "github_repository",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_github_instance_repo_id", columnNames = ["github_instance", "github_repo_id"]),
        UniqueConstraint(name = "uk_github_instance_full_name", columnNames = ["github_instance", "full_name"])
    ],
    indexes = [
        Index(name = "idx_github_repo_owner", columnList = "owner"),
        Index(name = "idx_github_repo_connection", columnList = "github_connection_id, installation_id"),
        Index(name = "idx_github_repo_status", columnList = "alerts_status"),
        Index(name = "idx_github_repo_removed", columnList = "removed_at")
    ]
)
@Serdeable
data class GithubRepository(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,

    /** GitHub's stable numeric repository id. */
    @Column(name = "github_repo_id", nullable = false)
    var githubRepoId: Long = 0,

    @Column(name = "github_instance", nullable = false, length = 255)
    var githubInstance: String = "github.com",

    @Column(name = "name", nullable = false, length = 255)
    var name: String = "",

    /** Owner login (org or user). */
    @Column(name = "owner", nullable = false, length = 255)
    var owner: String = "",

    /** `owner/name`. */
    @Column(name = "full_name", nullable = false, length = 512)
    var fullName: String = "",

    @Column(name = "html_url", length = 1024)
    var htmlUrl: String? = null,

    /** Manual owner override (MANUAL, AUTHORITATIVE in owner resolution); editable, null = none set. */
    @Column(name = "owner_email", length = 255)
    var ownerEmail: String? = null,

    /** Connection (GitHub App) and installation the repository was last seen through. */
    @Column(name = "github_connection_id")
    var githubConnectionId: Long? = null,

    @Column(name = "installation_id", length = 64)
    var installationId: String? = null,

    /** Open critical Dependabot alerts as of the last import. */
    @Column(name = "critical_count", nullable = false)
    var criticalCount: Int = 0,

    /** Open high Dependabot alerts as of the last import. */
    @Column(name = "high_count", nullable = false)
    var highCount: Int = 0,

    @Column(name = "medium_count", nullable = false)
    var mediumCount: Int = 0,

    @Column(name = "low_count", nullable = false)
    var lowCount: Int = 0,

    /** See [AlertsStatus]; counts are meaningful only for OK and as of [lastAlertsOkAt]. */
    @Column(name = "alerts_status", nullable = false, length = 16)
    var alertsStatus: String = AlertsStatus.UNKNOWN,

    @Column(name = "last_alerts_ok_at")
    var lastAlertsOkAt: Instant? = null,

    /** Last time the "are alerts enabled?" check ran (needs Administration read); throttled by status-refresh-days. */
    @Column(name = "alerts_status_checked_at")
    var alertsStatusCheckedAt: Instant? = null,

    /** Short sanitised reason of the last non-OK read; never a response body. */
    @Column(name = "last_import_error", length = 512)
    var lastImportError: String? = null,

    /** Last import that listed the repository. */
    @Column(name = "last_seen_at")
    var lastSeenAt: Instant? = null,

    /** Set when a complete listing of the installation no longer contains the repository. */
    @Column(name = "removed_at")
    var removedAt: Instant? = null,

    @Column(name = "visibility", length = 16)
    var visibility: String? = null,

    @Column(name = "default_branch", length = 255)
    var defaultBranch: String? = null,

    @Column(name = "pushed_at")
    var pushedAt: Instant? = null,

    /** Last writer: APP, WEBHOOK or COLLECTOR. */
    @Column(name = "source", nullable = false, length = 16)
    var source: String = "APP",

    /** The collector scanner that last wrote the repository (source COLLECTOR); null for APP and WEBHOOK writes. */
    @Column(name = "collector_scanner_id")
    var collectorScannerId: Long? = null,

    /**
     * Effective recipients (lower-case, comma separated, at most three) as computed by the owner
     * resolution before any per-call domain filter; see GithubRepoRecipientService.
     */
    @Column(name = "recipients", length = 800)
    var recipients: String? = null,

    /** True when [recipients] is empty; kept as a column so "unowned" is an indexed filter. */
    @Column(name = "unowned", nullable = false)
    var unowned: Boolean = true,

    /** A configured owner custom property exists but holds no valid address (flagged to oversight). */
    @Column(name = "owner_property_invalid", nullable = false)
    var ownerPropertyInvalid: Boolean = false,

    /** Start of the last successful owner discovery; contacts seen at this instant are current. */
    @Column(name = "owner_discovered_at")
    var ownerDiscoveredAt: Instant? = null,

    @Column(name = "recipients_resolved_at")
    var recipientsResolvedAt: Instant? = null,

    @Column(name = "last_import_at")
    var lastImportAt: Instant? = null,

    /** Last import at which the repo had at least one open high/critical alert. */
    @Column(name = "last_high_critical_finding_at")
    var lastHighCriticalFindingAt: Instant? = null,

    @Column(name = "archived", nullable = false)
    var archived: Boolean = false,

    @Column(name = "created_at")
    var createdAt: Instant? = null,

    @Column(name = "updated_at")
    var updatedAt: Instant? = null
) {
    @PrePersist
    fun onCreate() {
        val now = Instant.now()
        createdAt = createdAt ?: now
        updatedAt = now
    }

    @PreUpdate
    fun onUpdate() {
        updatedAt = Instant.now()
    }
}
