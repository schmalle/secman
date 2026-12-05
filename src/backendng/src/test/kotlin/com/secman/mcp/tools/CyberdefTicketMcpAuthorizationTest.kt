package com.secman.mcp.tools

import com.secman.domain.McpPermission
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Who may call which ticket tool, and the stable error codes clients match on. */
@MicronautTest(environments = ["test"], transactional = false, startApplication = false)
class CyberdefTicketMcpAuthorizationTest : CyberdefMcpTestBase() {

    private fun defenderTools(ticketId: Long) = listOf(
        createTool to mapOf<String, Any>("ticket" to ticketMap("AZ-X-$tag")),
        createManyTool to mapOf("tickets" to listOf(ticketMap("AZ-Y-$tag"))),
        listTool to emptyMap(),
        getTool to mapOf("id" to ticketId),
        updatesTool to mapOf("sinceEventId" to 0),
        setStatusTool to mapOf("id" to ticketId, "toStatus" to "CLOSED"),
    )

    @Test
    fun `every defender tool rejects a call without delegation`() {
        val ticketId = create("AZ-NODELEG-$tag").ticketId!!
        val all = defenderTools(ticketId) + (commentTool to mapOf<String, Any>("id" to ticketId, "comment" to "x")) +
            (getMyTool to mapOf<String, Any>("id" to ticketId))
        for ((tool, args) in all) {
            val result = call(tool, withoutDelegation(), args)
            assertThat((result as McpToolResult.Error).code).describedAs(tool.name).isEqualTo("DELEGATION_REQUIRED")
        }
    }

    @Test
    fun `every defender tool is FORBIDDEN for a delegated USER even when the key holds TICKETS_SUBMIT`() {
        val ticketId = create("AZ-USER-$tag").ticketId!!
        val userWithSubmitKey = ctx(outsider, McpPermission.TICKETS_SUBMIT, McpPermission.TICKETS_RESPOND)
        val before = tickets.count()
        for ((tool, args) in defenderTools(ticketId)) {
            assertThat(call(tool, userWithSubmitKey, args).error()).describedAs(tool.name).startsWith("FORBIDDEN")
        }
        assertThat(tickets.count()).describedAs("nothing was stored").isEqualTo(before)
        assertThat(detail(ticketId).ticket.status).isEqualTo("OPEN")
    }

    @Test
    fun `an outsider cannot read a real ticket by ticketId or key and the error does not leak it`() {
        val created = create("AZ-HIDDEN-$tag")
        for (args in listOf(mapOf<String, Any>("id" to created.ticketId!!), mapOf("ticketKey" to created.ticketKey!!))) {
            val message = call(getMyTool, ownerCtx(outsider), args).error()
            assertThat(message).startsWith("NOT_FOUND")
            assertThat(message).doesNotContain("AZ-HIDDEN-$tag").doesNotContain("Finding")
        }
        assertThat(call(getMyTool, ownerCtx(outsider), mapOf("id" to 999_999_999L)).error())
            .describedAs("a missing ticketId answers the same way as a foreign one").startsWith("NOT_FOUND")
    }

    @Test
    fun `a stale expectedVersion is a VERSION_CONFLICT and changes nothing`() {
        val ticketId = create("AZ-STALE-$tag").ticketId!!
        val before = detail(ticketId).ticket
        val message = call(setStatusTool, defence(),
            mapOf("id" to ticketId, "toStatus" to "CLOSED", "expectedVersion" to before.version + 5)).error()
        assertThat(message).startsWith("VERSION_CONFLICT")
        val after = detail(ticketId).ticket
        assertThat(after.status).isEqualTo("OPEN")
        assertThat(after.version).isEqualTo(before.version)
    }

    @Test
    fun `closing a closed ticket is an INVALID_TRANSITION`() {
        val ticketId = create("AZ-TWICE-$tag").ticketId!!
        call(setStatusTool, defence(), mapOf("id" to ticketId, "toStatus" to "CLOSED"))
        assertThat(call(setStatusTool, defence(), mapOf("id" to ticketId, "toStatus" to "CLOSED")).error()).startsWith("INVALID_TRANSITION")
    }

    @Test
    fun `the owner must explain a close while defence need not`() {
        val ownerTicket = create("AZ-OWN-$tag").ticketId!!
        assertThat(call(updateMyTool, ownerCtx(), mapOf("id" to ownerTicket, "toStatus" to "CLOSED")).error()).startsWith("COMMENT_REQUIRED")
        val defenceTicket = create("AZ-DEF-$tag").ticketId!!
        assertThat(call(setStatusTool, defence(), mapOf("id" to defenceTicket, "toStatus" to "CLOSED")).isError).isFalse()
    }

    @Test
    fun `a dry run reports who would be mailed and changes nothing`() {
        val ticketId = create("AZ-PREVIEW-$tag").ticketId!!
        call(setStatusTool, defence(), mapOf("id" to ticketId, "toStatus" to "CLOSED"))
        val before = detail(ticketId).ticket.version
        val preview: com.secman.dto.CyberdefTransitionPreviewDto = call(setStatusTool, defence(),
            mapOf("id" to ticketId, "toStatus" to "OPEN", "comment" to "again", "dryRun" to true)).value()
        assertThat(preview.dryRun).isTrue()
        assertThat(preview.wouldNotify).containsExactly(owner.email)
        assertThat(detail(ticketId).ticket.status).isEqualTo("CLOSED")
        assertThat(detail(ticketId).ticket.version).isEqualTo(before)
    }

    @Test
    fun `invalid arguments are VALIDATION_ERROR with field and problem`() {
        assertThat(call(createTool, defence(), emptyMap()).error()).startsWith("VALIDATION_ERROR").contains("ticket")
        val tooMany = (1..101).map { ticketMap("AZ-MANY-$it-$tag") }
        assertThat(call(createManyTool, defence(), mapOf("tickets" to tooMany)).error()).startsWith("VALIDATION_ERROR")
        assertThat(call(getTool, defence(), mapOf("id" to "not-a-number")).isError)
            .describedAs("an unusable identifier never yields a ticket").isTrue()
        assertThat(call(listTool, defence(), mapOf("status" to listOf("ARCHIVED"))).error()).startsWith("VALIDATION_ERROR")
        assertThat(call(createTool, defence(), mapOf("ticket" to ticketMap("AZ-BADKEY-$tag") + ("bogus" to 1))).error())
            .startsWith("VALIDATION_ERROR").contains("bogus")
    }

    @Test
    fun `a recipient override to an unknown address on a non-allowlisted domain is RECIPIENT_NOT_ALLOWED`() {
        val before = tickets.count()
        val result = create("AZ-OVERRIDE-$tag", delivery = mapOf("recipients" to listOf("stranger$tag@not-allowed.invalid")))
        assertThat(result.outcome).isEqualTo("REJECTED")
        assertThat(result.errorCode).isEqualTo("RECIPIENT_NOT_ALLOWED")
        assertThat(tickets.count()).isEqualTo(before)
    }
}
