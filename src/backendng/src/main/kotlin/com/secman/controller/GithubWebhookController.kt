package com.secman.controller

import com.secman.service.GithubWebhookReceipt
import com.secman.service.GithubWebhookService
import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Header
import io.micronaut.http.annotation.PathVariable
import io.micronaut.http.annotation.Post
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.rules.SecurityRule

/**
 * Where GitHub delivers webhooks (design section 9, R33): `POST /api/public/github/webhooks/{connectionId}`.
 *
 * **`IS_ANONYMOUS` is an explicit decision.** GitHub cannot present a SecMan session, cookie or API key,
 * so the request carries no SecMan credential. The control is the HMAC-SHA256 signature over the raw
 * body with the secret stored on the connection, verified in [GithubWebhookService] before the body is
 * parsed or anything is stored. The endpoint answers 404 until `secman.github.webhooks.enabled` is
 * set. `application.yml` lists the path as anonymous next to the other public token routes, so a stale
 * session cookie cannot turn a delivery into a 401 from the JWT filter.
 *
 * - The body is bound as raw bytes (`byte[]`), never as JSON, so the signature covers exactly what
 *   GitHub sent. [com.secman.filter.GithubWebhookRequestFilter] rejects an oversized or length-less
 *   request before the body is buffered.
 * - CSRF does not apply: there is no ambient credential for a cross-site request to ride on, and the
 *   signature cannot be produced by a browser.
 * - Every authentication failure answers the same 401 body. The handler only enqueues (202); a worker
 *   reads GitHub afterwards.
 */
@Controller("/api/public/github/webhooks")
@Secured(SecurityRule.IS_ANONYMOUS)
@ExecuteOn(TaskExecutors.BLOCKING)
open class GithubWebhookController(private val webhooks: GithubWebhookService) {

    /** Receives one delivery; see [GithubWebhookReceipt] for the status each outcome maps to. */
    @Post("/{connectionId}")
    @Secured(SecurityRule.IS_ANONYMOUS)
    open fun receive(
        @PathVariable connectionId: Long,
        @Nullable @Header("X-Hub-Signature-256") signature: String?,
        @Nullable @Header("X-GitHub-Delivery") delivery: String?,
        @Nullable @Header("X-GitHub-Event") event: String?,
        @Nullable @Body body: ByteArray?
    ): HttpResponse<Map<String, String>> =
        when (val receipt = webhooks.receive(connectionId, signature, delivery, event, body ?: ByteArray(0))) {
            is GithubWebhookReceipt.Queued -> HttpResponse.accepted<Map<String, String>>().body(mapOf("status" to "queued"))
            GithubWebhookReceipt.Ignored -> HttpResponse.ok(mapOf("status" to "ignored"))
            GithubWebhookReceipt.Duplicate -> HttpResponse.ok(mapOf("status" to "duplicate"))
            GithubWebhookReceipt.Disabled -> HttpResponse.notFound()
            GithubWebhookReceipt.TooLarge -> HttpResponse.status<Map<String, String>>(HttpStatus.REQUEST_ENTITY_TOO_LARGE)
                .body(mapOf("error" to "Payload too large"))
            GithubWebhookReceipt.Unauthorized -> HttpResponse.status<Map<String, String>>(HttpStatus.UNAUTHORIZED)
                .body(mapOf("error" to "Unauthorized"))
            GithubWebhookReceipt.Busy -> HttpResponse.status<Map<String, String>>(HttpStatus.SERVICE_UNAVAILABLE)
                .header("Retry-After", "60").body(mapOf("error" to "Queue full, retry later"))
            is GithubWebhookReceipt.Rejected -> HttpResponse.badRequest(mapOf("error" to receipt.reason))
        }
}
