package com.secman.service.cyberdef

import com.secman.domain.CyberdefActorKind
import com.secman.domain.CyberdefSeverity
import com.secman.domain.CyberdefTicket
import com.secman.domain.CyberdefTicketStatus
import com.secman.dto.CyberdefTicketDetailDto
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** Unit tests for status changes, comments and resends; no database, collaborators are mocked. */
class CyberdefTicketServiceTest {
    private val writer = mockk<CyberdefTicketWriter>()
    private val mailer = mockk<CyberdefTicketMailer>(relaxed = true)
    private val access = mockk<CyberdefTicketAccess>()
    private val queries = mockk<CyberdefTicketQueryService>()
    private val service = CyberdefTicketService(writer, mailer, access, queries)

    private fun stored(status: CyberdefTicketStatus = CyberdefTicketStatus.OPEN) = CyberdefTicket(
        id = 10, awsAccountId = "123456789012", title = "t", description = "d", severity = CyberdefSeverity.HIGH,
        status = status, createdByUserId = defender.userId, createdByUsername = "soc", recipientCount = 1
    )

    private fun visible(actor: CyberdefTicketActor, ticket: CyberdefTicket, vararg kinds: CyberdefActorKind) {
        every { access.loadVisible(actor, 10) } returns ticket
        every { access.kinds(actor, ticket) } returns kinds.toSet()
    }

