package com.secman.controller

import com.secman.dto.PqcObservationFilter
import com.secman.service.PqcReadService
import io.micronaut.core.annotation.Nullable
import io.micronaut.http.annotation.*
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication

/** Read-only post-quantum TLS readiness views over the latest per-endpoint observations. */
@Controller("/api/pqc")
@Secured("ADMIN", "VULN", "SECCHAMPION")
@ExecuteOn(TaskExecutors.BLOCKING)
open class PqcController(private val reads: PqcReadService) {
    @Get("/summary")
    open fun summary(authentication: Authentication) = reads.summary(authentication)

    @Get("/observations")
    open fun observations(
        @QueryValue(defaultValue = "0") page: Int,
        @QueryValue(defaultValue = "50") size: Int,
        @Nullable @QueryValue status: String?,
        @Nullable @QueryValue search: String?,
        authentication: Authentication
    ) = reads.observations(page, size, PqcObservationFilter(status, search), authentication)
}
