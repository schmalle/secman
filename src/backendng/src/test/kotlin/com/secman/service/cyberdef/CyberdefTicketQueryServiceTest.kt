package com.secman.service.cyberdef

import com.secman.domain.CyberdefActorKind
import com.secman.domain.CyberdefSeverity
import com.secman.domain.CyberdefTicket
import com.secman.domain.CyberdefTicketEvent
import com.secman.domain.CyberdefTicketEventType
import com.secman.domain.CyberdefTicketNotification
import com.secman.domain.CyberdefTicketResource
import com.secman.domain.CyberdefTicketStatus
import com.secman.dto.CyberdefTicketCountsDto
import com.secman.repository.CyberdefTicketEventRepository
import com.secman.repository.CyberdefTicketNotificationRepository
import com.secman.repository.CyberdefTicketRepository
import com.secman.repository.CyberdefTicketResourceRepository
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.mockk.Called
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.Duration
import java.time.Instant
import java.util.Optional

/** Unit tests for the ticket read side: scoping, filter clamping, lookups, the update feed; no database. */
class CyberdefTicketQueryServiceTest {
    private val tickets = mockk<CyberdefTicketRepository>()
    private val resources = mockk<CyberdefTicketResourceRepository>()
    private val events = mockk<CyberdefTicketEventRepository>()
    private val notifications = mockk<CyberdefTicketNotificationRepository>()
    private val access = mockk<CyberdefTicketAccess>()
    private val service = CyberdefTicketQueryService(tickets, resources, events, notifications, access)

    private val account = "123456789012"
    private val allAccounts = CyberdefAccountScope(true, emptySet())

    private fun ticket(id: Long = 42, createdAt: Instant = Instant.parse("2026-03-01T10:00:00Z"), status: CyberdefTicketStatus = CyberdefTicketStatus.OPEN) =
        CyberdefTicket(id = id, awsAccountId = account, title = "Open bucket", description = "d", severity = CyberdefSeverity.HIGH,
            status = status, createdByUserId = defender.userId, createdByUsername = "soc", createdAt = createdAt)

    /** Arguments the repository search received, one entry per call. */
    private class SearchCall {
        val allAccounts = mutableListOf<Boolean>()
        val accountIds = mutableListOf<Collection<String>>()
        val statuses = mutableListOf<Collection<CyberdefTicketStatus>>()
        val createdBy = mutableListOf<Long?>()
        val dueBefore = mutableListOf<Instant?>()
        val search = mutableListOf<String?>()
        val searchId = mutableListOf<Long?>()
        val pageable = mutableListOf<Pageable>()
    }

    private fun stubSearch(): SearchCall {
        val call = SearchCall()
        every {
            tickets.search(
                capture(call.allAccounts), capture(call.accountIds), capture(call.statuses), any(), any(),
                captureNullable(call.createdBy), captureNullable(call.dueBefore), any(), captureNullable(call.search),
                captureNullable(call.searchId), capture(call.pageable)
            )
        } returns Page.of(emptyList<CyberdefTicket>(), Pageable.from(0, 1), 0L)
        return call
    }

    private fun scoped(vararg accounts: String) =
        every { access.scope(any()) } returns CyberdefAccountScope(false, accounts.toSet())

    @Test
    fun `a caller without accounts gets an empty page and zero counts without a query`() {
        every { access.scope(owner) } returns CyberdefAccountScope(false, emptySet())

        val page = service.list(owner, CyberdefTicketFilter(page = 3, size = 10))
        val counts = service.counts(owner)

        assertThat(page.content).isEmpty()
        assertThat(listOf(page.totalElements, page.totalPages.toLong(), page.page.toLong(), page.size.toLong())).containsExactly(0L, 0L, 3L, 10L)
        assertThat(counts).isEqualTo(CyberdefTicketCountsDto(0, 0, 0, 0))
        verify { tickets wasNot Called }
    }

