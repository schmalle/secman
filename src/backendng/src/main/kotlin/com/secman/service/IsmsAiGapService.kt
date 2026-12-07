package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.IsmsCorrectiveAction
import com.secman.domain.IsmsCorrectiveKind
import com.secman.domain.IsmsCorrectiveSource
import com.secman.dto.IsmsCorrectiveActionDto
import com.secman.exception.IsmsNotFoundException
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsAiDocumentRepository
import com.secman.repository.IsmsDocumentAiReviewRepository
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.slf4j.LoggerFactory

/** Raises an improvement (CAPA) from one gap of a stored AI review, once per gap. */
@Singleton
open class IsmsAiGapService(
    private val reviews: IsmsDocumentAiReviewRepository,
    private val documents: IsmsAiDocumentRepository,
    private val correctiveService: IsmsCorrectiveActionService,
    mapper: ObjectMapper
) {
    private val log = LoggerFactory.getLogger(IsmsAiGapService::class.java)
    private val json = IsmsAiReviewJson(mapper)

    /** Creates an IMPROVEMENT from source MONITORING and records its id on the gap; a gap that already has one is refused. */
    @Transactional
    open fun raiseCorrectiveAction(reviewId: Long, index: Int, actor: String): IsmsCorrectiveActionDto {
        val review = reviews.findById(reviewId).orElseThrow { IsmsNotFoundException("AI review") }
        val gaps = json.readGaps(review.gapsJson)
        val gap = gaps.getOrNull(index) ?: throw IsmsNotFoundException("Gap")
        if (gap.correctiveActionId != null) throw IsmsValidationException("A corrective action was already raised for this gap")
        val documentTitle = documents.findById(review.documentId).map { it.title }.orElse("document ${review.documentId}")
        val action = correctiveService.createFrom(
            IsmsCorrectiveAction(
                kind = IsmsCorrectiveKind.IMPROVEMENT,
                source = IsmsCorrectiveSource.MONITORING,
                title = "AI review of $documentTitle: ${gap.finding}".replace(Regex("\\s+"), " ").take(IsmsInput.SHORT_TEXT),
                description = "Gap found by the AI review ${review.id} (${gap.severity}, clause ${gap.clause ?: "n/a"}):\n${gap.finding}" +
                    "\n\nRecommendation:\n${gap.recommendation}",
                correctiveAction = gap.recommendation
            ),
            actor
        )
        val updated = gaps.toMutableList()
        updated[index] = gap.copy(correctiveActionId = action.id)
        review.gapsJson = json.writeGaps(updated)
        reviews.update(review)
        log.info("ISMS AI review {} gap {} raised as corrective action {} by {}", reviewId, index, action.id, IsmsInput.forLog(actor))
        return correctiveService.get(action.id!!)
    }
}
