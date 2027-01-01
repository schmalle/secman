package com.secman.controller

import com.secman.dto.PqcAssetFilter
import com.secman.dto.PqcObservationFilter
import com.secman.dto.PqcSendRequest
import com.secman.service.PqcOwnerMailService
import com.secman.service.PqcReadService
import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.*
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import java.time.LocalDate

/** Post-quantum TLS readiness views over the latest per-endpoint observations, and the owner mail. */
@Controller("/api/pqc")
@Secured("ADMIN", "VULN", "SECCHAMPION")
@ExecuteOn(TaskExecutors.BLOCKING)
open class PqcController(private val reads: PqcReadService, private val mail: PqcOwnerMailService) {
    @Get("/summary")
    open fun summary(authentication: Authentication) = reads.summary(authentication)

    @Get("/observations")
    open fun observations(
        @QueryValue(defaultValue = "0") page: Int,
        @QueryValue(defaultValue = "50") size: Int,
        @Nullable @QueryValue status: String?,
        @Nullable @QueryValue search: String?,
        @Nullable @QueryValue assetId: Long?,
        authentication: Authentication
    ) = reads.observations(page, size, PqcObservationFilter(status, search, assetId), authentication)

    @Get("/trend")
    open fun trend(
        @QueryValue(defaultValue = "12") weeks: Int,
        @Nullable @QueryValue assetId: Long?,
        authentication: Authentication
    ) = reads.trend(weeks, assetId, authentication)

    @Get("/assets")
    open fun assets(
        @QueryValue(defaultValue = "0") page: Int,
        @QueryValue(defaultValue = "50") size: Int,
        @Nullable @QueryValue verdict: String?,
        @Nullable @QueryValue search: String?,
        authentication: Authentication
    ) = reads.assets(page, size, PqcAssetFilter(verdict, search), authentication)

    @Get("/assets/export")
    @Produces(XLSX)
    open fun export(
        @Nullable @QueryValue verdict: String?,
        @Nullable @QueryValue search: String?,
        authentication: Authentication
    ): HttpResponse<ByteArray> =
        HttpResponse.ok(reads.export(PqcAssetFilter(verdict, search), authentication))
            .header("Content-Disposition", "attachment; filename=\"pqc_readiness_${LocalDate.now()}.xlsx\"")

    /** Owner status mail; `dryRun` defaults to true so an empty body never sends. */
    @Post("/notifications/send")
    @Secured("ADMIN")
    open fun send(@Body request: PqcSendRequest, authentication: Authentication) =
        mail.send(request, authentication.name)

    private companion object {
        const val XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    }
}
