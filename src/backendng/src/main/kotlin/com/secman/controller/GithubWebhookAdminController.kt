package com.secman.controller

import com.secman.service.GithubConnectionService
import com.secman.service.GithubWebhookService
import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.QueryValue
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.rules.SecurityRule
import io.micronaut.serde.annotation.Serdeable

/**
 * ADMIN view of the webhook queue (design R30): `GET /api/github/webhooks/deliveries` (paged, newest
 * first) and `GET /api/github/webhooks/status` (switch, limits, per-connection endpoint path, whether a
 * secret is configured, last delivery). Neither returns a secret or a payload. The receiving endpoint
 * itself is [GithubWebhookController].
 */
@Controller("/api/github/webhooks")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
open class GithubWebhookAdminController(private val webhooks: GithubWebhookService) {

    /** Error body of the admin routes. */
    @Serdeable
    data class ErrorResponse(val error: String)

    @Get("/deliveries")
    @Secured("ADMIN")
    open fun deliveries(
        @QueryValue(defaultValue = "0") page: Int,
        @QueryValue(defaultValue = "20") size: Int
    ): HttpResponse<*> = HttpResponse.ok(webhooks.list(page, size))

    /** Webhook switch, limits and per-connection state; 404 for an unknown connection id. */
    @Get("/status")
    @Secured("ADMIN")
    open fun status(@Nullable @QueryValue connectionId: Long?): HttpResponse<*> = try {
        HttpResponse.ok(webhooks.status(connectionId))
    } catch (e: GithubConnectionService.ConnectionNotFoundException) {
        HttpResponse.notFound(ErrorResponse("GitHub connection not found"))
    }
}
