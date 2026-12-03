package com.secman.service.cyberdef

import com.secman.repository.CyberdefTicketRecipientRepository
import com.secman.repository.CyberdefTicketRepository
import io.micronaut.data.model.Pageable
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant

/**
 * Finds OPEN tickets past their due date and queues a reminder to the people mailed at
 * creation. A ticket is reminded on the first night it is overdue and again every
 * `secman.cyberdef.reminder.interval-days`, until someone closes it.
 *
 * Idempotent: the reminder round is part of the outbox row's unique key, so running twice in
 * one interval queues nothing new. Not transactional itself; each ticket is one short write
 * in [CyberdefTicketWriter], and SMTP happens afterwards in [CyberdefTicketMailer].
 */
@Singleton
open class CyberdefTicketReminderService(
    private val tickets: CyberdefTicketRepository,
    private val recipients: CyberdefTicketRecipientRepository,
    private val writer: CyberdefTicketWriter,
    private val mailer: CyberdefTicketMailer,
    private val settings: CyberdefTicketSettings
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Overdue tickets examined and reminder mails queued by one run. */
    data class Result(val overdueTickets: Int, val queued: Int)

    /** Queues and dispatches this night's reminders; tests pass [now] to pin the clock. */
    open fun sendReminders(now: Instant = Instant.now()): Result {
        val interval = settings.reminderIntervalDays
        if (interval <= 0) return Result(0, 0)
        var overdue = 0
        var queued = 0
        var afterId = 0L
        while (true) {
            val page = tickets.findOverdueOpen(now, afterId, Pageable.from(0, PAGE_SIZE))
            if (page.isEmpty()) break
            for (ticket in page) {
                overdue++
                val ids = remind(ticket.id!!, ticket.dueAt!!, now, interval)
                queued += ids.size
                mailer.dispatchLater(ids)
            }
            afterId = page.last().id!!
        }
        log.info("AUDIT operation=CYBERDEF_TICKET_REMINDER overdueTickets={} queued={}", overdue, queued)
        return Result(overdue, queued)
    }

    /** One ticket's failure must not stop the other tickets' reminders. */
    private fun remind(ticketId: Long, dueAt: Instant, now: Instant, intervalDays: Long): List<Long> = try {
        val round = Duration.between(dueAt, now).toDays() / intervalDays
        writer.queueReminders(ticketId, recipients.findByTicketIdOrderByEmailAsc(ticketId).map { it.email }, round)
    } catch (e: Exception) {
        log.warn("Cyberdef ticket reminder failed ticketId={} exceptionType={}", ticketId, e.javaClass.simpleName)
        emptyList()
    }

    companion object {
        private const val PAGE_SIZE = 200
    }
}
