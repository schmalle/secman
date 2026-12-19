package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.GithubWebhookDelivery
import com.secman.domain.GithubWebhookStatus
import com.secman.repository.GithubAppConfigRepository
import com.secman.repository.GithubWebhookDeliveryRepository
import io.micronaut.data.exceptions.DataAccessException
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.micronaut.serde.annotation.Serdeable
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.security.SecureRandom
import java.time.Instant

/** Result of receiving one webhook request; the controller maps each to an HTTP status. */
sealed class GithubWebhookReceipt {
    /** Webhooks are switched off (404). */
    data object Disabled : GithubWebhookReceipt()

    /** The body exceeds the limit (413). */
    data object TooLarge : GithubWebhookReceipt()

    /** Unknown or disabled connection, no secret, or a bad signature (401, one generic body). */
    data object Unauthorized : GithubWebhookReceipt()

    /** Authentic but unusable: a missing or malformed header or payload (400). */
    data class Rejected(val reason: String) : GithubWebhookReceipt()

    /** The delivery id was seen before (200, nothing queued). */
    data object Duplicate : GithubWebhookReceipt()

    /** Authentic and stored but needing no work (200). */
    data object Ignored : GithubWebhookReceipt()

    /** The queue is full; nothing was stored (503). */
    data object Busy : GithubWebhookReceipt()

    /** Stored and queued for the worker (202). */
    data class Queued(val rowId: Long) : GithubWebhookReceipt()
}

/** A delivery row as the admin view and the MCP tool show it. */
@Serdeable
data class GithubWebhookDeliveryDto(
    val rowId: Long,
    val deliveryId: String,
    val connectionId: Long,
    val event: String,
    val action: String?,
    val receivedAt: Instant,
    val status: String,
    val routing: String,
    val repoGithubId: Long?,
    val installationId: Long?,
    val processedAt: Instant?,
    val detail: String?
)

/** Webhook state of one connection; the secret itself is never part of it, only whether one is set. */
@Serdeable
data class GithubWebhookConnectionStatus(
    val connectionId: Long,
    val displayName: String,
    val enabled: Boolean,
    val endpointPath: String,
    val secretConfigured: Boolean,
    val lastDeliveryAt: Instant?,
    val lastDeliveryStatus: String?
)

/** Switch, limits and per-connection state of the webhook endpoint. */
@Serdeable
data class GithubWebhookStatusReport(
    val webhooksEnabled: Boolean,
    val maxBodyBytes: Int,
    val queued: Long,
    val connections: List<GithubWebhookConnectionStatus>
)

/**
 * Receives GitHub webhook deliveries (design section 9). The order of the checks is the contract:
 * switch, size, signature, then everything that needs the body. Before the signature is verified nothing
 * is parsed and nothing is stored, and a missing or wrong connection answers like a wrong signature so
 * the endpoint is no oracle for which connection ids exist. Only routing facts are stored.
 */
