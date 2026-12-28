package com.secman.service.cyberdef

import com.secman.domain.CyberdefActorKind
import com.secman.domain.CyberdefSeverity
import com.secman.domain.CyberdefTicket
import com.secman.domain.CyberdefTicketEvent
import com.secman.domain.CyberdefTicketEventType
import com.secman.domain.CyberdefTicketNotification
import com.secman.domain.CyberdefTicketRecipient
import com.secman.domain.CyberdefTicketResource
import com.secman.domain.CyberdefTicketStatus
import com.secman.domain.User
import com.secman.repository.CyberdefTicketEventRepository
import com.secman.repository.CyberdefTicketNotificationRepository
import com.secman.repository.CyberdefTicketRecipientRepository
import com.secman.repository.CyberdefTicketRepository
import com.secman.repository.CyberdefTicketResourceRepository
import com.secman.repository.UserRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.Optional

/** Unit tests for the transactional writer: events, outbox rows and refusals; repositories are mocked. */
class CyberdefTicketWriterTest {
    private val tickets = mockk<CyberdefTicketRepository>()
    private val resources = mockk<CyberdefTicketResourceRepository>(relaxed = true)
    private val events = mockk<CyberdefTicketEventRepository>()
    private val recipients = mockk<CyberdefTicketRecipientRepository>(relaxed = true)
    private val notifications = mockk<CyberdefTicketNotificationRepository>()
    private val users = mockk<UserRepository>()

    private val savedEvents = mutableListOf<CyberdefTicketEvent>()
    private val savedRows = mutableListOf<CyberdefTicketNotification>()

    private fun writer(notifySubmitter: Boolean = false) =
        CyberdefTicketWriter(tickets, resources, events, recipients, notifications, users, testSettings(notifySubmitter = notifySubmitter))

    private fun stored(status: CyberdefTicketStatus = CyberdefTicketStatus.OPEN, version: Long = 3) = CyberdefTicket(
        id = 10, awsAccountId = "123456789012", title = "t", description = "d", severity = CyberdefSeverity.HIGH, status = status,
        createdByUserId = defender.userId, createdByUsername = "soc", version = version,
        closedAt = if (status == CyberdefTicketStatus.CLOSED) Instant.parse("2026-03-01T00:00:00Z") else null
    )

    private fun stubStorage(ticket: CyberdefTicket) {
        every { tickets.findById(10) } returns Optional.of(ticket)
        every { tickets.update(ticket) } returns ticket
        every { events.save(any()) } answers { firstArg<CyberdefTicketEvent>().also { it.id = 100L + savedEvents.size; savedEvents += it } }
        every { notifications.saveAll(any<Iterable<CyberdefTicketNotification>>()) } answers {
            firstArg<Iterable<CyberdefTicketNotification>>().toList().onEachIndexed { i, row -> row.id = 200L + i; savedRows += row }
        }
        every { recipients.findByTicketIdOrderByEmailAsc(10) } returns
            listOf(CyberdefTicketRecipient(ticketId = 10, email = "a@example.test", source = "MAPPING"),
                CyberdefTicketRecipient(ticketId = 10, email = "b@example.test", source = "MAPPING"))
    }

    private fun done(outcome: CyberdefTicketWriter.TransitionOutcome) = (outcome as CyberdefTicketWriter.TransitionOutcome.Done).written

    @Test
    fun `closing sets closedAt and the defender's event records from, to, comment and side`() {
        val ticket = stored()
        stubStorage(ticket)

        val written = done(writer().transition(defender, 10, setOf(CyberdefActorKind.DEFENDER), CyberdefTicketStatus.CLOSED, "withdrawn", 3))

        assertThat(written.ticket.status).isEqualTo(CyberdefTicketStatus.CLOSED)
        assertThat(written.ticket.closedAt).isNotNull()
        val event = savedEvents.single()
        assertThat(event.eventType).isEqualTo(CyberdefTicketEventType.STATUS_CHANGED)
        assertThat(event.fromStatus).isEqualTo(CyberdefTicketStatus.OPEN)
        assertThat(event.toStatus).isEqualTo(CyberdefTicketStatus.CLOSED)
        assertThat(event.comment).isEqualTo("withdrawn")
        assertThat(event.actorKind).isEqualTo(CyberdefActorKind.DEFENDER)
        assertThat(event.actorUserId).isEqualTo(defender.userId)
        assertThat(event.actorUsername).isEqualTo("soc")
        assertThat(event.ticketId).isEqualTo(10L)
    }