    @ParameterizedTest
    @CsvSource("-5,25,0,25", "0,0,0,1", "2,-3,2,1", "1,201,1,200", "0,100000,0,200", "4,200,4,200")
    fun `page and size are clamped before the repository sees them`(page: Int, size: Int, expectedPage: Int, expectedSize: Int) {
        scoped(account)
        val call = stubSearch()

        val result = service.list(owner, CyberdefTicketFilter(page = page, size = size))

        assertThat(call.pageable.single().number).isEqualTo(expectedPage)
        assertThat(call.pageable.single().size).isEqualTo(expectedSize)
        assertThat(result.page).isEqualTo(expectedPage)
        assertThat(result.size).isEqualTo(expectedSize)
    }

    @Test
    fun `an unknown sort key falls back to updatedAt and dueAt ascending is honoured`() {
        scoped(account)
        val call = stubSearch()

        service.list(owner, CyberdefTicketFilter(sort = "title; DROP TABLE x", descending = true))
        service.list(owner, CyberdefTicketFilter(sort = "dueAt", descending = false))
        service.list(owner, CyberdefTicketFilter(sort = "createdAt"))

        val orders = call.pageable.map { it.sort.orderBy.single() }
        assertThat(orders.map { it.property }).containsExactly("updatedAt", "dueAt", "createdAt")
        assertThat(orders.map { it.isAscending }).containsExactly(false, true, false)
    }

    @Test
    fun `overdue intersects with open so a closed overdue request is empty without a query`() {
        scoped(account)
        val closedOnly = service.list(owner, CyberdefTicketFilter(statuses = setOf(CyberdefTicketStatus.CLOSED), overdueOnly = true))
        assertThat(closedOnly.content).isEmpty()
        assertThat(closedOnly.totalElements).isZero()
        verify { tickets wasNot Called }

        val call = stubSearch()
        val before = Instant.now()
        service.list(owner, CyberdefTicketFilter(overdueOnly = true))
        service.list(owner, CyberdefTicketFilter(statuses = CyberdefTicketStatus.entries.toSet(), overdueOnly = true))
        service.list(owner, CyberdefTicketFilter())

        assertThat(call.statuses[0]).containsExactly(CyberdefTicketStatus.OPEN)
        assertThat(call.statuses[1]).containsExactly(CyberdefTicketStatus.OPEN)
        assertThat(call.statuses[2]).containsExactlyInAnyOrder(*CyberdefTicketStatus.entries.toTypedArray())
        assertThat(call.dueBefore[0]).isBetween(before, Instant.now())
        assertThat(call.dueBefore[2]).isNull()
    }

    @Test
    fun `search is lower-cased and LIKE wildcards and backslashes are escaped`() {
        scoped(account)
        val call = stubSearch()

        service.list(owner, CyberdefTicketFilter(search = "  100%_Done\\Now  "))

        assertThat(call.search.single()).isEqualTo("%100\\%\\_done\\\\now%")
        assertThat(call.searchId.single()).isNull()
    }

    @Test
    fun `a ticket key in the search populates the id match`() {
        scoped(account)
        val call = stubSearch()

        service.list(owner, CyberdefTicketFilter(search = "cd-2026-000042"))
        service.list(owner, CyberdefTicketFilter(search = "CD-2026-12"))

        assertThat(call.searchId).containsExactly(42L, null)
        assertThat(call.search.first()).isEqualTo("%cd-2026-000042%")
    }

    @Test
    fun `a blank or control-only search sends no search at all and a long one is cut`() {
        scoped(account)
        val call = stubSearch()

        service.list(owner, CyberdefTicketFilter(search = "   "))
        service.list(owner, CyberdefTicketFilter(search = "\n\t"))
        service.list(owner, CyberdefTicketFilter(search = "a".repeat(300)))

        assertThat(call.search[0]).isNull()
        assertThat(call.search[1]).isNull()
        assertThat(call.search[2]).isEqualTo("%" + "a".repeat(100) + "%")
    }

    @Test
    fun `createdByMe passes the caller's id and scope ids reach the repository`() {
        scoped(account)
        val call = stubSearch()

        service.list(owner, CyberdefTicketFilter(createdByMe = true))
        service.list(owner, CyberdefTicketFilter())

        assertThat(call.createdBy).containsExactly(owner.userId, null)
        assertThat(call.allAccounts).containsOnly(false)
        assertThat(call.accountIds.first()).containsExactly(account)
    }

