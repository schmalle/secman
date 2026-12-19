package com.secman.service

import io.micronaut.context.annotation.Value
import jakarta.inject.Singleton

/** `secman.github.webhooks.*` (design sections 8 and 9). The endpoint is off unless [enabled]. */
@Singleton
open class GithubWebhookSettings(
    @Value("\${secman.github.webhooks.enabled:false}") val enabled: Boolean,
    @Value("\${secman.github.webhooks.max-body-bytes:1048576}") maxBodyBytes: Int,
    @Value("\${secman.github.webhooks.max-queued:1000}") maxQueued: Int,
    @Value("\${secman.github.webhooks.drain-batch:50}") drainBatch: Int,
    @Value("\${secman.github.webhooks.retention-days:7}") retentionDays: Long
) {
    /** The body limit, kept between 1 KiB and 8 MiB so a typo cannot switch the limit off. */
    val maxBodyBytes: Int = maxBodyBytes.coerceIn(MIN_BODY_BYTES, MAX_BODY_BYTES)
    val maxQueued: Int = maxQueued.coerceIn(1, 100_000)
    val drainBatch: Int = drainBatch.coerceIn(1, 500)
    val retentionDays: Long = retentionDays.coerceIn(1, 365)

    companion object {
        const val MIN_BODY_BYTES = 1024
        const val MAX_BODY_BYTES = 8 * 1024 * 1024

        /** Path GitHub posts to; `{connectionId}` is the SecMan connection id. */
        const val ENDPOINT_PREFIX = "/api/public/github/webhooks/"

        fun endpointPath(connectionId: Long): String = "$ENDPOINT_PREFIX$connectionId"
    }
}
