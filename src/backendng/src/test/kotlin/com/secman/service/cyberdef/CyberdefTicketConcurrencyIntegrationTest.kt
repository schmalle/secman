package com.secman.service.cyberdef

import com.secman.domain.CyberdefTicketEventType
import com.secman.domain.CyberdefTicketStatus
import com.secman.domain.User
import com.secman.domain.UserMapping
import com.secman.repository.CyberdefTicketEventRepository
import com.secman.repository.CyberdefTicketNotificationRepository
import com.secman.repository.CyberdefTicketRepository
import com.secman.repository.UserMappingRepository
import com.secman.repository.UserRepository
import com.secman.testutil.BaseIntegrationTest
import com.secman.testutil.TestDataFactory
import io.micronaut.data.model.Pageable
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Races and nightly reminders against the real database. Threads start behind a latch;
 * mail dispatch is asynchronous, so no assertion looks at a delivery status.
 */
@MicronautTest(environments = ["test"], transactional = false, startApplication = false)
class CyberdefTicketConcurrencyIntegrationTest : BaseIntegrationTest() {
    @Inject lateinit var service: CyberdefTicketService
    @Inject lateinit var submissions: CyberdefTicketSubmissionService
    @Inject lateinit var reminders: CyberdefTicketReminderService
    @Inject lateinit var tickets: CyberdefTicketRepository
    @Inject lateinit var events: CyberdefTicketEventRepository
    @Inject lateinit var notifications: CyberdefTicketNotificationRepository
    @Inject lateinit var users: UserRepository
    @Inject lateinit var mappings: UserMappingRepository

    private val tag = System.nanoTime().toString().takeLast(8)
    private val ownedAccount = "1" + tag.padStart(11, '0')
    private lateinit var socUser: User
    private lateinit var ownerUser: User

    @BeforeAll
    fun seed() {
        fun save(name: String, vararg roles: User.Role) =
            users.save(TestDataFactory.createUserWithRoles("$name$tag", "$name$tag@example.test", *roles))
        socUser = save("csoc", User.Role.USER, User.Role.CYBERDEF)
        ownerUser = save("cowner", User.Role.USER)
        mappings.save(UserMapping(email = ownerUser.email, user = ownerUser, awsAccountId = ownedAccount, awsAccountName = "payments-prod", domain = null))
    }

    private fun actorOf(user: User) = CyberdefTicketActor(user.id!!, user.username, user.email, user.roles.map { it.name }.toSet())

    /** A new actor each time: an actor caches its account set for one request only. */
    private fun soc() = actorOf(socUser)

    private fun fields(reference: String) = CyberdefTicketFields(
        externalReference = reference, awsAccountId = ownedAccount, title = "Finding $reference", severity = "HIGH", description = "Details for $reference")

    private fun createTicket(reference: String): Long {
        val result = (submissions.create(soc(), CyberdefTicketCreateRequest(fields(reference))) as CyberdefTicketResult.Ok).value
        assertThat(result.outcome).isEqualTo("CREATED")
        return result.ticketId!!
    }

    private fun makeOverdue(ticketId: Long, daysAgo: Long) {
        val ticket = tickets.findById(ticketId).get()
        ticket.dueAt = Instant.now().minus(Duration.ofDays(daysAgo)).minusSeconds(60)
        tickets.update(ticket)
    }