    @Test
    fun `a global caller searches every account`() {
        every { access.scope(defender) } returns allAccounts
        val call = stubSearch()

        service.list(defender, CyberdefTicketFilter())

        assertThat(call.allAccounts).containsExactly(true)
    }

    @Test
    fun `counts add open and closed, take overdue from its own query and default missing statuses to zero`() {
        every { access.scope(owner) } returns CyberdefAccountScope(false, setOf(account))
        every { tickets.countByStatus(false, setOf(account)) } returns listOf(
            arrayOf(CyberdefTicketStatus.OPEN, 3L), arrayOf(CyberdefTicketStatus.CLOSED, 2)
        )
        every { tickets.countOverdue(false, setOf(account), setOf(CyberdefTicketStatus.OPEN), any()) } returns 1L

        assertThat(service.counts(owner)).isEqualTo(CyberdefTicketCountsDto(total = 5, open = 3, closed = 2, overdue = 1))

        every { tickets.countByStatus(false, setOf(account)) } returns listOf(arrayOf(CyberdefTicketStatus.CLOSED, 4L))
        every { tickets.countOverdue(any(), any(), any(), any()) } returns 0L
        assertThat(service.counts(owner)).isEqualTo(CyberdefTicketCountsDto(total = 4, open = 0, closed = 4, overdue = 0))
    }

    private fun visibleTo(actor: CyberdefTicketActor, ticket: CyberdefTicket, vararg kinds: CyberdefActorKind) {
        every { access.loadVisible(actor, ticket.id!!) } returns ticket
        every { access.kinds(actor, ticket) } returns kinds.toSet()
        every { tickets.findById(ticket.id!!) } returns Optional.of(ticket)
        every { resources.findByTicketIdOrderByIdAsc(ticket.id!!) } returns emptyList()
        every { events.findByTicketIdOrderByIdAsc(ticket.id!!, any()) } returns emptyList()
    }

    @Test
    fun `find by key rejects a wrong year and accepts any case`() {
        val ticket = ticket()
        visibleTo(owner, ticket, CyberdefActorKind.OWNER)

        assertThat(service.find(owner, "CD-2025-000042", null)).isEqualTo(CyberdefTicketResult.notFound)
        assertThat(service.find(owner, "CD-2026-000042", null)).isInstanceOf(CyberdefTicketResult.Ok::class.java)
        assertThat(service.find(owner, " cd-2026-000042 ", null)).isInstanceOf(CyberdefTicketResult.Ok::class.java)
    }

    @Test
    fun `find by external reference is restricted to tickets the caller created`() {
        val ticket = ticket()
        visibleTo(defender, ticket, CyberdefActorKind.DEFENDER)
        every { tickets.findByCreatedByUserIdAndExternalReference(defender.userId, "SOC-1") } returns Optional.of(ticket)
        every { tickets.findByCreatedByUserIdAndExternalReference(owner.userId, "SOC-1") } returns Optional.empty()

        assertThat((service.find(defender, null, " SOC-1 ") as CyberdefTicketResult.Ok).value.ticket.id).isEqualTo(42)
        assertThat(service.find(owner, null, "SOC-1")).isEqualTo(CyberdefTicketResult.notFound)
        verify { tickets.findByCreatedByUserIdAndExternalReference(owner.userId, "SOC-1") }
    }

    @Test
    fun `find without a usable key or reference is not found and touches nothing`() {
        assertThat(service.find(owner, null, null)).isEqualTo(CyberdefTicketResult.notFound)
        assertThat(service.find(owner, "  ", "")).isEqualTo(CyberdefTicketResult.notFound)
        assertThat(service.find(owner, "not-a-key", "SOC-1")).isEqualTo(CyberdefTicketResult.notFound)
        verify { tickets wasNot Called }
        verify { access wasNot Called }
    }

