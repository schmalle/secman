package com.secman.service

import io.micronaut.json.JsonMapper
import com.secman.domain.IsmsCorrectiveAction
import com.secman.domain.IsmsCorrectiveKind
import com.secman.domain.IsmsCorrectiveSource
import com.secman.domain.IsmsManagementReview
import com.secman.domain.IsmsReviewStatus
import com.secman.dto.IsmsCorrectiveActionDto
import com.secman.dto.IsmsPage
import com.secman.dto.IsmsReviewActionRequest
import com.secman.dto.IsmsReviewDto
import com.secman.dto.IsmsReviewRequest
import com.secman.exception.IsmsNotFoundException
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsManagementReviewRepository
import com.secman.repository.IsmsReviewParticipantRepository
import io.micronaut.data.model.Sort
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.slf4j.LoggerFactory
import java.time.Instant

/**
 * Management review (clause 9.3). The inputs are the dashboard frozen when the review is
 * created, so the record shows what management saw; a FINAL review is read-only.
 */
@Singleton
open class IsmsReviewService(
    private val repository: IsmsManagementReviewRepository,
    private val participantRepository: IsmsReviewParticipantRepository,
    private val dashboardService: IsmsDashboardService,
    private val correctiveService: IsmsCorrectiveActionService,
    private val jsonMapper: JsonMapper
) {
    private val log = LoggerFactory.getLogger(IsmsReviewService::class.java)

    @Transactional
    open fun list(page: Int?, size: Int?): IsmsPage<IsmsReviewDto> =
        IsmsPage.of(repository.findAll(IsmsInput.pageable(page, size, Sort.of(Sort.Order.desc("reviewDate"))))) { toDto(it) }

    @Transactional
    open fun get(id: Long): IsmsReviewDto = toDto(find(id))

    /** Creates or updates a review; only a DRAFT can be edited, and a new review captures a snapshot of its inputs. */
    @Transactional
    open fun save(id: Long?, request: IsmsReviewRequest, actor: String): IsmsReviewDto {
        val review = if (id == null) IsmsManagementReview() else findDraft(id)
        review.title = IsmsInput.required(request.title, "Title")
        review.reviewDate = IsmsInput.present(request.reviewDate, "Review date")
        review.attendees = IsmsInput.optional(request.attendees, "Attendees", IsmsInput.LONG_TEXT)
        review.discussion = IsmsInput.optional(request.discussion, "Discussion", IsmsInput.LONG_TEXT)
        review.decisions = IsmsInput.optional(request.decisions, "Decisions", IsmsInput.LONG_TEXT)
        if (id == null) review.inputsSnapshot = snapshot()
        val saved = if (id == null) repository.save(review) else repository.update(review)
        log.info("ISMS management review {} saved by {}", saved.id, IsmsInput.forLog(actor))
        return toDto(saved)
    }

    /** Only a DRAFT review can be deleted. */
    @Transactional
    open fun delete(id: Long, actor: String) {
        val review = findDraft(id)
        // Participants go first: schemas built by hbm2ddl have no ON DELETE CASCADE (V317 adds it in production).
        participantRepository.deleteByReviewId(id)
        repository.delete(review)
        log.info("ISMS management review {} deleted by {}", id, IsmsInput.forLog(actor))
    }

    /** Re-captures the inputs snapshot; only while the review is DRAFT. */
    @Transactional
    open fun refreshInputs(id: Long, actor: String): IsmsReviewDto {
        val review = findDraft(id)
        review.inputsSnapshot = snapshot()
        repository.update(review)
        log.info("ISMS management review {} inputs refreshed by {}", id, IsmsInput.forLog(actor))
        return toDto(review)
    }

    /** Locks the review as FINAL; decisions must be recorded first. */
    @Transactional
    open fun finalize(id: Long, actor: String): IsmsReviewDto {
        val review = findDraft(id)
        if (review.decisions.isNullOrBlank()) throw IsmsValidationException("Record the decisions before finalizing the review")
        review.status = IsmsReviewStatus.FINAL
        review.finalizedBy = actor
        review.finalizedAt = Instant.now()
        repository.update(review)
        log.info("ISMS management review {} finalized by {} (outcome=success)", id, IsmsInput.forLog(actor))
        return toDto(review)
    }

    /** Decisions of a review become improvement actions (9.3.3); allowed on DRAFT and FINAL reviews. */
    @Transactional
    open fun addAction(id: Long, request: IsmsReviewActionRequest, actor: String): IsmsCorrectiveActionDto {
        val review = find(id)
        val action = correctiveService.createFrom(
            IsmsCorrectiveAction(
                kind = IsmsCorrectiveKind.IMPROVEMENT,
                source = IsmsCorrectiveSource.MANAGEMENT_REVIEW,
                title = IsmsInput.required(request.title, "Title"),
                description = IsmsInput.optional(request.description, "Description", IsmsInput.LONG_TEXT),
                owner = IsmsInput.optional(request.owner, "Owner"),
                dueDate = request.dueDate,
                managementReviewId = review.id
            ),
            actor
        )
        return correctiveService.get(action.id!!)
    }

    private fun snapshot(): String = jsonMapper.writeValueAsString(dashboardService.dashboard())

    private fun toDto(r: IsmsManagementReview) = IsmsReviewDto(
        id = r.id!!, title = r.title, reviewDate = r.reviewDate, attendees = r.attendees,
        inputsSnapshot = r.inputsSnapshot, discussion = r.discussion, decisions = r.decisions,
        status = r.status, finalizedBy = r.finalizedBy, finalizedAt = r.finalizedAt,
        createdAt = r.createdAt, updatedAt = r.updatedAt
    )

    private fun find(id: Long): IsmsManagementReview = repository.findById(id).orElseThrow { IsmsNotFoundException("Management review") }

    private fun findDraft(id: Long): IsmsManagementReview {
        val review = find(id)
        if (review.status != IsmsReviewStatus.DRAFT) throw IsmsValidationException("A final management review is read-only")
        return review
    }
}
