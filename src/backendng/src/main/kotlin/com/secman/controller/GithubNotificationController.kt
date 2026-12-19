package com.secman.controller

import com.secman.service.GithubNotificationService
import com.secman.service.NotificationRequest
import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.*
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.rules.SecurityRule
import io.micronaut.serde.annotation.Serdeable
import org.slf4j.LoggerFactory

/**
 * Manual GitHub owner notifications (design 7.1, R26 to R28). There is no scheduler; a send happens only
 * when this endpoint, the CLI `notify-github-repo-owners` or an MCP tool is called.
 *
 * - `POST /api/github/notifications/preview` (ADMIN, VULN, SECCHAMPION): the exact plan of a send, nothing written.
 * - `POST /api/github/notifications/send` (ADMIN, SECCHAMPION): reserves in the outbox and mails; `retryFailed` resends
 *   the FAILED rows of the current period; `force` keeps its meaning for NON_DECREASE.
 * - `GET /api/github/notifications` (ADMIN, VULN, SECCHAMPION): the paged outbox log.
 */
@Controller("/api/github")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
open class GithubNotificationController(private val notifications: GithubNotificationService) {
    private val log = LoggerFactory.getLogger(GithubNotificationController::class.java)

    /** Error body of the notification endpoints. */
    @Serdeable
    data class ErrorResponse(val error: String)

    /** Plans a notification exactly as a send would and writes nothing. */
    @Post("/notifications/preview")
    @Secured("ADMIN", "VULN", "SECCHAMPION")
    open fun preview(@Body request: NotificationRequest, authentication: Authentication): HttpResponse<*> =
        try {
            HttpResponse.ok(notifications.preview(request, authentication.name))
        } catch (e: IllegalArgumentException) {
            HttpResponse.badRequest(ErrorResponse(e.message ?: "Invalid request"))
        } catch (e: Exception) {
            log.error("GitHub notification preview failed", e)
            HttpResponse.serverError(ErrorResponse("Notification preview failed"))
        }

    /** Reserves in the outbox and mails the owners and the oversight recipients. */
    @Post("/notifications/send")
    @Secured("ADMIN", "SECCHAMPION")
    open fun send(@Body request: NotificationRequest, authentication: Authentication): HttpResponse<*> =
        try {
            HttpResponse.ok(notifications.send(request, authentication.name))
        } catch (e: IllegalArgumentException) {
            HttpResponse.badRequest(ErrorResponse(e.message ?: "Invalid request"))
        } catch (e: Exception) {
            log.error("GitHub notification send failed", e)
            HttpResponse.serverError(ErrorResponse("Notification send failed"))
        }

    @Get("/notifications")
    @Secured("ADMIN", "VULN", "SECCHAMPION")
    open fun listLog(
        @Nullable @QueryValue policy: String?,
        @Nullable @QueryValue status: String?,
        @QueryValue(defaultValue = "0") page: Int,
        @QueryValue(defaultValue = "50") size: Int
    ): HttpResponse<*> = try {
        HttpResponse.ok(notifications.list(policy, status, page, size))
    } catch (e: IllegalArgumentException) {
        HttpResponse.badRequest(ErrorResponse(e.message ?: "Invalid request"))
    }
}
