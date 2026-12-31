package com.secman.controller

import com.secman.domain.ProcessingStatus
import com.secman.dto.IsmsPage
import com.secman.dto.ProcessingActivityDto
import com.secman.dto.ProcessingActivityRequest
import com.secman.dto.ProcessingHistoryDto
import com.secman.dto.ProcessingSettingsDto
import com.secman.service.IsmsExportService
import com.secman.service.ProcessingActivityService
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
 * Records of processing activities (GDPR Art. 30). ADMIN and DPMANAGER only; the frontend gate
 * is `dataProtectionNav.ts` and must list the same roles.
 */
@Controller("/api/processing-activities")
@Secured("ADMIN", "DPMANAGER")
@ExecuteOn(TaskExecutors.BLOCKING)
open class ProcessingActivityController(
    private val service: ProcessingActivityService,
    private val exportService: IsmsExportService
) {
    @Get
    open fun list(
        @QueryValue status: ProcessingStatus?,
        @QueryValue search: String?,
        @QueryValue page: Int?,
        @QueryValue size: Int?
    ): IsmsPage<ProcessingActivityDto> = service.list(status, search, page, size)

    @Post
    open fun create(@Body request: ProcessingActivityRequest, authentication: Authentication): HttpResponse<ProcessingActivityDto> =
        HttpResponse.created(service.save(null, request, authentication.name))

    @Put("/{id}")
    open fun update(@PathVariable id: Long, @Body request: ProcessingActivityRequest, authentication: Authentication): ProcessingActivityDto =
        service.save(id, request, authentication.name)

    /** Drafts only; answers 204, or 400 for an entry that was ever active. */
    @Delete("/{id}")
    open fun delete(@PathVariable id: Long, authentication: Authentication): HttpResponse<Void> {
        service.delete(id, authentication.name)
        return HttpResponse.noContent()
    }

    @Get("/{id}/history")
    open fun history(@PathVariable id: Long, @QueryValue page: Int?, @QueryValue size: Int?): IsmsPage<ProcessingHistoryDto> =
        service.history(id, page, size)

    @Get("/settings")
    open fun settings(): ProcessingSettingsDto = service.settings()

    @Put("/settings")
    open fun saveSettings(@Body request: ProcessingSettingsDto, authentication: Authentication): ProcessingSettingsDto =
        service.saveSettings(request, authentication.name)

    @Get("/export")
    open fun export(authentication: Authentication): HttpResponse<ByteArray> =
        IsmsExcel.response(service.export(authentication.name), exportService.filename("processing_activities"))
}
