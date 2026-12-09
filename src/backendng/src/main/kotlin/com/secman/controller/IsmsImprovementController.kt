package com.secman.controller

import com.secman.domain.IsmsAuditStatus
import com.secman.domain.IsmsCorrectiveKind
import com.secman.domain.IsmsCorrectiveStatus
import com.secman.dto.IsmsAuditDto
import com.secman.dto.IsmsAuditRequest
import com.secman.dto.IsmsAuditTransitionRequest
import com.secman.dto.IsmsCorrectiveActionDto
import com.secman.dto.IsmsCorrectiveActionRequest
import com.secman.dto.IsmsCorrectiveTransitionRequest
import com.secman.dto.IsmsFindingDto
import com.secman.dto.IsmsFindingRequest
import com.secman.dto.IsmsPage
import com.secman.dto.IsmsReviewActionRequest
import com.secman.dto.IsmsReviewDto
import com.secman.dto.IsmsReviewRequest
import com.secman.service.IsmsAuditService
import com.secman.service.IsmsCorrectiveActionService
import com.secman.service.IsmsExportService
import com.secman.service.IsmsReviewService
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Delete
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.PathVariable
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.Put
import io.micronaut.http.annotation.QueryValue
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication

/** ISMS check and act: internal audits (9.2), management review (9.3), corrective actions (10). */
@Controller("/api/isms")
@Secured(IsmsRoles.ADMIN, IsmsRoles.SECCHAMPION, IsmsRoles.ISMS_MANAGER)
@ExecuteOn(TaskExecutors.BLOCKING)
open class IsmsImprovementController(
    private val auditService: IsmsAuditService,
    private val reviewService: IsmsReviewService,
    private val correctiveService: IsmsCorrectiveActionService,
    private val exportService: IsmsExportService
) {

    // ---- Audits ----------------------------------------------------------------------------

    @Get("/audits")
    open fun audits(@QueryValue status: IsmsAuditStatus?, @QueryValue page: Int?, @QueryValue size: Int?): IsmsPage<IsmsAuditDto> =
        auditService.list(status, page, size)

    @Get("/audits/findings/export")
    open fun exportFindings(authentication: Authentication): HttpResponse<ByteArray> =
        IsmsExcel.response(exportService.auditFindings(authentication.name), exportService.filename("isms_audit_findings"))

    @Get("/audits/{id}")
    open fun audit(@PathVariable id: Long): IsmsAuditDto = auditService.get(id)

    @Post("/audits")
    open fun createAudit(@Body request: IsmsAuditRequest, authentication: Authentication): HttpResponse<IsmsAuditDto> =
        HttpResponse.created(auditService.save(null, request, authentication.name))

    @Put("/audits/{id}")
    open fun updateAudit(@PathVariable id: Long, @Body request: IsmsAuditRequest, authentication: Authentication): IsmsAuditDto =
        auditService.save(id, request, authentication.name)

    /** Only PLANNED audits can be deleted; the service enforces it. */
    @Delete("/audits/{id}")
    open fun deleteAudit(@PathVariable id: Long, authentication: Authentication): HttpResponse<Void> {
        auditService.delete(id, authentication.name)
        return HttpResponse.noContent()
    }

    @Post("/audits/{id}/transition")
    open fun transitionAudit(@PathVariable id: Long, @Body request: IsmsAuditTransitionRequest, authentication: Authentication): IsmsAuditDto =
        auditService.transition(id, request.action, request.conclusion, authentication.name)

    @Get("/audits/{id}/findings")
    open fun findings(@PathVariable id: Long): List<IsmsFindingDto> = auditService.listFindings(id)

    @Post("/audits/{id}/findings")
    open fun createFinding(@PathVariable id: Long, @Body request: IsmsFindingRequest, authentication: Authentication): HttpResponse<IsmsFindingDto> =
        HttpResponse.created(auditService.saveFinding(id, null, request, authentication.name))

    @Put("/audits/{id}/findings/{findingId}")
    open fun updateFinding(
        @PathVariable id: Long,
        @PathVariable findingId: Long,
        @Body request: IsmsFindingRequest,
        authentication: Authentication
    ): IsmsFindingDto = auditService.saveFinding(id, findingId, request, authentication.name)

    /** Refused when the finding already has a corrective action. */
    @Delete("/audits/{id}/findings/{findingId}")
    open fun deleteFinding(@PathVariable id: Long, @PathVariable findingId: Long, authentication: Authentication): HttpResponse<Void> {
        auditService.deleteFinding(id, findingId, authentication.name)
        return HttpResponse.noContent()
    }

    @Post("/audits/{id}/findings/{findingId}/raise-action")
    open fun raiseAction(@PathVariable id: Long, @PathVariable findingId: Long, authentication: Authentication): HttpResponse<IsmsCorrectiveActionDto> =
        HttpResponse.created(auditService.raiseAction(id, findingId, authentication.name))

    // ---- Management reviews -------------------------------------------------------------------

    @Get("/management-reviews")
    open fun reviews(@QueryValue page: Int?, @QueryValue size: Int?): IsmsPage<IsmsReviewDto> = reviewService.list(page, size)

    @Get("/management-reviews/{id}")
    open fun review(@PathVariable id: Long): IsmsReviewDto = reviewService.get(id)

    @Post("/management-reviews")
    open fun createReview(@Body request: IsmsReviewRequest, authentication: Authentication): HttpResponse<IsmsReviewDto> =
        HttpResponse.created(reviewService.save(null, request, authentication.name))

    @Put("/management-reviews/{id}")
    open fun updateReview(@PathVariable id: Long, @Body request: IsmsReviewRequest, authentication: Authentication): IsmsReviewDto =
        reviewService.save(id, request, authentication.name)

    /** Only a DRAFT review can be deleted; a FINAL review is a record. */
    @Delete("/management-reviews/{id}")
    open fun deleteReview(@PathVariable id: Long, authentication: Authentication): HttpResponse<Void> {
        reviewService.delete(id, authentication.name)
        return HttpResponse.noContent()
    }

    @Post("/management-reviews/{id}/refresh-inputs")
    open fun refreshInputs(@PathVariable id: Long, authentication: Authentication): IsmsReviewDto =
        reviewService.refreshInputs(id, authentication.name)

    @Post("/management-reviews/{id}/finalize")
    open fun finalizeReview(@PathVariable id: Long, authentication: Authentication): IsmsReviewDto =
        reviewService.finalize(id, authentication.name)

    @Post("/management-reviews/{id}/actions")
    open fun reviewAction(
        @PathVariable id: Long,
        @Body request: IsmsReviewActionRequest,
        authentication: Authentication
    ): HttpResponse<IsmsCorrectiveActionDto> = HttpResponse.created(reviewService.addAction(id, request, authentication.name))

    // ---- Corrective actions ------------------------------------------------------------------

    @Get("/corrective-actions")
    open fun correctiveActions(
        @QueryValue status: IsmsCorrectiveStatus?,
        @QueryValue kind: IsmsCorrectiveKind?,
        @QueryValue search: String?,
        @QueryValue page: Int?,
        @QueryValue size: Int?
    ): IsmsPage<IsmsCorrectiveActionDto> = correctiveService.list(status, kind, search, page, size)

    @Get("/corrective-actions/export")
    open fun exportCorrectiveActions(authentication: Authentication): HttpResponse<ByteArray> =
        IsmsExcel.response(exportService.correctiveActions(authentication.name), exportService.filename("isms_corrective_actions"))

    @Get("/corrective-actions/{id}")
    open fun correctiveAction(@PathVariable id: Long): IsmsCorrectiveActionDto = correctiveService.get(id)

    @Post("/corrective-actions")
    open fun createCorrectiveAction(
        @Body request: IsmsCorrectiveActionRequest,
        authentication: Authentication
    ): HttpResponse<IsmsCorrectiveActionDto> = HttpResponse.created(correctiveService.create(request, authentication.name))

    @Put("/corrective-actions/{id}")
    open fun updateCorrectiveAction(
        @PathVariable id: Long,
        @Body request: IsmsCorrectiveActionRequest,
        authentication: Authentication
    ): IsmsCorrectiveActionDto = correctiveService.update(id, request, authentication.name)

    /** Only OPEN actions not raised from an audit finding can be deleted. */
    @Delete("/corrective-actions/{id}")
    open fun deleteCorrectiveAction(@PathVariable id: Long, authentication: Authentication): HttpResponse<Void> {
        correctiveService.delete(id, authentication.name)
        return HttpResponse.noContent()
    }

    @Post("/corrective-actions/{id}/transition")
    open fun transitionCorrectiveAction(
        @PathVariable id: Long,
        @Body request: IsmsCorrectiveTransitionRequest,
        authentication: Authentication
    ): IsmsCorrectiveActionDto = correctiveService.transition(id, request.to, request.note, authentication.name)
}