    @Test
    fun `a found ticket outside the caller's scope is not found`() {
        val ticket = ticket()
        every { tickets.findById(42) } returns Optional.of(ticket)
        every { access.loadVisible(owner, 42) } returns null

        assertThat(service.find(owner, ticket.ticketKey, null)).isEqualTo(CyberdefTicketResult.notFound)
        assertThat(service.detail(owner, 42)).isEqualTo(CyberdefTicketResult.notFound)
    }

    @Test
    fun `the owner's detail requires a comment to close and cannot manage delivery`() {
        val ticket = ticket()
        visibleTo(owner, ticket, CyberdefActorKind.OWNER)

        val detail = (service.detail(owner, 42) as CyberdefTicketResult.Ok).value

        assertThat(detail.allowedTransitions).containsExactly("CLOSED")
        assertThat(detail.commentRequiredFor).containsExactly("CLOSED")
        assertThat(detail.canManageDelivery).isFalse()
        assertThat(detail.canComment).isTrue()
    }

    @Test
    fun `the defender's detail may close without a comment and manages delivery`() {
        val ticket = ticket()
        visibleTo(defender, ticket, CyberdefActorKind.DEFENDER)

        val detail = (service.detail(defender, 42) as CyberdefTicketResult.Ok).value

        assertThat(detail.allowedTransitions).containsExactly("CLOSED")
        assertThat(detail.commentRequiredFor).isEmpty()
        assertThat(detail.canManageDelivery).isTrue()
    }

    @Test
    fun `a closed ticket offers reopen with a comment to both sides`() {
        val closed = ticket(status = CyberdefTicketStatus.CLOSED)
        visibleTo(defender, closed, CyberdefActorKind.DEFENDER)

        val detail = (service.detail(defender, 42) as CyberdefTicketResult.Ok).value

        assertThat(detail.allowedTransitions).containsExactly("OPEN")
        assertThat(detail.commentRequiredFor).containsExactly("OPEN")
    }

    @Test
    fun `a reader without a side may look but not act`() {
        val ticket = ticket()
        visibleTo(champion, ticket)

        val detail = service.detailOf(champion, ticket)

        assertThat(detail.allowedTransitions).isEmpty()
        assertThat(detail.commentRequiredFor).isEmpty()
        assertThat(detail.canComment).isFalse()
        assertThat(detail.canManageDelivery).isFalse()
    }

    @Test
    fun `detail carries cves, references, resources and the first 500 events with the ticket key`() {
        val ticket = ticket().apply {
            cveIds = "CVE-2026-1111,CVE-2026-2222"
            referenceUrls = "https://a.example.test/x\nhttps://b.example.test/y"
        }
        visibleTo(owner, ticket, CyberdefActorKind.OWNER)
        every { resources.findByTicketIdOrderByIdAsc(42) } returns
            listOf(CyberdefTicketResource(ticketId = 42, resourceType = "S3_BUCKET", identifier = "arn:aws:s3:::b", region = null))
        val page = mutableListOf<Pageable>()
        every { events.findByTicketIdOrderByIdAsc(42, capture(page)) } returns
            listOf(CyberdefTicketEvent(id = 7, ticketId = 42, actorKind = CyberdefActorKind.DEFENDER, eventType = CyberdefTicketEventType.CREATED))

        val detail = (service.detail(owner, 42) as CyberdefTicketResult.Ok).value

        assertThat(detail.cves).containsExactly("CVE-2026-1111", "CVE-2026-2222")
        assertThat(detail.references).containsExactly("https://a.example.test/x", "https://b.example.test/y")
        assertThat(detail.resources.single().identifier).isEqualTo("arn:aws:s3:::b")
        assertThat(detail.events.single().ticketKey).isEqualTo("CD-2026-000042")
        assertThat(page.single().size).isEqualTo(500)
    }

    @Test
    fun `the update feed is refused for a plain owner without reading anything`() {
        val result = service.updates(owner, 0, 10)

        assertThat((result as CyberdefTicketResult.Failed).code).isEqualTo(CyberdefTicketResult.FORBIDDEN)
        verify { events wasNot Called }
    }

