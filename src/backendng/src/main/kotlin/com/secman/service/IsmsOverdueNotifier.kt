package com.secman.service

import com.secman.domain.NotificationEventType
import com.secman.event.ChatNotificationEvent
import io.micronaut.context.annotation.Requires
import io.micronaut.context.event.ApplicationEventPublisher
import io.micronaut.scheduling.annotation.Scheduled
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory

/**
 * Daily ISMS overdue reminder over the chat channels.
 *
 * Any user can subscribe to any chat event, so the message deliberately carries no titles and
 * no counts: it only says that something is overdue and links to the dashboard, which is
 * restricted to ISMS roles.
 */
@Singleton
@Requires(notEnv = ["cli"])
open class IsmsOverdueNotifier(
    private val dashboardService: IsmsDashboardService,
    private val publisher: ApplicationEventPublisher<ChatNotificationEvent>,
    private val settings: AppSettingsService
) {
    private val log = LoggerFactory.getLogger(IsmsOverdueNotifier::class.java)

    /** Scheduled entry point; a failure is logged and swallowed so the scheduler keeps running. */
    @Scheduled(cron = "\${secman.isms.overdue-cron:0 40 6 * * *}")
    open fun run() {
        try {
            notifyIfOverdue()
        } catch (e: Exception) {
            log.warn("ISMS overdue check failed ({})", e.javaClass.simpleName)
        }
    }

    /** Returns whether a reminder was published. */
    open fun notifyIfOverdue(): Boolean {
        if (dashboardService.overdueCount() == 0L) return false
        publisher.publishEvent(
            ChatNotificationEvent(
                NotificationEventType.ISMS_ITEMS_OVERDUE,
                "ISMS items are overdue",
                "Document reviews, corrective actions or risk treatments are past their due date.",
                listOf(ChatNotificationEvent.ChatField("ISMS dashboard", settings.getBaseUrl() + "/isms"))
            )
        )
        log.info("ISMS overdue reminder published")
        return true
    }
}
