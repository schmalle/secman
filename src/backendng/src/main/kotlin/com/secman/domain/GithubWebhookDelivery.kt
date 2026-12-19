package com.secman.domain

import io.micronaut.serde.annotation.Serdeable
import jakarta.persistence.*
import java.time.Instant

/** Lifecycle of a webhook delivery: QUEUED, then PROCESSING while a worker holds it, then one end state. */
object GithubWebhookStatus {
    const val QUEUED = "QUEUED"
    const val PROCESSING = "PROCESSING"
    const val DONE = "DONE"
    const val IGNORED = "IGNORED"
    const val FAILED = "FAILED"
}

/** What the worker does for a delivery; derived from the event and action when it is received. */
object GithubWebhookRouting {
    /** Re-read one repository (metadata and open alerts) through the installation token. */
    const val REFRESH_REPO = "REFRESH_REPO"

    /** Re-list an installation and refresh the named repositories that are still listed, remove the others. */
    const val INSTALLATION_REPOS = "INSTALLATION_REPOS"

    /** Clear the owner-resolution stamp of one repository so the next discovery run resolves it again. */
    const val REDISCOVER = "REDISCOVER"

    /** Known to nobody; stored only so a replay is recognised. */
    const val NONE = "NONE"
}

/**
 * One verified GitHub webhook delivery (design 3.9). Only routing facts are kept: the payload is never
 * stored and never trusted for counts or owners, the worker reads GitHub itself. [detail] is a short
 * client-safe code, never an upstream message.
 */
@Entity
@Table(
    name = "github_webhook_delivery",
    indexes = [
        Index(name = "idx_ghwebhook_received", columnList = "received_at"),
        Index(name = "idx_ghwebhook_status", columnList = "status, id"),
        Index(name = "idx_ghwebhook_connection", columnList = "connection_id, received_at")
    ]
)
@Serdeable
/** One row of the webhook queue; the class comment above explains the fields. */
data class GithubWebhookDelivery(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(name = "delivery_id", nullable = false, unique = true, length = 64)
    var deliveryId: String = "",

    @Column(name = "connection_id", nullable = false)
    var connectionId: Long = 0,

    @Column(name = "event", nullable = false, length = 64)
    var event: String = "",

    @Column(name = "action", length = 64)
    var action: String? = null,

    @Column(name = "received_at", nullable = false)
    var receivedAt: Instant = Instant.now(),

    @Column(name = "status", nullable = false, length = 16)
    var status: String = GithubWebhookStatus.QUEUED,

    @Column(name = "routing", nullable = false, length = 24)
    var routing: String = GithubWebhookRouting.NONE,

    @Column(name = "repo_github_id")
    var repoGithubId: Long? = null,

    @Column(name = "installation_id")
    var installationId: Long? = null,

    /** Comma-separated repository ids named by an installation_repositories delivery (at most 50). */
    @Column(name = "repo_ids", length = 1024)
    var repoIds: String? = null,

    @Column(name = "claimed_at")
    var claimedAt: Instant? = null,

    @Column(name = "processed_at")
    var processedAt: Instant? = null,

    @Column(name = "detail", length = 255)
    var detail: String? = null
)