    @Test
    fun `reopening clears closedAt`() {
        val ticket = stored(CyberdefTicketStatus.CLOSED)
        stubStorage(ticket)

        val written = done(writer().transition(defender, 10, setOf(CyberdefActorKind.DEFENDER), CyberdefTicketStatus.OPEN, "still public", null))

        assertThat(written.ticket.status).isEqualTo(CyberdefTicketStatus.OPEN)
        assertThat(written.ticket.closedAt).isNull()
        assertThat(savedEvents.single().fromStatus).isEqualTo(CyberdefTicketStatus.CLOSED)
    }

    @Test
    fun `a defender change queues DEFENDER_UPDATE to the creation recipients with distinct keys`() {
        stubStorage(stored())

        val written = done(writer().transition(defender, 10, setOf(CyberdefActorKind.DEFENDER), CyberdefTicketStatus.CLOSED, null, null))

        assertThat(written.notificationIds).containsExactly(200L, 201L)
        assertThat(savedRows.map { it.recipientEmail }).containsExactly("a@example.test", "b@example.test")
        assertThat(savedRows.map { it.kind }).containsOnly(CyberdefTicketWriter.KIND_DEFENDER_UPDATE)
        assertThat(savedRows.map { it.eventId }).containsOnly(100L)
        assertThat(savedRows.map { it.eventKey }.distinct()).hasSize(2)
    }

    @Test
    fun `an owner change mails the submitter as STATUS_CHANGED only when notify-submitter is on`() {
        stubStorage(stored())
        every { users.findById(defender.userId) } returns Optional.of(User(id = defender.userId, username = "soc", email = "soc@example.test", passwordHash = "x"))

        val silent = done(writer(notifySubmitter = false).transition(owner, 10, setOf(CyberdefActorKind.OWNER), CyberdefTicketStatus.CLOSED, "fixed", null))
        assertThat(silent.notificationIds).isEmpty()
        assertThat(savedRows).isEmpty()
        assertThat(savedEvents.single().actorKind).isEqualTo(CyberdefActorKind.OWNER)

        stubStorage(stored())
        val loud = done(writer(notifySubmitter = true).transition(owner, 10, setOf(CyberdefActorKind.OWNER), CyberdefTicketStatus.CLOSED, "fixed", null))
        assertThat(loud.notificationIds).hasSize(1)
        assertThat(savedRows.single().recipientEmail).isEqualTo("soc@example.test")
        assertThat(savedRows.single().kind).isEqualTo(CyberdefTicketWriter.KIND_STATUS_CHANGED)
    }

    @Test
    fun `an owner change with notify-submitter on but a deleted submitter queues nothing`() {
        stubStorage(stored())
        every { users.findById(defender.userId) } returns Optional.empty()

        val written = done(writer(notifySubmitter = true).transition(owner, 10, setOf(CyberdefActorKind.OWNER), CyberdefTicketStatus.CLOSED, "fixed", null))

        assertThat(written.notificationIds).isEmpty()
    }

    @Test
    fun `a missing ticket is reported and nothing is written`() {
        every { tickets.findById(10) } returns Optional.empty()

        val outcome = writer().transition(defender, 10, setOf(CyberdefActorKind.DEFENDER), CyberdefTicketStatus.CLOSED, null, null)

        assertThat(outcome).isSameAs(CyberdefTicketWriter.TransitionOutcome.Missing)
        verify(exactly = 0) { tickets.update(any()) }
        verify(exactly = 0) { events.save(any()) }
    }

    @Test
    fun `a stale version is a conflict that names the current state and writes nothing`() {
        val ticket = stored(version = 5)
        every { tickets.findById(10) } returns Optional.of(ticket)

        val outcome = writer().transition(defender, 10, setOf(CyberdefActorKind.DEFENDER), CyberdefTicketStatus.CLOSED, null, 4)

        assertThat(outcome).isEqualTo(CyberdefTicketWriter.TransitionOutcome.Conflict(5, CyberdefTicketStatus.OPEN))
        assertThat(ticket.status).isEqualTo(CyberdefTicketStatus.OPEN)
        verify(exactly = 0) { tickets.update(any()) }
        verify(exactly = 0) { events.save(any()) }
    }