    /** Runs [tasks] on separate threads released together; fails after bounded waits instead of hanging. */
    private fun <T> race(vararg tasks: () -> T): List<T> {
        val pool = Executors.newFixedThreadPool(tasks.size)
        try {
            val ready = CountDownLatch(tasks.size)
            val start = CountDownLatch(1)
            val futures = tasks.map { task ->
                pool.submit(Callable {
                    ready.countDown()
                    check(start.await(30, TimeUnit.SECONDS)) { "start signal never came" }
                    task()
                })
            }
            assertThat(ready.await(30, TimeUnit.SECONDS)).isTrue()
            start.countDown()
            return futures.map { it.get(60, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun overdueReminders(ticketId: Long) =
        notifications.findByTicketIdOrderByIdAsc(ticketId).filter { it.kind == CyberdefTicketWriter.KIND_OVERDUE_REMINDER }

    @Test
    fun `two closers with the same expected version produce one change and one conflict`() {
        val ticketId = createTicket("CONC-CLOSE-$tag")
        val version = tickets.findById(ticketId).get().version

        val results = race(
            { service.transition(soc(), ticketId, "CLOSED", "first", version) },
            { service.transition(soc(), ticketId, "CLOSED", "second", version) }
        )

        assertThat(results.filterIsInstance<CyberdefTicketResult.Ok<*>>()).hasSize(1)
        val failures = results.filterIsInstance<CyberdefTicketResult.Failed>()
        assertThat(failures.map { it.code }).containsExactly(CyberdefTicketResult.VERSION_CONFLICT)
        val changes = events.findByTicketIdOrderByIdAsc(ticketId, Pageable.from(0, 50)).filter { it.eventType == CyberdefTicketEventType.STATUS_CHANGED }
        assertThat(changes).hasSize(1)
        assertThat(tickets.findById(ticketId).get().status).isEqualTo(CyberdefTicketStatus.CLOSED)
        assertThat(tickets.findById(ticketId).get().version).isEqualTo(version + 1)
    }

    @Test
    fun `two submissions of one external reference create one ticket, one duplicate and one mail`() {
        val reference = "CONC-DUP-$tag"

        val results = race(
            { (submissions.create(soc(), CyberdefTicketCreateRequest(fields(reference))) as CyberdefTicketResult.Ok).value },
            { (submissions.create(soc(), CyberdefTicketCreateRequest(fields(reference))) as CyberdefTicketResult.Ok).value }
        )

        assertThat(results.map { it.outcome }).containsExactlyInAnyOrder("CREATED", "DUPLICATE")
        assertThat(results.map { it.ticketId }.distinct()).hasSize(1)
        val stored = tickets.findByCreatedByUserIdAndExternalReferenceIn(socUser.id!!, listOf(reference))
        assertThat(stored).hasSize(1)
        assertThat(notifications.findByTicketIdOrderByIdAsc(stored.single().id!!)).hasSize(1)
        assertThat(events.findByTicketIdOrderByIdAsc(stored.single().id!!, Pageable.from(0, 50))).hasSize(1)
    }

    @Test
    fun `an overdue ticket is reminded once per interval and a second run queues nothing new`() {
        val ticketId = createTicket("CONC-REMIND-$tag")
        makeOverdue(ticketId, daysAgo = 1)
        val now = Instant.now()

        reminders.sendReminders(now)
        assertThat(overdueReminders(ticketId).map { it.recipientEmail }).containsExactly(ownerUser.email)

        reminders.sendReminders(now.plus(Duration.ofHours(2)))
        reminders.sendReminders(now.plus(Duration.ofDays(3)))
        assertThat(overdueReminders(ticketId)).hasSize(1)

        reminders.sendReminders(now.plus(Duration.ofDays(8)))
        assertThat(overdueReminders(ticketId)).hasSize(2)
        assertThat(overdueReminders(ticketId).map { it.eventKey }.distinct()).hasSize(2)
    }

    @Test
    fun `two simultaneous reminder runs queue each reminder once`() {
        val ticketId = createTicket("CONC-REMIND-RACE-$tag")
        makeOverdue(ticketId, daysAgo = 2)
        val now = Instant.now()

        race({ reminders.sendReminders(now) }, { reminders.sendReminders(now) })

        assertThat(overdueReminders(ticketId)).hasSize(1)
    }

    @Test
    fun `a closed ticket and a ticket not yet due are never reminded`() {
        val closed = createTicket("CONC-REMIND-CLOSED-$tag")
        makeOverdue(closed, daysAgo = 3)
        assertThat(service.transition(soc(), closed, "CLOSED", null, null)).isInstanceOf(CyberdefTicketResult.Ok::class.java)
        val notDue = createTicket("CONC-REMIND-FUTURE-$tag")

        reminders.sendReminders(Instant.now())

        assertThat(overdueReminders(closed)).isEmpty()
        assertThat(overdueReminders(notDue)).isEmpty()
    }
}
