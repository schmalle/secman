package com.secman.service

import com.secman.domain.NotificationEventType
import com.secman.event.ChatNotificationEvent
import io.micronaut.context.event.ApplicationEventPublisher
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.transaction.annotation.TransactionalEventListener
import io.micronaut.transaction.annotation.TransactionalEventListener.TransactionPhase
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory

/** An endpoint of this asset moved from post-quantum capable to classical inside the running transaction. */
data class PqcReadinessDegradedEvent(val assetId: Long)

/** Turns a committed degradation into a chat notification. */
@Singleton
open class PqcDegradationListener(
    private val publisher: ApplicationEventPublisher<ChatNotificationEvent>,
    private val settings: AppSettingsService
) {
    private val log = LoggerFactory.getLogger(PqcDegradationListener::class.java)

    /** Any user can subscribe to any chat event, so the message names no host: it only links to the page. */
    @TransactionalEventListener(TransactionPhase.AFTER_COMMIT)
    open fun degraded(event: PqcReadinessDegradedEvent) {
        // The thread still carries the committed, closed session, and the async chat dispatcher would
        // inherit it. An empty context makes both this settings read and the dispatcher open their own.
        val detached = PropagatedContext.empty().propagate()
        try {
            publisher.publishEvent(ChatNotificationEvent(
                NotificationEventType.PQC_READINESS_DEGRADED,
                "Post-quantum readiness got worse",
                "A scanned endpoint no longer uses a post-quantum key exchange.",
                listOf(ChatNotificationEvent.ChatField("Post-quantum readiness", settings.getBaseUrl() + "/vulnerabilities/pqc"))
            ))
            log.info("PQC degradation notification published: assetId={}", event.assetId)
        } catch (e: Exception) {
            // The import is already committed; a lost chat message must not turn it into an error.
            log.warn("PQC degradation notification failed: assetId={} ({})", event.assetId, e.javaClass.simpleName)
        } finally {
            detached.close()
        }
    }
}