    @Test
    fun `a refused move leaves the ticket, the log and the outbox untouched`() {
        val ticket = stored()
        every { tickets.findById(10) } returns Optional.of(ticket)

        val noComment = writer().transition(owner, 10, setOf(CyberdefActorKind.OWNER), CyberdefTicketStatus.CLOSED, null, null)
        val sameStatus = writer().transition(defender, 10, setOf(CyberdefActorKind.DEFENDER), CyberdefTicketStatus.OPEN, "x", null)
        val noSide = writer().transition(champion, 10, emptySet(), CyberdefTicketStatus.CLOSED, "x", null)

        assertThat((noComment as CyberdefTicketWriter.TransitionOutcome.Denied).code).isEqualTo(CyberdefTicketWorkflow.COMMENT_REQUIRED)
        assertThat((sameStatus as CyberdefTicketWriter.TransitionOutcome.Denied).code).isEqualTo(CyberdefTicketWorkflow.INVALID_TRANSITION)
        assertThat((noSide as CyberdefTicketWriter.TransitionOutcome.Denied).code).isEqualTo(CyberdefTicketWorkflow.FORBIDDEN)
        assertThat(ticket.status).isEqualTo(CyberdefTicketStatus.OPEN)
        assertThat(ticket.closedAt).isNull()
        verify(exactly = 0) { tickets.update(any()) }
        verify(exactly = 0) { events.save(any()) }
        verify(exactly = 0) { notifications.saveAll(any<Iterable<CyberdefTicketNotification>>()) }
    }

    @Test
    fun `a comment writes a COMMENT event for the given side, touches updatedAt and queues no mail`() {
        val ticket = stored(CyberdefTicketStatus.CLOSED).apply { updatedAt = Instant.parse("2026-01-01T00:00:00Z") }
        stubStorage(ticket)

        val saved = writer().comment(owner, 10, CyberdefActorKind.OWNER, "late note")

        assertThat(saved).isSameAs(ticket)
        assertThat(ticket.updatedAt).isAfter(Instant.parse("2026-01-02T00:00:00Z"))
        assertThat(ticket.status).isEqualTo(CyberdefTicketStatus.CLOSED)
        val event = savedEvents.single()
        assertThat(event.eventType).isEqualTo(CyberdefTicketEventType.COMMENT)
        assertThat(event.actorKind).isEqualTo(CyberdefActorKind.OWNER)
        assertThat(event.comment).isEqualTo("late note")
        assertThat(event.fromStatus).isNull()
        assertThat(event.toStatus).isNull()
        verify(exactly = 0) { notifications.saveAll(any<Iterable<CyberdefTicketNotification>>()) }
    }

    @Test
    fun `a comment on a missing ticket returns null and writes nothing`() {
        every { tickets.findById(10) } returns Optional.empty()

        assertThat(writer().comment(owner, 10, CyberdefActorKind.OWNER, "x")).isNull()
        verify(exactly = 0) { events.save(any()) }
    }

    @Test
    fun `creating with zero recipients stores the ticket and its event but queues nothing`() {
        every { tickets.save(any()) } answers { firstArg<CyberdefTicket>().also { it.id = 10 } }
        every { events.save(any()) } answers { firstArg<CyberdefTicketEvent>().also { it.id = 100 } }
        val input = ValidTicket(null, "123456789012", "t", CyberdefSeverity.LOW, "d", null, emptyList(), emptyList(), emptyList(), null, null)

        val written = writer().create(defender, input, CyberdefRouting(emptyList(), null, false), null, "batch")

        assertThat(written.notificationIds).isEmpty()
        assertThat(written.ticket.recipientCount).isZero()
        verify(exactly = 0) { notifications.saveAll(any<Iterable<CyberdefTicketNotification>>()) }
        verify(exactly = 0) { recipients.saveAll(any<Iterable<CyberdefTicketRecipient>>()) }
        verify(exactly = 0) { resources.saveAll(any<Iterable<CyberdefTicketResource>>()) }
    }

