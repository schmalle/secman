package com.secman.dto

import com.secman.domain.IsmsAiGapSeverity
import com.secman.domain.IsmsAiJobKind
import com.secman.domain.IsmsAiJobStatus
import com.secman.domain.IsmsAiVerdict
import com.secman.domain.IsmsDocumentStatus
import com.secman.domain.IsmsDocumentType
import io.micronaut.serde.annotation.Serdeable
import java.time.Instant

/** Feature switches shown to the UI; `configured` means an API key is present, never the key itself. */
@Serdeable
data class IsmsAiStatusDto(val enabled: Boolean, val configured: Boolean, val model: String, val allowConfidential: Boolean)

/** One standard document plus the existing document with the same code, if any. */
@Serdeable
data class IsmsAiCatalogueEntryDto(
    val code: String,
    val docCode: String,
    val title: String,
    val docType: IsmsDocumentType,
    val clause: String,
    val mandatory: Boolean,
    val purpose: String,
    val documentId: Long?,
    val documentStatus: IsmsDocumentStatus?
)

/** Exactly one of [catalogueCode], [documentId] or ([title] + [docType]) selects the target. */
@Serdeable
data class IsmsAiGenerationRequest(
    val catalogueCode: String? = null,
    val documentId: Long? = null,
    val title: String? = null,
    val docType: IsmsDocumentType? = null,
    val guidance: String? = null
)

/** Optional guidance applied to every document of a generate-all run. */
@Serdeable
data class IsmsAiGenerateAllRequest(val guidance: String? = null)

/** Optional focus the reviewer wants the model to weigh. */
@Serdeable
data class IsmsAiReviewRequest(val focus: String? = null)

/** Outcome of one document inside a GENERATE_ALL run. */
@Serdeable
data class IsmsAiJobItemDto(
    val catalogueCode: String,
    val succeeded: Boolean,
    val documentId: Long? = null,
    val versionId: Long? = null,
    val error: String? = null
)

/** One AI job as the API returns it; `error` is always a generic message. */
@Serdeable
data class IsmsAiJobDto(
    val id: Long,
    val kind: IsmsAiJobKind,
    val status: IsmsAiJobStatus,
    val documentId: Long?,
    val versionId: Long?,
    val catalogueCode: String?,
    val model: String?,
    val requestedBy: String,
    val progressTotal: Int,
    val progressDone: Int,
    val resultVersionId: Long?,
    val resultReviewId: Long?,
    val error: String?,
    val createdAt: Instant?,
    val startedAt: Instant?,
    val finishedAt: Instant?,
    val items: List<IsmsAiJobItemDto> = emptyList()
)

/** One finding of a review, with the corrective action raised from it, if any. */
@Serdeable
data class IsmsAiGapDto(
    val severity: IsmsAiGapSeverity,
    val clause: String?,
    val finding: String,
    val recommendation: String,
    val correctiveActionId: Long? = null
)

/** A stored AI review of one document version. */
@Serdeable
data class IsmsAiReviewDto(
    val id: Long,
    val documentId: Long,
    val versionId: Long,
    val versionLabel: String,
    val model: String,
    val score: Int,
    val verdict: IsmsAiVerdict,
    val summary: String,
    val strengths: List<String>,
    val gaps: List<IsmsAiGapDto>,
    val controlRefs: List<String>,
    val requestedBy: String,
    val createdAt: Instant?
)

// ---- Analysis --------------------------------------------------------------------------

@Serdeable
data class IsmsAiMissingMandatoryDto(val code: String, val title: String, val clause: String)

/** How much of the standard document set exists and is approved. */
@Serdeable
data class IsmsAiCatalogueCoverageDto(
    val catalogueTotal: Int,
    val mandatoryTotal: Int,
    val mandatoryPresent: Int,
    val mandatoryApproved: Int,
    val missingMandatory: List<IsmsAiMissingMandatoryDto>
)

/** A live document that no AI review covers yet. */
@Serdeable
data class IsmsAiUnreviewedDocumentDto(val id: Long, val docCode: String, val title: String)

/** How many documents have been reviewed with AI, and a bounded list of those that have not. */
@Serdeable
data class IsmsAiReviewCoverageDto(
    val documentsTotal: Long,
    val documentsReviewed: Long,
    val documentsNeverReviewed: List<IsmsAiUnreviewedDocumentDto>
)

/** Average score and verdict counts over the latest review of each document. */
@Serdeable
data class IsmsAiScoresDto(val averageScore: Double?, val verdictCounts: Map<String, Int>)

/** A low-scoring document with the review that scored it. */
@Serdeable
data class IsmsAiLowestScoredDto(
    val documentId: Long,
    val docCode: String,
    val title: String,
    val score: Int,
    val verdict: IsmsAiVerdict,
    val reviewId: Long
)

/** Number of open gaps raised against one clause. */
@Serdeable
data class IsmsAiClauseCountDto(val clause: String, val count: Int)

/** Open gaps (no corrective action yet) by severity and by clause. */
@Serdeable
data class IsmsAiGapSummaryDto(val gapsBySeverity: Map<String, Int>, val gapsByClause: List<IsmsAiClauseCountDto>)

/** Keys follow the section names of docs/ISMS.md: catalogueCoverage, reviewCoverage, scores, lowestScored, gaps. */
@Serdeable
data class IsmsAiAnalysisDto(
    val catalogueCoverage: IsmsAiCatalogueCoverageDto,
    val reviewCoverage: IsmsAiReviewCoverageDto,
    val scores: IsmsAiScoresDto,
    val lowestScored: List<IsmsAiLowestScoredDto>,
    val gaps: IsmsAiGapSummaryDto
)
