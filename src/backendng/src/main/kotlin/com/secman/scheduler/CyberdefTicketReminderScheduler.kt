package com.secman.scheduler

import com.secman.service.cyberdef.CyberdefTicketReminderService
import io.micronaut.scheduling.annotation.Scheduled
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory

/**
 * Nightly job reminding the account owners of OPEN Cyber Defence tickets that are past their
 * due date. The selection and repeat logic live in [CyberdefTicketReminderService].
 */
@Singleton
open class CyberdefTicketReminderScheduler(
    private val reminders: CyberdefTicketReminderService
) {
    private val logger = LoggerFactory.getLogger(CyberdefTicketReminderScheduler::class.java)

    /** Every night at 03:00, after the 02:30 CrowdStrike cleanup. */
    @Scheduled(cron = "0 0 3 * * ?")
    open fun sendOverdueReminders() {
        try {
            val result = reminders.sendReminders()
            logger.info("Cyberdef ticket reminders done: {} overdue, {} mails queued", result.overdueTickets, result.queued)
        } catch (e: Exception) {
            logger.error("Failed to process cyberdef ticket reminders", e)
        }
    }
}
