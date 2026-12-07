package com.secman.controller

import com.secman.dto.IsmsAiAnalysisDto
import com.secman.dto.IsmsAiCatalogueEntryDto
import com.secman.dto.IsmsAiGenerateAllRequest
import com.secman.dto.IsmsAiGenerationRequest
import com.secman.dto.IsmsAiJobDto
import com.secman.dto.IsmsAiPartySuggestionDto
import com.secman.dto.IsmsAiPartySuggestionRequest
import com.secman.dto.IsmsAiReviewDto
import com.secman.dto.IsmsAiReviewRequest
import com.secman.dto.IsmsAiStatusDto
import com.secman.dto.IsmsCorrectiveActionDto
import com.secman.dto.IsmsPage
import com.secman.service.IsmsAiAnalysisService
import com.secman.service.IsmsAiAvailability
import com.secman.service.IsmsAiGapService
import com.secman.service.IsmsAiJobService
import com.secman.service.IsmsAiPartyService
import com.secman.service.IsmsAiReviewService
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.PathVariable
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.QueryValue
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication

/**
 * AI document generation and review (docs/ISMS.md, AI assistance). Job creation answers 202; the
 * work runs on the `ai` executor. Restricted like every ISMS controller.
 */
@Controller("/api/isms")
@Secured(IsmsRoles.ADMIN, IsmsRoles.SECCHAMPION, IsmsRoles.ISMS_MANAGER)
@ExecuteOn(TaskExecutors.BLOCKING)
open class IsmsAiController(
    private val availability: IsmsAiAvailability,
    private val jobs: IsmsAiJobService,
    private val reviews: IsmsAiReviewService,
    private val gaps: IsmsAiGapService,
    private val analysis: IsmsAiAnalysisService,
    private val partySuggestions: IsmsAiPartyService
) {

    @Get("/ai/status")
    open fun status(): IsmsAiStatusDto = availability.status()

    @Get("/ai/catalogue")
    open fun catalogue(): List<IsmsAiCatalogueEntryDto> = analysis.catalogueEntries()

    @Post("/ai/generations")
    open fun generate(@Body request: IsmsAiGenerationRequest, authentication: Authentication): HttpResponse<IsmsAiJobDto> =
        HttpResponse.accepted<IsmsAiJobDto>().body(jobs.submitGenerate(request, authentication.name))

    @Post("/ai/generations/all")
    open fun generateAll(@Body request: IsmsAiGenerateAllRequest?, authentication: Authentication): HttpResponse<IsmsAiJobDto> =
        HttpResponse.accepted<IsmsAiJobDto>().body(jobs.submitGenerateAll(request, authentication.name))

    @Post("/documents/{id}/versions/{versionId}/ai-review")
    open fun review(
        @PathVariable id: Long,
        @PathVariable versionId: Long,
        @Body request: IsmsAiReviewRequest?,
        authentication: Authentication
    ): HttpResponse<IsmsAiJobDto> =
        HttpResponse.accepted<IsmsAiJobDto>().body(jobs.submitReview(id, versionId, request, authentication.name))

    @Get("/ai/jobs")
    open fun listJobs(@QueryValue page: Int?, @QueryValue size: Int?): IsmsPage<IsmsAiJobDto> = jobs.list(page, size)

    @Get("/ai/jobs/{id}")
    open fun job(@PathVariable id: Long): IsmsAiJobDto = jobs.get(id)

    @Get("/documents/{id}/ai-reviews")
    open fun documentReviews(@PathVariable id: Long, @QueryValue page: Int?, @QueryValue size: Int?): IsmsPage<IsmsAiReviewDto> =
        reviews.list(id, page, size)

    @Post("/ai/reviews/{reviewId}/gaps/{index}/corrective-action")
    open fun raiseCorrectiveAction(
        @PathVariable reviewId: Long,
        @PathVariable index: Int,
        authentication: Authentication
    ): IsmsCorrectiveActionDto = gaps.raiseCorrectiveAction(reviewId, index, authentication.name)

    /** Synchronous: one short model call whose answer the user reviews on screen; nothing is stored. */
    @Post("/ai/interested-parties/suggestions")
    open fun suggestParties(@Body request: IsmsAiPartySuggestionRequest, authentication: Authentication): IsmsAiPartySuggestionDto =
        partySuggestions.suggest(request, authentication.name)

    @Get("/ai/analysis")
    open fun analysis(): IsmsAiAnalysisDto = analysis.analysis()
}
