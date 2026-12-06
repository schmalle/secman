package com.secman.mcp.tools

import com.secman.dto.CyberdefBatchResultDto
import com.secman.dto.CyberdefTicketDetailDto
import com.secman.dto.CyberdefTicketPageDto
import com.secman.dto.CyberdefUpdatesDto
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Create, query and retire tickets through the MCP tool classes, against the real database. */
@MicronautTest(environments = ["test"], transactional = false, startApplication = false)
class CyberdefTicketMcpLifecycleIntegrationTest : CyberdefMcpTestBase() {

    @Test
    fun `create returns CREATED with a ticketKey and routes to the mapped owner`() {
        val created = create("LC-CREATE-$tag")
        assertThat(created.outcome).isEqualTo("CREATED")
        assertThat(created.ticketKey).matches("CD-\\d{4}-\\d{6}")
        assertThat(created.recipients).containsExactly(owner.email)
    }

    @Test
    fun `the same externalReference is a DUPLICATE with the original key`() {
        val first = create("LC-DUP-$tag")
        val before = tickets.count()
        val second = create("LC-DUP-$tag")
        assertThat(second.outcome).isEqualTo("DUPLICATE")
        assertThat(second.ticketKey).isEqualTo(first.ticketKey)
        assertThat(tickets.count()).isEqualTo(before)
        assertThat(notifications.findByTicketIdOrderByIdAsc(first.ticketId!!)).hasSize(1)
    }

    @Test
    fun `a dry run returns WOULD_CREATE and stores nothing`() {
        val before = tickets.count()
        val preview = create("LC-DRY-$tag", delivery = mapOf("dryRun" to true))
        assertThat(preview.outcome).isEqualTo("WOULD_CREATE")
        assertThat(preview.ticketKey).isNull()
        assertThat(tickets.count()).isEqualTo(before)
    }

    @Test
    fun `batch of two for different accounts creates two and an unroutable third is rejected`() {
        val good = listOf(ticketMap("LC-B1-$tag"), ticketMap("LC-B2-$tag", account = otherAccount))
        val twoCreated: CyberdefBatchResultDto = call(createManyTool, defence(), mapOf("tickets" to good)).value()
        assertThat(twoCreated.created).isEqualTo(2)
        assertThat(twoCreated.rejected).isEqualTo(0)

        val mixed: CyberdefBatchResultDto = call(createManyTool, defence(),
            mapOf("tickets" to good + ticketMap("LC-B3-$tag", account = unroutableAccount))).value()
        assertThat(mixed.duplicates).isEqualTo(2)
        assertThat(mixed.rejected).isEqualTo(1)
        assertThat(mixed.results.last().errorCode).isEqualTo("UNROUTABLE_ACCOUNT")
    }

    @Test
    fun `get finds the ticket by ticketId, by ticketKey and by externalReference`() {
        val created = create("LC-GET-$tag")
        val byId = detail(created.ticketId!!)
        val byKey: CyberdefTicketDetailDto = call(getTool, defence(), mapOf("ticketKey" to created.ticketKey!!)).value()
        val byRef: CyberdefTicketDetailDto = call(getTool, defence(), mapOf("externalReference" to "LC-GET-$tag")).value()
        assertThat(setOf(byId.ticket.id, byKey.ticket.id, byRef.ticket.id)).containsExactly(created.ticketId)
        assertThat(byId.ticket.status).isEqualTo("OPEN")
        assertThat(byId.allowedTransitions).contains("CLOSED")
        assertThat(byId.resources).isNotEmpty()
    }

    @Test
    fun `list filters by status, severity, account, search and createdByMe`() {
        val high = create("LC-LIST-H-$tag", severity = "HIGH")
        val low = create("LC-LIST-L-$tag", account = otherAccount, severity = "LOW")
        fun ids(args: Map<String, Any>) = call(listTool, defence(), args).value<CyberdefTicketPageDto>().content.map { it.id }
        assertThat(ids(mapOf("q" to "LC-LIST-H-$tag"))).containsExactly(high.ticketId)
        assertThat(ids(mapOf("severity" to listOf("LOW"), "awsAccountId" to otherAccount, "q" to "LC-LIST-"))).containsExactly(low.ticketId)
        assertThat(ids(mapOf("status" to listOf("CLOSED"), "q" to "LC-LIST-H-$tag"))).isEmpty()
        assertThat(ids(mapOf("createdByMe" to true, "q" to "LC-LIST-H-$tag"))).containsExactly(high.ticketId)
        assertThat(call(listTool, defence(), mapOf("size" to 201)).value<CyberdefTicketPageDto>().size)
            .describedAs("size is clamped to 200, as documented").isEqualTo(200)
    }

    @Test
    fun `owner sees the ticket through the my tools and another owner does not`() {
        val created = create("LC-MY-$tag")
        val mine: CyberdefTicketPageDto = call(listMyTool, ownerCtx(), mapOf("q" to "LC-MY-$tag")).value()
        assertThat(mine.content.map { it.id }).containsExactly(created.ticketId)
        assertThat(call(getMyTool, ownerCtx(), mapOf("id" to created.ticketId!!)).value<CyberdefTicketDetailDto>().ticket.ticketKey)
            .isEqualTo(created.ticketKey)
        assertThat(call(getMyTool, ownerCtx(otherOwner), mapOf("id" to created.ticketId!!)).error()).startsWith("NOT_FOUND")
        assertThat(call(listMyTool, ownerCtx(otherOwner), mapOf("q" to "LC-MY-$tag")).value<CyberdefTicketPageDto>().content).isEmpty()
    }