    @Test
    fun `a ticket outside the caller's accounts is not found, not forbidden`() {
        every { access.loadVisible(owner, 10) } returns null
        assertThat(service.transition(owner, 10, "CLOSED", "fixed", 0)).isEqualTo(CyberdefTicketResult.notFound)
        verify(exactly = 0) { writer.transition(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `the owner tool cannot act for the defender side even for an admin`() {
        val admin = CyberdefTicketActor(9, "admin", "admin@example.test", setOf("ADMIN"))
        val ticket = stored()
        visible(admin, ticket, CyberdefActorKind.OWNER, CyberdefActorKind.DEFENDER)
        every { writer.transition(admin, 10, setOf(CyberdefActorKind.OWNER), CyberdefTicketStatus.CLOSED, null, 3) } returns
            CyberdefTicketWriter.TransitionOutcome.Denied(CyberdefTicketWorkflow.COMMENT_REQUIRED, "no")
        val result = service.transition(admin, 10, "CLOSED", null, 3, onlyAs = CyberdefActorKind.OWNER)
        assertThat((result as CyberdefTicketResult.Failed).code).isEqualTo(CyberdefTicketWorkflow.COMMENT_REQUIRED)
    }

    @Test
    fun `a successful transition dispatches its mail and returns the new detail`() {
        val ticket = stored()
        val detail = mockk<CyberdefTicketDetailDto>()
        visible(owner, ticket, CyberdefActorKind.OWNER)
        every { writer.transition(owner, 10, setOf(CyberdefActorKind.OWNER), CyberdefTicketStatus.CLOSED, "patched", 4) } returns
            CyberdefTicketWriter.TransitionOutcome.Done(CyberdefTicketWriter.Written(ticket, listOf(77L)))
        every { queries.detailOf(owner, ticket) } returns detail
        assertThat((service.transition(owner, 10, "closed", " patched ", 4) as CyberdefTicketResult.Ok).value).isSameAs(detail)
        verify { mailer.dispatchLater(listOf(77L)) }
    }

    @Test
    fun `a stale version is a conflict`() {
        visible(owner, stored(), CyberdefActorKind.OWNER)
        every { writer.transition(any(), any(), any(), any(), any(), any()) } returns
            CyberdefTicketWriter.TransitionOutcome.Conflict(5, CyberdefTicketStatus.CLOSED)
        val result = service.transition(owner, 10, "CLOSED", "fixed", 4)
        assertThat((result as CyberdefTicketResult.Failed).code).isEqualTo(CyberdefTicketResult.VERSION_CONFLICT)
    }

    @Test
    fun `closed tickets still accept comments but empty comments are invalid`() {
        val closed = stored(CyberdefTicketStatus.CLOSED)
        visible(owner, closed, CyberdefActorKind.OWNER)
        every { writer.comment(owner, 10, CyberdefActorKind.OWNER, "late note") } returns closed
        every { queries.detailOf(owner, closed) } returns mockk()
        assertThat(service.comment(owner, 10, "late note")).isInstanceOf(CyberdefTicketResult.Ok::class.java)
        assertThat((service.comment(owner, 10, "  ") as CyberdefTicketResult.Failed).code).isEqualTo(CyberdefTicketResult.VALIDATION_ERROR)
    }

    @Test
    fun `a status dry run checks the move and names who would be mailed without writing`() {
        val ticket = stored()
        visible(defender, ticket, CyberdefActorKind.DEFENDER)
        every { writer.notifyTargets(ticket, CyberdefActorKind.DEFENDER) } returns listOf("owner@example.test")

        val preview = (service.previewTransition(defender, 10, "CLOSED", null, ticket.version) as CyberdefTicketResult.Ok).value
        assertThat(preview.actingAs).isEqualTo("DEFENDER")
        assertThat(preview.wouldNotify).containsExactly("owner@example.test")
        verify(exactly = 0) { writer.transition(any(), any(), any(), any(), any(), any()) }

        val stale = service.previewTransition(defender, 10, "CLOSED", null, ticket.version + 1)
        assertThat((stale as CyberdefTicketResult.Failed).code).isEqualTo(CyberdefTicketResult.VERSION_CONFLICT)
        val sameStatus = service.previewTransition(defender, 10, "OPEN", "x", null)
        assertThat((sameStatus as CyberdefTicketResult.Failed).code).isEqualTo(CyberdefTicketWorkflow.INVALID_TRANSITION)
    }

    @Test
    fun `only defenders may resend mail`() {
        assertThat(service.resendFailed(champion, 10)).isEqualTo(CyberdefTicketResult.defendersOnly)
    }

    private fun admin() = CyberdefTicketActor(9, "admin", "admin@example.test", setOf("ADMIN"))

    private fun failed(result: CyberdefTicketResult<*>) = result as CyberdefTicketResult.Failed

    @Test
    fun `an unknown, blank or missing target status is a validation error and nothing is loaded`() {
        listOf("REOPENED", "", "  ", null, "OPEN CLOSED").forEach { status ->
            val result = failed(service.transition(owner, 10, status, "x", null))
            assertThat(result.code).describedAs("status=%s", status).isEqualTo(CyberdefTicketResult.VALIDATION_ERROR)
            assertThat(result.message).contains("OPEN", "CLOSED")
            assertThat(failed(service.previewTransition(owner, 10, status, "x", null)).code).isEqualTo(CyberdefTicketResult.VALIDATION_ERROR)
        }
        verify(exactly = 0) { access.loadVisible(any(), any()) }
        verify(exactly = 0) { writer.transition(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a comment over 4000 characters is refused by transition, preview and comment alike`() {
        val tooLong = "x".repeat(CyberdefTicketInput.COMMENT_MAX + 1)

        assertThat(failed(service.transition(owner, 10, "CLOSED", tooLong, null)).code).isEqualTo(CyberdefTicketResult.VALIDATION_ERROR)
        assertThat(failed(service.previewTransition(owner, 10, "CLOSED", tooLong, null)).code).isEqualTo(CyberdefTicketResult.VALIDATION_ERROR)
        assertThat(failed(service.comment(owner, 10, tooLong)).message).contains("4000")
        verify(exactly = 0) { writer.comment(any(), any(), any(), any()) }
        verify(exactly = 0) { writer.transition(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a comment of exactly 4000 characters is accepted`() {
        val ticket = stored()
        val limit = "x".repeat(CyberdefTicketInput.COMMENT_MAX)
        visible(owner, ticket, CyberdefActorKind.OWNER)
        every { writer.comment(owner, 10, CyberdefActorKind.OWNER, limit) } returns ticket
        every { queries.detailOf(owner, ticket) } returns mockk()

        assertThat(service.comment(owner, 10, limit)).isInstanceOf(CyberdefTicketResult.Ok::class.java)
    }

    @Test
    fun `an optimistic lock failure wrapped in a runtime exception becomes a version conflict`() {
        visible(owner, stored(), CyberdefActorKind.OWNER)
        every { writer.transition(any(), any(), any(), any(), any(), any()) } throws
            RuntimeException("commit failed", jakarta.persistence.OptimisticLockException("row changed"))
        assertThat(failed(service.transition(owner, 10, "CLOSED", "fixed", null)).code).isEqualTo(CyberdefTicketResult.VERSION_CONFLICT)

        every { writer.transition(any(), any(), any(), any(), any(), any()) } throws
            RuntimeException("outer", IllegalStateException("middle", org.hibernate.StaleObjectStateException("CyberdefTicket", 10L)))
        assertThat(failed(service.transition(owner, 10, "CLOSED", "fixed", null)).code).isEqualTo(CyberdefTicketResult.VERSION_CONFLICT)
        verify(exactly = 0) { mailer.dispatchLater(any()) }
    }

    @Test
    fun `an unrelated runtime exception propagates instead of being reported as a conflict`() {
        visible(owner, stored(), CyberdefActorKind.OWNER)
        every { writer.transition(any(), any(), any(), any(), any(), any()) } throws
            IllegalStateException("database down", java.sql.SQLException("connection refused"))

        assertThatThrownBy { service.transition(owner, 10, "CLOSED", "fixed", null) }
            .isInstanceOf(IllegalStateException::class.java).hasMessage("database down")
        verify(exactly = 0) { mailer.dispatchLater(any()) }
    }

    @Test
    fun `a ticket deleted between the check and the write is not found`() {
        visible(owner, stored(), CyberdefActorKind.OWNER)
        every { writer.transition(any(), any(), any(), any(), any(), any()) } returns CyberdefTicketWriter.TransitionOutcome.Missing

        assertThat(service.transition(owner, 10, "CLOSED", "fixed", null)).isEqualTo(CyberdefTicketResult.notFound)
        verify(exactly = 0) { mailer.dispatchLater(any()) }
    }

    @Test
    fun `a refused or conflicting transition sends no mail`() {
        visible(owner, stored(), CyberdefActorKind.OWNER)
        every { writer.transition(any(), any(), any(), any(), any(), any()) } returnsMany listOf(
            CyberdefTicketWriter.TransitionOutcome.Denied(CyberdefTicketWorkflow.COMMENT_REQUIRED, "comment"),
            CyberdefTicketWriter.TransitionOutcome.Conflict(9, CyberdefTicketStatus.CLOSED)
        )

        assertThat(failed(service.transition(owner, 10, "CLOSED", null, null)).code).isEqualTo(CyberdefTicketWorkflow.COMMENT_REQUIRED)
        val conflict = failed(service.transition(owner, 10, "CLOSED", "x", 1))
        assertThat(conflict.code).isEqualTo(CyberdefTicketResult.VERSION_CONFLICT)
        assertThat(conflict.message).contains("CLOSED", "version 9")
        verify(exactly = 0) { mailer.dispatchLater(any()) }
    }

    @Test
    fun `a caller who holds no side of the ticket gets not found for moves and comments`() {
        visible(champion, stored())

        assertThat(service.transition(champion, 10, "CLOSED", "x", null)).isEqualTo(CyberdefTicketResult.notFound)
        assertThat(service.previewTransition(champion, 10, "CLOSED", "x", null)).isEqualTo(CyberdefTicketResult.notFound)
        assertThat(service.comment(champion, 10, "x")).isEqualTo(CyberdefTicketResult.notFound)
        verify(exactly = 0) { writer.comment(any(), any(), any(), any()) }
    }

    @Test
    fun `the defender tool keeps only the defender side for a caller holding both`() {
        val admin = admin()
        visible(admin, stored(), CyberdefActorKind.OWNER, CyberdefActorKind.DEFENDER)
        every { writer.transition(admin, 10, setOf(CyberdefActorKind.DEFENDER), CyberdefTicketStatus.CLOSED, null, null) } returns
            CyberdefTicketWriter.TransitionOutcome.Done(CyberdefTicketWriter.Written(stored(), emptyList()))
        every { queries.detailOf(admin, any()) } returns mockk()

        assertThat(service.transition(admin, 10, "closed", null, null, onlyAs = CyberdefActorKind.DEFENDER))
            .isInstanceOf(CyberdefTicketResult.Ok::class.java)
    }

    @Test
    fun `an admin's comment is recorded as the defender and an owner's as the owner`() {
        val ticket = stored()
        val admin = admin()
        visible(admin, ticket, CyberdefActorKind.OWNER, CyberdefActorKind.DEFENDER)
        every { writer.comment(admin, 10, CyberdefActorKind.DEFENDER, "note") } returns ticket
        every { queries.detailOf(any(), ticket) } returns mockk()

        assertThat(service.comment(admin, 10, " note ")).isInstanceOf(CyberdefTicketResult.Ok::class.java)
        verify { writer.comment(admin, 10, CyberdefActorKind.DEFENDER, "note") }
        verify(exactly = 0) { writer.comment(any(), any(), CyberdefActorKind.OWNER, any()) }
    }

    @Test
    fun `a comment on a ticket the writer no longer finds is not found`() {
        visible(owner, stored(), CyberdefActorKind.OWNER)
        every { writer.comment(owner, 10, CyberdefActorKind.OWNER, "note") } returns null

        assertThat(service.comment(owner, 10, "note")).isEqualTo(CyberdefTicketResult.notFound)
    }

    @Test
    fun `a comment on an invisible ticket is not found and writes nothing`() {
        every { access.loadVisible(owner, 10) } returns null

        assertThat(service.comment(owner, 10, "note")).isEqualTo(CyberdefTicketResult.notFound)
        verify(exactly = 0) { writer.comment(any(), any(), any(), any()) }
    }

    @Test
    fun `a resend returns the mailer's tally`() {
        every { access.loadVisible(defender, 10) } returns stored()
        every { mailer.resendFailed(10) } returns CyberdefTicketMailer.Tally(attempted = 3, sent = 2, failed = 1)

        val result = (service.resendFailed(defender, 10) as CyberdefTicketResult.Ok).value

        assertThat(result).isEqualTo(com.secman.dto.CyberdefResendResultDto(3, 2, 1))
    }

    @Test
    fun `a resend for an invisible ticket is not found and retries nothing`() {
        every { access.loadVisible(defender, 10) } returns null

        assertThat(service.resendFailed(defender, 10)).isEqualTo(CyberdefTicketResult.notFound)
        verify(exactly = 0) { mailer.resendFailed(any()) }
    }
}