    @Test
    fun `creating records the recipients and one CREATED mail each under the batch key`() {
        every { tickets.save(any()) } answers { firstArg<CyberdefTicket>().also { it.id = 10 } }
        every { events.save(any()) } answers { firstArg<CyberdefTicketEvent>().also { it.id = 100 } }
        every { notifications.saveAll(any<Iterable<CyberdefTicketNotification>>()) } answers {
            firstArg<Iterable<CyberdefTicketNotification>>().toList().onEachIndexed { i, row -> row.id = 300L + i; savedRows += row }
        }
        val input = ValidTicket("REF-1", "123456789012", "t", CyberdefSeverity.LOW, "d", null, emptyList(), emptyList(), emptyList(), null, null)
        val routing = CyberdefRouting(listOf(CyberdefRecipient("a@example.test", 1, "MAPPING"), CyberdefRecipient("b@example.test", null, "WORKGROUP")), "prod", false)

        val written = writer().create(defender, input, routing, null, "batch-1")

        assertThat(written.notificationIds).containsExactly(300L, 301L)
        assertThat(written.ticket.recipientCount).isEqualTo(2)
        assertThat(savedRows.map { it.kind }).containsOnly(CyberdefTicketWriter.KIND_CREATED)
        assertThat(savedRows.map { it.batchKey }).containsOnly("batch-1")
        assertThat(savedRows.map { it.recipientEmail }).containsExactly("a@example.test", "b@example.test")
    }

    @Test
    fun `reminders skip addresses that already have a row for the round and duplicate addresses`() {
        val existing = CyberdefTicketWriter.eventKey(10, -2, CyberdefTicketWriter.KIND_OVERDUE_REMINDER, "a@example.test")
        every { notifications.existsByEventKey(any()) } answers { firstArg<String>() == existing }
        every { notifications.saveAll(any<Iterable<CyberdefTicketNotification>>()) } answers {
            firstArg<Iterable<CyberdefTicketNotification>>().toList().onEachIndexed { i, row -> row.id = 400L + i; savedRows += row }
        }

        val ids = writer().queueReminders(10, listOf("a@example.test", "b@example.test", "b@example.test"), 2)

        assertThat(ids).containsExactly(400L)
        val row = savedRows.single()
        assertThat(row.recipientEmail).isEqualTo("b@example.test")
        assertThat(row.kind).isEqualTo(CyberdefTicketWriter.KIND_OVERDUE_REMINDER)
        assertThat(row.eventId).isNull()
        assertThat(row.eventKey).isEqualTo(CyberdefTicketWriter.eventKey(10, -2, CyberdefTicketWriter.KIND_OVERDUE_REMINDER, "b@example.test"))
    }

    @Test
    fun `a round whose reminders all exist queues and saves nothing`() {
        every { notifications.existsByEventKey(any()) } returns true

        assertThat(writer().queueReminders(10, listOf("a@example.test"), 0)).isEmpty()
        verify(exactly = 0) { notifications.saveAll(any<Iterable<CyberdefTicketNotification>>()) }
    }

    @Test
    fun `the event key is 64 hex digits and differs per ticket, event, kind and recipient`() {
        val base = CyberdefTicketWriter.eventKey(10, 1, "CREATED", "a@example.test")

        assertThat(base).matches("[0-9a-f]{64}")
        val others = listOf(
            CyberdefTicketWriter.eventKey(11, 1, "CREATED", "a@example.test"),
            CyberdefTicketWriter.eventKey(10, 2, "CREATED", "a@example.test"),
            CyberdefTicketWriter.eventKey(10, 1, "STATUS_CHANGED", "a@example.test"),
            CyberdefTicketWriter.eventKey(10, 1, "CREATED", "b@example.test"),
            CyberdefTicketWriter.eventKey(10, -1, "CREATED", "a@example.test")
        )
        assertThat(others).doesNotContain(base).doesNotHaveDuplicates()
        assertThat(CyberdefTicketWriter.eventKey(10, 1, "CREATED", "a@example.test")).isEqualTo(base)
    }

    @Test
    fun `reminder keys differ per round and never collide with an event key of the same number`() {
        val round1 = CyberdefTicketWriter.eventKey(10, -1, CyberdefTicketWriter.KIND_OVERDUE_REMINDER, "a@example.test")
        val round2 = CyberdefTicketWriter.eventKey(10, -2, CyberdefTicketWriter.KIND_OVERDUE_REMINDER, "a@example.test")
        val event1 = CyberdefTicketWriter.eventKey(10, 1, CyberdefTicketWriter.KIND_OVERDUE_REMINDER, "a@example.test")

        assertThat(setOf(round1, round2, event1)).hasSize(3)
    }
}
