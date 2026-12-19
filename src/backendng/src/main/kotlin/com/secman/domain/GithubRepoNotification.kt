package com.secman.domain

import io.micronaut.serde.annotation.Serdeable
import jakarta.persistence.*
import java.time.LocalDateTime

/** Outbox row of one notification mail (design 3.8); see GithubNotificationOutbox. */
@Entity
@Table(
    name = "github_repo_notification",
    indexes = [
        Index(name = "idx_ghnotif_policy_period", columnList = "policy, period"),
        Index(name = "idx_ghnotif_status", columnList = "status"),
        Index(name = "idx_ghnotif_send", columnList = "send_id")
    ]
)
/** One outbox row; see the class comment of GithubNotificationOutbox for the life cycle. */
@Serdeable
data class GithubRepoNotification(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,

    @Column(name = "event_key", nullable = false, unique = true, length = 64)
    var eventKey: String = "",

    @Column(name = "policy", nullable = false, length = 16)
    var policy: String = "",

    /** ISO week (`2026-W51`) for DIGEST and NON_DECREASE, the send id for NEW_CRITICAL and OVERSIGHT. */
    @Column(name = "period", nullable = false, length = 64)
    var period: String = "",

    @Column(name = "recipient", nullable = false, length = 255)
    var recipient: String = "",

    /** OWNER or OVERSIGHT. */
    @Column(name = "kind", nullable = false, length = 12)
    var kind: String = "OWNER",

    @Column(name = "repo_ids", columnDefinition = "TEXT")
    var repoIds: String? = null,

    /** PENDING, SENT, FAILED or REJECTED_DOMAIN. */
    @Column(name = "status", nullable = false, length = 16)
    var status: String = "PENDING",

    @Column(name = "attempts", nullable = false)
    var attempts: Int = 0,

    @Column(name = "last_attempt_at")
    var lastAttemptAt: LocalDateTime? = null,

    @Column(name = "sent_at")
    var sentAt: LocalDateTime? = null,

    /** A short error code, never a server message or a body. */
    @Column(name = "detail", length = 512)
    var detail: String? = null,

    @Column(name = "actor", length = 255)
    var actor: String? = null,

    @Column(name = "send_id", length = 64)
    var sendId: String? = null,

    @Column(name = "subject", length = 300)
    var subject: String? = null,

    @Column(name = "body_text", columnDefinition = "MEDIUMTEXT")
    var bodyText: String? = null,

    @Column(name = "body_html", columnDefinition = "MEDIUMTEXT")
    var bodyHtml: String? = null,

    @Column(name = "created_at", nullable = false)
    var createdAt: LocalDateTime = LocalDateTime.now()
)
