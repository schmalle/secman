package com.secman.service

import com.secman.domain.IsmsManagementReview
import com.secman.domain.IsmsReviewMailKind
import com.secman.domain.IsmsReviewParticipant
import com.secman.domain.IsmsReviewStatus
import com.secman.domain.User
import com.secman.dto.IsmsDashboardDto
import com.secman.dto.IsmsMyInvitationDto
import com.secman.dto.IsmsReviewEmailRecipientDto
import com.secman.dto.IsmsReviewEmailRequest
import com.secman.dto.IsmsReviewEmailResultDto
import com.secman.dto.IsmsReviewParticipantDto
import com.secman.dto.IsmsReviewRecipientDto
import com.secman.dto.IsmsReviewResponseRequest
import com.secman.exception.IsmsNotFoundException
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsManagementReviewRepository
import com.secman.repository.IsmsReviewParticipantRepository
import com.secman.repository.UserRepository
import io.micronaut.context.annotation.Value
import io.micronaut.data.model.Pageable
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.json.JsonMapper
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.slf4j.LoggerFactory
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Emails management review invitations and minutes to ISMS managers and records their answers.
 *
 * Sending is deliberately not transactional: participant rows are committed first, the SMTP
 * round-trips happen with no transaction open, and the delivery outcome is written in a short
 * follow-up transaction. Logs carry user ids only, never addresses.
 */