    @ParameterizedTest
    @CsvSource("0,2", "-4,2", "1,2", "100,101", "500,501", "9999,501")
    fun `the update limit is clamped to 1 to 500 and one extra row is read to detect more`(limit: Int, expectedRead: Int) {
        val page = mutableListOf<Pageable>()
        every { events.findAfter(any(), any(), capture(page)) } returns emptyList()

        service.updates(defender, 0, limit)

        assertThat(page.single().size).isEqualTo(expectedRead)
    }

    @Test
    fun `the feed holds back events younger than five seconds`() {
        val settled = mutableListOf<Instant>()
        every { events.findAfter(any(), capture(settled), any()) } returns emptyList()

        val before = Instant.now()
        service.updates(defender, 0, 10)
        val after = Instant.now()

        assertThat(settled.single()).isBetween(before.minus(Duration.ofSeconds(5)), after.minus(Duration.ofSeconds(5)))
    }

    @Test
    fun `an overfull page reports more and its last id as the next cursor`() {
        val rows = (11L..13L).map { CyberdefTicketEvent(id = it, ticketId = 42, eventType = CyberdefTicketEventType.COMMENT) }
        every { events.findAfter(10, any(), any()) } returns rows
        every { tickets.findByIdIn(setOf(42L)) } returns listOf(ticket())

        val feed = (service.updates(defender, 10, 2) as CyberdefTicketResult.Ok).value

        assertThat(feed.events.map { it.id }).containsExactly(11L, 12L)
        assertThat(feed.nextCursor).isEqualTo(12L)
        assertThat(feed.hasMore).isTrue()
        assertThat(feed.events.map { it.ticketKey }).containsOnly("CD-2026-000042")
    }

    @Test
    fun `an exactly full page does not claim more`() {
        val rows = (11L..12L).map { CyberdefTicketEvent(id = it, ticketId = 42, eventType = CyberdefTicketEventType.COMMENT) }
        every { events.findAfter(10, any(), any()) } returns rows
        every { tickets.findByIdIn(any()) } returns listOf(ticket())

        val feed = (service.updates(defender, 10, 2) as CyberdefTicketResult.Ok).value

        assertThat(feed.hasMore).isFalse()
        assertThat(feed.nextCursor).isEqualTo(12L)
    }

    @Test
    fun `an empty page keeps the cursor and a negative cursor is read as zero`() {
        every { events.findAfter(any(), any(), any()) } returns emptyList()

        val feed = (service.updates(defender, 57, 10) as CyberdefTicketResult.Ok).value
        val negative = (service.updates(defender, -9, 10) as CyberdefTicketResult.Ok).value

        assertThat(feed.nextCursor).isEqualTo(57L)
        assertThat(feed.events).isEmpty()
        assertThat(feed.hasMore).isFalse()
        assertThat(negative.nextCursor).isZero()
        verify { events.findAfter(0, any(), any()) }
        verify(exactly = 0) { tickets.findByIdIn(any()) }
    }

    @Test
    fun `delivery state is for defenders only and a champion is refused before any lookup`() {
        val result = service.notifications(champion, 42)

        assertThat(result).isEqualTo(CyberdefTicketResult.defendersOnly)
        verify { access wasNot Called }
        verify { notifications wasNot Called }
    }

    @Test
    fun `delivery state of a missing ticket is not found and an existing one lists its rows`() {
        every { access.loadVisible(defender, 42) } returns null
        assertThat(service.notifications(defender, 42)).isEqualTo(CyberdefTicketResult.notFound)

        every { access.loadVisible(defender, 43) } returns ticket(43)
        every { notifications.findByTicketIdOrderByIdAsc(43) } returns listOf(
            CyberdefTicketNotification(id = 1, ticketId = 43, recipientEmail = "owner@example.test", kind = "CREATED", eventKey = "k")
        )
        val rows = (service.notifications(defender, 43) as CyberdefTicketResult.Ok).value
        assertThat(rows.map { it.recipientEmail to it.status }).containsExactly("owner@example.test" to "PENDING")
    }
}