    @Test
    fun `retire - defence closes with a reason, the ticket stays readable as CLOSED with history`() {
        val created = create("LC-RETIRE-$tag")
        val open = detail(created.ticketId!!)
        val closed: CyberdefTicketDetailDto = call(setStatusTool, defence(), mapOf(
            "id" to created.ticketId!!, "toStatus" to "CLOSED", "comment" to "Withdrawn: raised in error",
            "expectedVersion" to open.ticket.version)).value()
        assertThat(closed.ticket.status).isEqualTo("CLOSED")
        assertThat(closed.closedAt).isNotNull()
        val reread = detail(created.ticketId!!)
        assertThat(reread.events.map { it.toStatus }).contains("CLOSED")
        val ids = { status: String -> call(listTool, defence(), mapOf("status" to listOf(status), "q" to "LC-RETIRE-$tag"))
            .value<CyberdefTicketPageDto>().content.map { it.id } }
        assertThat(ids("CLOSED")).containsExactly(created.ticketId)
        assertThat(ids("OPEN")).isEmpty()
    }

    @Test
    fun `reopen requires a comment and returns to OPEN with a higher version`() {
        val created = create("LC-REOPEN-$tag")
        val ticketId = created.ticketId!!
        call(setStatusTool, defence(), mapOf("id" to ticketId, "toStatus" to "CLOSED"))
        val closedVersion = detail(ticketId).ticket.version
        assertThat(call(setStatusTool, defence(), mapOf("id" to ticketId, "toStatus" to "OPEN")).error()).startsWith("COMMENT_REQUIRED")
        val reopened: CyberdefTicketDetailDto = call(setStatusTool, defence(),
            mapOf("id" to ticketId, "toStatus" to "OPEN", "comment" to "Needs more work")).value()
        assertThat(reopened.ticket.status).isEqualTo("OPEN")
        assertThat(reopened.ticket.version).isGreaterThan(closedVersion)
    }

    @Test
    fun `owner closes with a note and the event is recorded as OWNER`() {
        val created = create("LC-OWNERCLOSE-$tag")
        val closed: CyberdefTicketDetailDto = call(updateMyTool, ownerCtx(), mapOf(
            "id" to created.ticketId!!, "toStatus" to "CLOSED", "comment" to "Removed public access")).value()
        assertThat(closed.ticket.status).isEqualTo("CLOSED")
        assertThat(closed.events.last { it.toStatus == "CLOSED" }.actorKind).isEqualTo("OWNER")
    }

    @Test
    fun `a comment on a closed ticket is accepted and queues no mail`() {
        val created = create("LC-COMMENT-$tag")
        val ticketId = created.ticketId!!
        call(setStatusTool, defence(), mapOf("id" to ticketId, "toStatus" to "CLOSED"))
        val mailBefore = notifications.findByTicketIdOrderByIdAsc(ticketId).size
        val eventsBefore = detail(ticketId).events.size
        call(commentTool, ownerCtx(), mapOf("id" to ticketId, "comment" to "Thanks, confirmed"))
        assertThat(detail(ticketId).events).hasSize(eventsBefore + 1)
        assertThat(notifications.findByTicketIdOrderByIdAsc(ticketId)).hasSize(mailBefore)
    }

    @Test
    fun `the updates feed withholds fresh events, then pages through all of them in ticketId order`() {
        val started = System.nanoTime()
        val created = create("LC-FEED-$tag")
        val ticketId = created.ticketId!!
        call(commentTool, ownerCtx(), mapOf("id" to ticketId, "comment" to "one"))
        call(commentTool, ownerCtx(), mapOf("id" to ticketId, "comment" to "two"))
        val ownEvents = detail(ticketId).events.map { it.id }
        val start = ownEvents.first() - 1
        // Pages through the whole feed from just before this ticket's first event, keeping this ticket's event ids.
        fun feed(): List<Long> {
            val seen = mutableListOf<Long>()
            var cursor = start
            do {
                val page: CyberdefUpdatesDto = call(updatesTool, defence(), mapOf("sinceEventId" to cursor, "limit" to 2)).value()
                seen += page.events.filter { it.ticketId == ticketId }.map { it.id }
                assertThat(page.nextCursor).isGreaterThanOrEqualTo(cursor)
                cursor = page.nextCursor
            } while (page.hasMore)
            return seen
        }
        val freshSeen = feed()
        // The feed holds events back for 5 s (docs/CYBERDEF_TICKETS.md); only assert it while they are really fresh.
        if (System.nanoTime() - started < 4_000_000_000L) {
            assertThat(freshSeen).describedAs("events younger than the settle window").isEmpty()
        }
        Thread.sleep(5_500)
        val settled = feed()
        assertThat(settled).isSorted()
        assertThat(settled).containsExactlyElementsOf(ownEvents)
    }
}