@Singleton
open class IsmsReviewMailService(
    private val reviewRepository: IsmsManagementReviewRepository,
    private val participantRepository: IsmsReviewParticipantRepository,
    private val userRepository: UserRepository,
    private val dashboardService: IsmsDashboardService,
    private val jsonMapper: JsonMapper,
    private val emailService: EmailService,
    private val renderer: EmailTemplateRenderer,
    @Value("\${app.frontend.base-url:http://localhost:4321}") private val frontendBaseUrl: String
) {
    private val log = LoggerFactory.getLogger(IsmsReviewMailService::class.java)

    companion object {
        const val MAX_RECIPIENTS = 200
        const val MAX_MESSAGE = 4000
        const val MAX_COMMENT = 2000
        private const val TEMPLATE = "isms-management-review"
        private const val SEND_TIMEOUT_SECONDS = 120L
    }

    /** ISMS managers that can be mailed: enabled accounts holding the role, ordered by username. */
    open fun recipients(): List<IsmsReviewRecipientDto> =
        userRepository.findByRolesContaining(User.Role.ISMS_MANAGER)
            .filter { it.enabled && it.email.isNotBlank() }
            .sortedBy { it.username }
            .map { IsmsReviewRecipientDto(it.id!!, it.username, it.email) }

    /** Records the participants, then mails each one outside any transaction. */
    open fun send(reviewId: Long, request: IsmsReviewEmailRequest, actor: String): IsmsReviewEmailResultDto {
        val review = reviewRepository.findById(reviewId).orElseThrow { IsmsNotFoundException("Management review") }
        val kind = IsmsInput.present(request.kind, "Mail kind")
        checkKindAllowed(kind, review)
        val message = IsmsInput.optional(request.message, "Message", MAX_MESSAGE)
        val users = resolveRecipients(request.recipientUserIds)
        if (users.isEmpty()) throw IsmsValidationException("There is no recipient with the ISMS_MANAGER role")

        val participants = recordInvitations(reviewId, users.map { it.id!! }, kind, request.responseDueDate)
        val agenda = agendaFor(review)
        val outcomes = users.map { user ->
            val delivered = deliver(user, review, kind, message, request.responseDueDate?.toString(), agenda)
            user to delivered
        }
        recordDelivery(participants, outcomes.associate { it.first.id!! to it.second })

        val result = IsmsReviewEmailResultDto(
            sent = outcomes.count { it.second },
            failed = outcomes.count { !it.second },
            recipients = outcomes.map { (u, ok) -> IsmsReviewEmailRecipientDto(u.id!!, u.username, ok) }
        )
        log.info(
            "ISMS management review {} {} mail by {} to userIds={} (sent={}, failed={})",
            reviewId, kind, IsmsInput.forLog(actor), users.map { it.id }, result.sent, result.failed
        )
        return result
    }

    /** Upserts one participant row per recipient before any mail leaves. Returns the row ids by user id. */
    @Transactional
    open fun recordInvitations(
        reviewId: Long,
        userIds: List<Long>,
        kind: IsmsReviewMailKind,
        responseDueDate: java.time.LocalDate?
    ): Map<Long, Long> {
        val existing = participantRepository.findByReviewIdAndUserIdIn(reviewId, userIds).associateBy { it.userId }
        val rows = userIds.map { userId ->
            (existing[userId] ?: IsmsReviewParticipant(reviewId = reviewId, userId = userId)).apply {
                lastMailKind = kind
                delivered = false
                if (responseDueDate != null) this.responseDueDate = responseDueDate
            }
        }
        val (fresh, known) = rows.partition { it.id == null }
        val saved = participantRepository.saveAll(fresh) + participantRepository.updateAll(known)
        return saved.associate { it.userId to it.id!! }
    }

    /** Writes the outcome of each mail attempt in one short transaction. */
    @Transactional
    open fun recordDelivery(rowIds: Map<Long, Long>, delivered: Map<Long, Boolean>) {
        val now = Instant.now()
        val rows = participantRepository.findByIdIn(rowIds.values)
        rows.forEach { row ->
            row.delivered = delivered[row.userId] == true
            row.lastSentAt = now
        }
        participantRepository.updateAll(rows)
    }

    /** Participants of a review with their delivery state and answers. */
    @Transactional
    open fun participants(reviewId: Long): List<IsmsReviewParticipantDto> {
        if (!reviewRepository.existsById(reviewId)) throw IsmsNotFoundException("Management review")
        val rows = participantRepository.findByReviewIdOrderByIdAsc(reviewId)
        val users = userRepository.findByIdIn(rows.map { it.userId }).associateBy { it.id }
        return rows.mapNotNull { r ->
            val u = users[r.userId] ?: return@mapNotNull null
            IsmsReviewParticipantDto(
                u.id!!, u.username, u.email, r.invitedAt, r.lastMailKind, r.lastSentAt, r.delivered,
                r.decision, r.comment, r.respondedAt
            )
        }
    }

    /** Records the caller's answer: participant and ISMS_MANAGER role required (403), review must be DRAFT (400). */
    @Transactional
    open fun respond(reviewId: Long, request: IsmsReviewResponseRequest, actor: String) {
        val review = reviewRepository.findById(reviewId).orElseThrow { IsmsNotFoundException("Management review") }
        val user = userRepository.findByUsername(actor).orElse(null)
        val row = user?.id?.let { participantRepository.findByReviewIdAndUserId(reviewId, it).orElse(null) }
        if (user == null || row == null || User.Role.ISMS_MANAGER !in user.roles) {
            log.warn("ISMS management review {} response denied for {} (outcome=denied)", reviewId, IsmsInput.forLog(actor))
            throw HttpStatusException(HttpStatus.FORBIDDEN, "Forbidden")
        }
        if (review.status != IsmsReviewStatus.DRAFT) throw IsmsValidationException("A final management review no longer accepts responses")
        row.decision = IsmsInput.present(request.decision, "Decision")
        row.comment = IsmsInput.optional(request.comment, "Comment", MAX_COMMENT)
        row.respondedAt = Instant.now()
        participantRepository.update(row)
        log.info("ISMS management review {} answered {} by userId={}", reviewId, row.decision, user.id)
    }

    /** The caller's own invitations to reviews that are still DRAFT. */
    @Transactional
    open fun myInvitations(actor: String): List<IsmsMyInvitationDto> {
        val userId = userRepository.findByUsername(actor).orElse(null)?.id ?: return emptyList()
        val rows = participantRepository.findOpenByUserId(userId, Pageable.from(0, MAX_RECIPIENTS))
        val reviews = participantRepository.findReviewsByIds(rows.map { it.reviewId }.ifEmpty { listOf(-1L) }).associateBy { it.id }
        return rows.mapNotNull { r ->
            val review = reviews[r.reviewId] ?: return@mapNotNull null
            IsmsMyInvitationDto(review.id!!, review.title, review.reviewDate, r.responseDueDate, r.decision)
        }
    }

    internal fun checkKindAllowed(kind: IsmsReviewMailKind, review: IsmsManagementReview) {
        if (kind == IsmsReviewMailKind.INVITATION && review.status != IsmsReviewStatus.DRAFT) {
            throw IsmsValidationException("An invitation can be sent only while the review is a draft")
        }
        if (kind == IsmsReviewMailKind.MINUTES && review.status != IsmsReviewStatus.FINAL) {
            throw IsmsValidationException("Minutes can be sent only once the review is final")
        }
    }

    /**
     * Every requested id must be an enabled user with an email address who holds ISMS_MANAGER right
     * now, the same rule as the default list; the error names nobody.
     */
    internal fun resolveRecipients(requested: List<Long>?): List<User> {
        if (requested == null) {
            return userRepository.findByRolesContaining(User.Role.ISMS_MANAGER)
                .filter(::mailable).sortedBy { it.id }.take(MAX_RECIPIENTS)
        }
        val ids = requested.toSet()
        if (ids.size > MAX_RECIPIENTS) throw IsmsValidationException("At most $MAX_RECIPIENTS recipients are allowed")
        if (ids.any { it <= 0 }) throw IsmsValidationException("The recipient list contains an invalid id")
        val users = userRepository.findByIdIn(ids)
        if (users.size != ids.size || users.any { !mailable(it) }) {
            throw IsmsValidationException("Every recipient must be an enabled user with the ISMS_MANAGER role and an email address")
        }
        return users.sortedBy { it.id }
    }

    /** A recipient the review may be mailed to: enabled, addressable and an ISMS manager now. */
    private fun mailable(user: User): Boolean =
        user.enabled && user.email.isNotBlank() && User.Role.ISMS_MANAGER in user.roles

    internal fun agendaFor(review: IsmsManagementReview): IsmsDashboardDto {
        val stored = review.inputsSnapshot
        if (!stored.isNullOrBlank()) {
            try {
                jsonMapper.readValue(stored, IsmsDashboardDto::class.java)?.let { return it }
            } catch (e: Exception) {
                log.warn("ISMS management review {} input snapshot unreadable ({}); using the live dashboard", review.id, e.javaClass.simpleName)
            }
        }
        return dashboardService.dashboard()
    }

    private fun deliver(
        user: User,
        review: IsmsManagementReview,
        kind: IsmsReviewMailKind,
        message: String?,
        dueDate: String?,
        agenda: IsmsDashboardDto
    ): Boolean {
        val minutes = kind == IsmsReviewMailKind.MINUTES
        val heading = if (minutes) "Management review minutes" else "Invitation to a management review"
        val values = mailValues(user, review, heading, message, dueDate, agenda)
        return try {
            emailService.sendEmailWithInlineImages(
                to = user.email,
                subject = "$heading: ${review.title.replace(Regex("[\\r\\n]"), " ").take(120)}",
                textContent = renderer.render(blocks(renderer.readText(TEMPLATE), message, dueDate, minutes), values, escape = false),
                htmlContent = renderer.render(blocks(renderer.readHtml(TEMPLATE), message, dueDate, minutes), values, escape = true),
                inlineImages = renderer.loadLogoInlineImage()
            ).get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (e: Exception) {
            log.warn("ISMS management review {} mail to userId={} failed: {}", review.id, user.id, e.javaClass.simpleName)
            false
        }
    }

    private fun blocks(template: String, message: String?, dueDate: String?, minutes: Boolean): String {
        val withMessage = renderer.renderConditionalBlock(template, "messageBlock", !message.isNullOrBlank())
        val withDue = renderer.renderConditionalBlock(withMessage, "dueBlock", dueDate != null)
        return renderer.renderConditionalBlock(withDue, "minutesBlock", minutes)
    }

    /** Fixed, server-built values first and user-controlled text last, so a value can never inject a placeholder that is filled afterwards with something else. */
    private fun mailValues(
        user: User,
        review: IsmsManagementReview,
        heading: String,
        message: String?,
        dueDate: String?,
        agenda: IsmsDashboardDto
    ): Map<String, String> {
        val a = IsmsReviewAgenda.of(agenda)
        return linkedMapOf(
            "agendaA" to a.a, "agendaB" to a.b, "agendaC" to a.c, "agendaD" to a.d, "agendaE" to a.e, "agendaF" to a.f, "agendaG" to a.g,
            "reviewDate" to review.reviewDate.toString(),
            "responseDueDate" to (dueDate ?: ""),
            "reviewUrl" to frontendBaseUrl.trimEnd('/') + "/isms/management-reviews?review=${review.id}",
            "heading" to heading,
            "message" to (message ?: ""),
            "discussion" to (review.discussion ?: "-"),
            "decisions" to (review.decisions ?: "-"),
            "attendees" to (review.attendees ?: "-"),
            "reviewTitle" to review.title,
            "username" to user.username
        )
    }
}

/** The clause 9.3.2 a-g agenda lines, derived from the dashboard figures frozen with the review. */
internal class IsmsReviewAgenda private constructor(
    val a: String, val b: String, val c: String, val d: String, val e: String, val f: String, val g: String
) {
    companion object {
        fun of(d: IsmsDashboardDto): IsmsReviewAgenda {
            val ca = d.correctiveActions
            return IsmsReviewAgenda(
                a = "Last management review: ${d.lastManagementReview ?: "none recorded"}. Open corrective actions: ${ca.open}, overdue: ${ca.overdue}.",
                b = "Scope status: ${d.scope.status}. Overdue ISMS items overall: ${d.overdueItems}.",
                c = "Interested parties and their requirements are kept in the register; ${d.soa.applicable} controls are applicable.",
                d = "Nonconformities and corrective actions: ${ca.open} open, ${ca.majorOpen} major open. " +
                    "Audits: ${d.audits.planned} planned, ${d.audits.inProgress} in progress, ${d.audits.reported} reported, ${d.audits.closed} closed. " +
                    "Objectives: ${d.objectives.onTrack} on track, ${d.objectives.offTrack} off track, ${d.objectives.noData} without data. " +
                    "Controls implemented: ${d.soa.implemented} of ${d.soa.applicable} (${"%.1f".format(java.util.Locale.ROOT, d.soa.implementationPercent)}%).",
                e = "Awareness activities: ${d.awareness.completed} of ${d.awareness.total} completed. Further feedback is recorded in the discussion.",
                f = "Risk treatments: ${d.riskTreatments.open} open, ${d.riskTreatments.overdue} overdue, ${d.riskTreatments.pendingAcceptance} awaiting acceptance.",
                g = "Documents: ${d.documents.approved} approved, ${d.documents.reviewOverdue} overdue for review; ${d.soa.partial + d.soa.planned} controls partial or planned."
            )
        }
    }
}
