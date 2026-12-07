package com.secman.dto

import com.secman.domain.IsmsReviewDecision
import com.secman.domain.IsmsReviewMailKind
import io.micronaut.serde.annotation.Serdeable
import java.time.Instant
import java.time.LocalDate

/** A user who can be invited to a management review. */
@Serdeable
data class IsmsReviewRecipientDto(val userId: Long, val username: String, val email: String)

/** Request body of `POST /api/isms/management-reviews/{id}/email`. */
@Serdeable
data class IsmsReviewEmailRequest(
    val kind: IsmsReviewMailKind? = null,
    val recipientUserIds: List<Long>? = null,
    val message: String? = null,
    val responseDueDate: LocalDate? = null
)

/** Delivery result for one recipient. */
@Serdeable
data class IsmsReviewEmailRecipientDto(val userId: Long, val username: String, val delivered: Boolean)

/** Response of the email endpoint. */
@Serdeable
data class IsmsReviewEmailResultDto(val sent: Int, val failed: Int, val recipients: List<IsmsReviewEmailRecipientDto>)

/** One participant of a review with delivery state and answer. */
@Serdeable
data class IsmsReviewParticipantDto(
    val userId: Long,
    val username: String,
    val email: String,
    val invitedAt: Instant,
    val lastMailKind: IsmsReviewMailKind?,
    val lastSentAt: Instant?,
    val delivered: Boolean,
    val decision: IsmsReviewDecision?,
    val comment: String?,
    val respondedAt: Instant?
)

/** Request body of `POST /api/isms/management-reviews/{id}/response`. */
@Serdeable
data class IsmsReviewResponseRequest(val decision: IsmsReviewDecision? = null, val comment: String? = null)

/** A review the caller was invited to. */
@Serdeable
data class IsmsMyInvitationDto(
    val reviewId: Long,
    val title: String,
    val reviewDate: LocalDate,
    val responseDueDate: LocalDate?,
    val decision: IsmsReviewDecision?
)
