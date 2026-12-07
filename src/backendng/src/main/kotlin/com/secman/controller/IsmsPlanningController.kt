package com.secman.controller

import com.secman.domain.IsmsAwarenessActivity
import com.secman.domain.IsmsControlTheme
import com.secman.domain.IsmsImplementationStatus
import com.secman.domain.IsmsTreatmentStatus
import com.secman.dto.IsmsAwarenessRequest
import com.secman.dto.IsmsControlDto
import com.secman.dto.IsmsControlRequest
import com.secman.dto.IsmsLookupItem
import com.secman.dto.IsmsObjectiveDto
import com.secman.dto.IsmsObjectiveRequest
import com.secman.dto.IsmsPage
import com.secman.dto.IsmsRiskSummary
import com.secman.dto.IsmsRiskTreatmentDto
import com.secman.dto.IsmsRiskTreatmentRequest
import com.secman.service.IsmsControlService
import com.secman.service.IsmsExportService
import com.secman.service.IsmsPlanningService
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

/**
 * ISMS planning: Statement of Applicability (6.1.3), risk treatment, objectives (6.2) and
 * awareness (7.2, 7.3), plus the requirement and risk pickers used for linking.
 */
@Controller("/api/isms")
@Secured(IsmsRoles.ADMIN, IsmsRoles.SECCHAMPION, IsmsRoles.ISMS_MANAGER)
@ExecuteOn(TaskExecutors.BLOCKING)
open class IsmsPlanningController(
    private val controlService: IsmsControlService,
    private val planningService: IsmsPlanningService,
    private val exportService: IsmsExportService
) {

    @Get("/soa")
    open fun soa(
        @QueryValue theme: IsmsControlTheme?,
        @QueryValue status: IsmsImplementationStatus?,
        @QueryValue applicable: Boolean?,
        @QueryValue search: String?
    ): List<IsmsControlDto> = controlService.list(theme, status, applicable, search)

    @Get("/soa/export")
    open fun exportSoa(authentication: Authentication): HttpResponse<ByteArray> =
        IsmsExcel.response(exportService.statementOfApplicability(authentication.name), exportService.filename("statement_of_applicability"))

    @Get("/soa/{id}")
    open fun control(@PathVariable id: Long): IsmsControlDto = controlService.get(id)

    @Put("/soa/{id}")
    open fun updateControl(@PathVariable id: Long, @Body request: IsmsControlRequest, authentication: Authentication): IsmsControlDto =
        controlService.update(id, request, authentication.name)

    @Get("/requirements")
    open fun requirements(@QueryValue search: String?, @QueryValue page: Int?, @QueryValue size: Int?): IsmsPage<IsmsLookupItem> =
        controlService.searchRequirements(search, page, size)

    @Get("/risks")
    open fun risks(@QueryValue search: String?, @QueryValue page: Int?, @QueryValue size: Int?): IsmsPage<IsmsRiskSummary> =
        controlService.searchRisks(search, page, size)

    // ---- Risk treatment --------------------------------------------------------------------

    @Get("/risk-treatments")
    open fun treatments(
        @QueryValue status: IsmsTreatmentStatus?,
        @QueryValue page: Int?,
        @QueryValue size: Int?
    ): IsmsPage<IsmsRiskTreatmentDto> = planningService.listTreatments(status, page, size)

    @Post("/risk-treatments")
    open fun createTreatment(@Body request: IsmsRiskTreatmentRequest, authentication: Authentication): HttpResponse<IsmsRiskTreatmentDto> =
        HttpResponse.created(planningService.saveTreatment(null, request, authentication.name))

    @Put("/risk-treatments/{id}")
    open fun updateTreatment(
        @PathVariable id: Long,
        @Body request: IsmsRiskTreatmentRequest,
        authentication: Authentication
    ): IsmsRiskTreatmentDto = planningService.saveTreatment(id, request, authentication.name)

    @Post("/risk-treatments/{id}/accept")
    open fun acceptTreatment(@PathVariable id: Long, authentication: Authentication): IsmsRiskTreatmentDto =
        planningService.acceptTreatment(id, authentication.name)

    /** Deletes the record and answers 204; 404 when it does not exist. */
    @Delete("/risk-treatments/{id}")
    open fun deleteTreatment(@PathVariable id: Long, authentication: Authentication): HttpResponse<Void> {
        planningService.deleteTreatment(id, authentication.name)
        return HttpResponse.noContent()
    }

    // ---- Objectives ------------------------------------------------------------------------

    @Get("/objectives")
    open fun objectives(@QueryValue page: Int?, @QueryValue size: Int?): IsmsPage<IsmsObjectiveDto> =
        planningService.listObjectives(page, size)

    @Post("/objectives")
    open fun createObjective(@Body request: IsmsObjectiveRequest, authentication: Authentication): HttpResponse<IsmsObjectiveDto> =
        HttpResponse.created(planningService.saveObjective(null, request, authentication.name))

    @Put("/objectives/{id}")
    open fun updateObjective(@PathVariable id: Long, @Body request: IsmsObjectiveRequest, authentication: Authentication): IsmsObjectiveDto =
        planningService.saveObjective(id, request, authentication.name)

    /** Deletes the record and answers 204; 404 when it does not exist. */
    @Delete("/objectives/{id}")
    open fun deleteObjective(@PathVariable id: Long, authentication: Authentication): HttpResponse<Void> {
        planningService.deleteObjective(id, authentication.name)
        return HttpResponse.noContent()
    }

    // ---- Awareness -------------------------------------------------------------------------

    @Get("/awareness")
    open fun awareness(@QueryValue page: Int?, @QueryValue size: Int?): IsmsPage<IsmsAwarenessActivity> =
        planningService.listAwareness(page, size)

    @Post("/awareness")
    open fun createAwareness(@Body request: IsmsAwarenessRequest, authentication: Authentication): HttpResponse<IsmsAwarenessActivity> =
        HttpResponse.created(planningService.saveAwareness(null, request, authentication.name))

    @Put("/awareness/{id}")
    open fun updateAwareness(@PathVariable id: Long, @Body request: IsmsAwarenessRequest, authentication: Authentication): IsmsAwarenessActivity =
        planningService.saveAwareness(id, request, authentication.name)

    /** Deletes the record and answers 204; 404 when it does not exist. */
    @Delete("/awareness/{id}")
    open fun deleteAwareness(@PathVariable id: Long, authentication: Authentication): HttpResponse<Void> {
        planningService.deleteAwareness(id, authentication.name)
        return HttpResponse.noContent()
    }
}
