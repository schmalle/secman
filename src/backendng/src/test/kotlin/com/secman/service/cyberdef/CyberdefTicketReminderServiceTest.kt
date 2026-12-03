package com.secman.service.cyberdef

import com.secman.domain.CyberdefSeverity
import com.secman.domain.CyberdefTicket
import com.secman.domain.CyberdefTicketRecipient
import com.secman.repository.CyberdefTicketRecipientRepository
import com.secman.repository.CyberdefTicketRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.temporal.ChronoUnit

/** Unit tests for the nightly overdue selection; collaborators are mocked. */
class CyberdefTicketReminderServiceTest {
    private val tickets = mockk<CyberdefTicketRepository>()
    private val recipients = mockk<CyberdefTicketRecipientRepository>()
    private val writer = mockk<CyberdefTicketWriter>()
    private val mailer = mockk<CyberdefTicketMailer>(relaxed = true)
    private val now = Instant.parse("2026-12-03T03:00:00Z")

    private fun service(intervalDays: Long = 7) = CyberdefTicketReminderService(
        tickets, recipients, writer, mailer,
        CyberdefTicketSettings(2, 7, 30, 90, 0, false, false, 50, 600, "https://secman.example.test/", "", intervalDays)
    )

    private fun ticket(id: Long, overdueDays: Long) = CyberdefTicket(
        id = id, awsAccountId = "123456789012", title = "t", description = "d", severity = CyberdefSeverity.HIGH,
        createdByUserId = 1, createdByUsername = "soc", dueAt = now.minus(overdueDays, ChronoUnit.DAYS).minusSeconds(60)
    )

    private fun stubPages(vararg page: CyberdefTicket) {
        every { tickets.findOverdueOpen(any(), any(), any()) } answers { if (secondArg<Long>() == 0L) page.toList() else emptyList() }
        every { recipients.findByTicketIdOrderByEmailAsc(any()) } answers {
            listOf(CyberdefTicketRecipient(ticketId = firstArg(), email = "owner@example.test", source = "MAPPING"))
        }
    }

    @Test
    fun `a freshly overdue ticket is reminded in round zero and the mail is dispatched`() {
        stubPages(ticket(10, overdueDays = 1))
        every { writer.queueReminders(10, listOf("owner@example.test"), 0) } returns listOf(77L)

        val result = service().sendReminders(now)

        assertThat(result).isEqualTo(CyberdefTicketReminderService.Result(1, 1))
        verify { mailer.dispatchLater(listOf(77L)) }
    }

    @Test
    fun `the round advances once per interval so repeats are spaced out`() {
        stubPages(ticket(10, overdueDays = 15))
        every { writer.queueReminders(10, any(), 2) } returns listOf(5L)

        assertThat(service(intervalDays = 7).sendReminders(now).queued).isEqualTo(1)
        verify { writer.queueReminders(10, any(), 2) }
    }

    @Test
    fun `interval zero disables reminders without touching the database`() {
        assertThat(service(intervalDays = 0).sendReminders(now).overdueTickets).isZero()
        verify(exactly = 0) { tickets.findOverdueOpen(any(), any(), any()) }
    }

    @Test
    fun `one failing ticket does not stop the others`() {
        stubPages(ticket(10, 1), ticket(11, 1))
        every { writer.queueReminders(10, any(), any()) } throws IllegalStateException("boom")
        every { writer.queueReminders(11, any(), any()) } returns listOf(9L)

        val result = service().sendReminders(now)

        assertThat(result).isEqualTo(CyberdefTicketReminderService.Result(2, 1))
    }
}
