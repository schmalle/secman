package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.IsmsAiGapSeverity
import com.secman.domain.IsmsAiVerdict
import com.secman.domain.IsmsDocumentAiReview
import com.secman.domain.IsmsDocumentStatus
import com.secman.dto.IsmsAiAnalysisDto
import com.secman.dto.IsmsAiCatalogueCoverageDto
import com.secman.dto.IsmsAiCatalogueEntryDto
import com.secman.dto.IsmsAiClauseCountDto
import com.secman.dto.IsmsAiGapSummaryDto
import com.secman.dto.IsmsAiLowestScoredDto
import com.secman.dto.IsmsAiMissingMandatoryDto
import com.secman.dto.IsmsAiReviewCoverageDto
import com.secman.dto.IsmsAiScoresDto
import com.secman.dto.IsmsAiUnreviewedDocumentDto
import com.secman.repository.IsmsAiDocumentRepository
import com.secman.repository.IsmsDocumentAiReviewRepository
import io.micronaut.data.model.Pageable
import jakarta.inject.Singleton

/** Catalogue listing and cross-document analysis, computed locally from stored rows with no AI call. */
@Singleton
open class IsmsAiAnalysisService(
    private val catalogue: IsmsAiCatalogue,
    private val documents: IsmsAiDocumentRepository,
    private val reviews: IsmsDocumentAiReviewRepository,
    mapper: ObjectMapper
) {
    private val json = IsmsAiReviewJson(mapper)

    private companion object {
        const val CHUNK = 200
        const val MAX_REVIEWS = 5_000
        const val NEVER_REVIEWED_LIMIT = 100
        const val LOWEST = 10
    }

    /** The standard document set, each entry joined to the document with the same code, if any. */
    open fun catalogueEntries(): List<IsmsAiCatalogueEntryDto> {
        val byCode = documents.findByDocCodeIn(catalogue.entries.map { it.docCode }).associateBy { it.docCode }
        return catalogue.entries.map {
            val doc = byCode[it.docCode]
            IsmsAiCatalogueEntryDto(it.code, it.docCode, it.title, it.docType, it.clause, it.mandatory, it.purpose, doc?.id, doc?.status)
        }
    }

    /** Builds the whole analysis from stored rows; no model is called. */
    open fun analysis(): IsmsAiAnalysisDto {
        val latest = latestReviews()
        val titles = latest.map { it.documentId }.distinct().chunked(CHUNK)
            .flatMap { documents.findByIdIn(it) }.associateBy { it.id!! }
        return IsmsAiAnalysisDto(
            catalogueCoverage = catalogueCoverage(),
            reviewCoverage = reviewCoverage(),
            scores = scores(latest),
            lowestScored = latest.sortedBy { it.score }.take(LOWEST).map {
                val doc = titles[it.documentId]
                IsmsAiLowestScoredDto(it.documentId, doc?.docCode ?: "", doc?.title ?: "", it.score, it.verdict, it.id!!)
            },
            gaps = openGaps(latest)
        )
    }

    private fun catalogueCoverage(): IsmsAiCatalogueCoverageDto {
        val mandatory = catalogue.entries.filter { it.mandatory }
        val existing = documents.findByDocCodeIn(mandatory.map { it.docCode }).associateBy { it.docCode }
        val missing = mandatory.filter { it.docCode !in existing }
        return IsmsAiCatalogueCoverageDto(
            catalogueTotal = catalogue.entries.size,
            mandatoryTotal = mandatory.size,
            mandatoryPresent = existing.size,
            mandatoryApproved = existing.values.count { it.status == IsmsDocumentStatus.APPROVED },
            missingMandatory = missing.map { IsmsAiMissingMandatoryDto(it.code, it.title, it.clause) }
        )
    }

    private fun reviewCoverage(): IsmsAiReviewCoverageDto {
        val never = documents.findNeverReviewed(Pageable.from(0, NEVER_REVIEWED_LIMIT)).content
        return IsmsAiReviewCoverageDto(
            documentsTotal = documents.count(),
            documentsReviewed = reviews.countReviewedDocuments(),
            documentsNeverReviewed = never.map { IsmsAiUnreviewedDocumentDto(it.id!!, it.docCode, it.title) }
        )
    }

    private fun scores(latest: List<IsmsDocumentAiReview>): IsmsAiScoresDto {
        val counts = IsmsAiVerdict.entries.associate { v -> v.name to latest.count { it.verdict == v } }
        return IsmsAiScoresDto(
            averageScore = if (latest.isEmpty()) null else Math.round(latest.map { it.score }.average() * 10) / 10.0,
            verdictCounts = counts
        )
    }

    /** Open gaps are those of each document's latest review without a corrective action. */
    private fun openGaps(latest: List<IsmsDocumentAiReview>): IsmsAiGapSummaryDto {
        val open = latest.flatMap { json.readGaps(it.gapsJson) }.filter { it.correctiveActionId == null }
        val bySeverity = IsmsAiGapSeverity.entries.associate { s -> s.name to open.count { it.severity == s } }
        val byClause = open.groupingBy { it.clause?.takeIf { c -> c.isNotBlank() } ?: "unspecified" }.eachCount()
            .map { IsmsAiClauseCountDto(it.key, it.value) }
            .sortedWith(compareByDescending<IsmsAiClauseCountDto> { it.count }.thenBy { it.clause })
        return IsmsAiGapSummaryDto(bySeverity, byClause)
    }

    /** Pages through the newest review of each document; capped so a runaway table cannot exhaust memory. */
    private fun latestReviews(): List<IsmsDocumentAiReview> {
        val all = mutableListOf<IsmsDocumentAiReview>()
        var page = 0
        while (all.size < MAX_REVIEWS) {
            val chunk = reviews.findLatestPerDocument(Pageable.from(page, CHUNK))
            all += chunk.content
            if (page + 1 >= chunk.totalPages) break
            page++
        }
        return all
    }
}