@Singleton
open class GithubWebhookService(
    private val configs: GithubAppConfigRepository,
    private val deliveries: GithubWebhookDeliveryRepository,
    private val connections: GithubConnectionService,
    private val settings: GithubWebhookSettings,
    private val objectMapper: ObjectMapper
) {
    private val log = LoggerFactory.getLogger(GithubWebhookService::class.java)

    /** Key for the dummy HMAC of an unusable connection, so its answer takes as long as a real one. */
    private val decoyKey = ByteArray(32).also { SecureRandom().nextBytes(it) }

    /** Handles one request; [signature], [deliveryId] and [event] are the raw header values. */
    open fun receive(
        connectionId: Long,
        signature: String?,
        deliveryId: String?,
        event: String?,
        body: ByteArray
    ): GithubWebhookReceipt {
        if (!settings.enabled) return GithubWebhookReceipt.Disabled
        if (body.size > settings.maxBodyBytes) return outcome(connectionId, deliveryId, event, GithubWebhookReceipt.TooLarge, "body too large")
        if (!authentic(connectionId, signature, body)) {
            return outcome(connectionId, deliveryId, event, GithubWebhookReceipt.Unauthorized, "signature rejected")
        }
        if (deliveryId == null || !DELIVERY_ID.matches(deliveryId)) return rejected(connectionId, deliveryId, event, "invalid delivery id")
        if (event == null || !EVENT.matches(event)) return rejected(connectionId, deliveryId, event, "invalid event")
        if (deliveries.existsByDeliveryId(deliveryId)) return outcome(connectionId, deliveryId, event, GithubWebhookReceipt.Duplicate, "duplicate")
        val envelope = try {
            GithubWebhookRoutes.parse(objectMapper, body)
        } catch (e: IllegalArgumentException) {
            return rejected(connectionId, deliveryId, event, "invalid payload")
        }
        return store(connectionId, deliveryId, event, envelope)
    }

    private fun authentic(connectionId: Long, signature: String?, body: ByteArray): Boolean {
        val secret = configs.findById(connectionId).orElse(null)?.takeIf { it.isActive }?.webhookSecret?.takeIf { it.isNotBlank() }
        if (secret == null) {
            GithubWebhookSignature.hmac(decoyKey, body)
            return false
        }
        return GithubWebhookSignature.verify(secret, body, signature)
    }

    private fun store(connectionId: Long, deliveryId: String, event: String, envelope: GithubWebhookEnvelope): GithubWebhookReceipt {
        val route = GithubWebhookRoutes.route(event, envelope)
        if (route.queued && deliveries.countByStatus(GithubWebhookStatus.QUEUED) >= settings.maxQueued) {
            return outcome(connectionId, deliveryId, event, GithubWebhookReceipt.Busy, "queue full")
        }
        val row = GithubWebhookDelivery(
            deliveryId = deliveryId,
            connectionId = connectionId,
            event = event,
            action = envelope.action,
            receivedAt = Instant.now(),
            status = if (route.queued) GithubWebhookStatus.QUEUED else GithubWebhookStatus.IGNORED,
            routing = route.routing,
            repoGithubId = envelope.repositoryId,
            installationId = envelope.installationId,
            repoIds = envelope.repoIds.takeIf { it.isNotEmpty() }?.joinToString(","),
            processedAt = if (route.queued) null else Instant.now(),
            detail = route.reason
        )
        val saved = try {
            deliveries.save(row)
        } catch (e: DataAccessException) {
            if (deliveries.existsByDeliveryId(deliveryId)) {
                return outcome(connectionId, deliveryId, event, GithubWebhookReceipt.Duplicate, "duplicate")
            }
            throw e
        }
        val receipt = if (route.queued) GithubWebhookReceipt.Queued(saved.id!!) else GithubWebhookReceipt.Ignored
        return outcome(connectionId, deliveryId, event, receipt, if (route.queued) "queued" else "ignored")
    }

    private fun rejected(connectionId: Long, deliveryId: String?, event: String?, reason: String) =
        outcome(connectionId, deliveryId, event, GithubWebhookReceipt.Rejected(reason), reason)

    /** Logs delivery id, event, connection and outcome only, never the body or the signature, and returns [receipt]. */
    private fun outcome(connectionId: Long, deliveryId: String?, event: String?, receipt: GithubWebhookReceipt, what: String): GithubWebhookReceipt {
        log.info(
            "GitHub webhook received: connection={} delivery={} event={} outcome={}",
            connectionId, loggable(deliveryId), loggable(event), what
        )
        return receipt
    }

    /** Newest first; [size] is bounded. */
    open fun list(page: Int, size: Int): Page<GithubWebhookDeliveryDto> =
        deliveries.findAllOrderByIdDesc(Pageable.from(page.coerceAtLeast(0), size.coerceIn(1, MAX_PAGE_SIZE))).map(::toDto)

    /** Switch, limits and per-connection webhook state; [connectionId] narrows it to one connection. */
    open fun status(connectionId: Long? = null): GithubWebhookStatusReport {
        val all = if (connectionId != null) listOf(connections.get(connectionId)) else connections.list()
        val states = all.map { config ->
            val last = deliveries.findFirstByConnectionIdOrderByIdDesc(config.id!!)
            GithubWebhookConnectionStatus(
                connectionId = config.id!!,
                displayName = config.label(),
                enabled = config.isActive,
                endpointPath = GithubWebhookSettings.endpointPath(config.id!!),
                secretConfigured = !config.webhookSecret.isNullOrBlank(),
                lastDeliveryAt = last?.receivedAt,
                lastDeliveryStatus = last?.status
            )
        }
        return GithubWebhookStatusReport(
            webhooksEnabled = settings.enabled,
            maxBodyBytes = settings.maxBodyBytes,
            queued = deliveries.countByStatus(GithubWebhookStatus.QUEUED),
            connections = states
        )
    }

    private fun toDto(row: GithubWebhookDelivery) = GithubWebhookDeliveryDto(
        rowId = row.id!!, deliveryId = row.deliveryId, connectionId = row.connectionId, event = row.event,
        action = row.action, receivedAt = row.receivedAt, status = row.status, routing = row.routing,
        repoGithubId = row.repoGithubId, installationId = row.installationId, processedAt = row.processedAt,
        detail = row.detail
    )

    companion object {
        const val MAX_PAGE_SIZE = 100
        private val DELIVERY_ID = Regex("^[A-Za-z0-9-]{8,64}$")
        private val EVENT = Regex("^[a-z_]{1,64}$")

        /** A client-supplied header value made safe for a log line: allowed characters only, bounded. */
        internal fun loggable(value: String?): String =
            value?.take(64)?.map { if (it.isLetterOrDigit() && it.code < 128 || it in "-_.") it else '?' }?.joinToString("") ?: "-"
    }
}
