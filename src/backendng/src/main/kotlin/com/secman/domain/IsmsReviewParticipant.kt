package com.secman.domain

import io.micronaut.serde.annotation.Serdeable
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant

/** The mail a management review participant last received. */
@Serdeable
enum class IsmsReviewMailKind { INVITATION, MINUTES }

/** A participant's answer to a management review invitation. */
@Serdeable
enum class IsmsReviewDecision { ACKNOWLEDGED, CHANGES_REQUESTED }

/**
 * A user invited to a management review by email. One row per (review, user); the row also
 * carries the delivery state of the last mail and the participant's answer. The foreign key to
 * the review cascades in the database (V317).
 */
@Entity
@Table(name = "isms_review_participant", uniqueConstraints = [UniqueConstraint(columnNames = ["review_id", "user_id"])])
class IsmsReviewParticipant(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(name = "review_id", nullable = false)
    var reviewId: Long = 0,

    @Column(name = "user_id", nullable = false)
    var userId: Long = 0,

    @Column(name = "invited_at", nullable = false)
    var invitedAt: Instant = Instant.now(),

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(name = "last_mail_kind", length = 20)
    var lastMailKind: IsmsReviewMailKind? = null,

    @Column(name = "last_sent_at")
    var lastSentAt: Instant? = null,

    @Column(nullable = false)
    var delivered: Boolean = false,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(length = 30)
    var decision: IsmsReviewDecision? = null,

    @Column(length = 2000)
    var comment: String? = null,

    @Column(name = "responded_at")
    var respondedAt: Instant? = null,

    @Column(name = "response_due_date")
    var responseDueDate: java.time.LocalDate? = null
) : IsmsTimestamped()
