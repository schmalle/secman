package com.secman.service.cyberdef

import com.secman.domain.CyberdefActorKind
import com.secman.domain.CyberdefSeverity
import com.secman.domain.CyberdefTicket
import com.secman.domain.CyberdefTicketEvent
import com.secman.domain.CyberdefTicketEventType
import com.secman.domain.CyberdefTicketStatus
import com.secman.service.EmailTemplateRenderer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** Unit tests for the mail wording and escaping, against the real templates and renderer. */
class CyberdefTicketMailRendererTest {
    private val templates = EmailTemplateRenderer()
    private val created = Instant.parse("2026-03-01T10:00:00Z")

    private fun renderer(includeSummary: Boolean = false) = CyberdefTicketMailRenderer(templates, testSettings(includeSummary = includeSummary))

    private fun ticket(
        id: Long = 10, title: String = "Open bucket", severity: CyberdefSeverity = CyberdefSeverity.HIGH,
        account: String = "123456789012", dueAt: Instant? = null, description: String = "SECRET-DETAIL"
    ) = CyberdefTicket(id = id, awsAccountId = account, awsAccountName = "prod", title = title, description = description,
        severity = severity, dueAt = dueAt, createdByUserId = 1, createdByUsername = "soc", createdAt = created)

    private fun statusEvent(to: CyberdefTicketStatus, actor: String = "owner", comment: String? = null) =
        CyberdefTicketEvent(id = 5, ticketId = 10, actorUsername = actor, actorKind = CyberdefActorKind.OWNER,
            eventType = CyberdefTicketEventType.STATUS_CHANGED, fromStatus = CyberdefTicketStatus.OPEN, toStatus = to, comment = comment)

    @Test
    fun `an update mail names the new status, the actor and the ticket in subject and both bodies`() {
        val mail = renderer().single(CyberdefTicketWriter.KIND_DEFENDER_UPDATE, ticket(), statusEvent(CyberdefTicketStatus.CLOSED))

        assertThat(mail.subject).isEqualTo("Security ticket update CD-2026-000010 for AWS account 123456789012: Open bucket")
        assertThat(mail.text).contains("Security ticket CD-2026-000010 is now CLOSED", "owner moved security ticket CD-2026-000010", "prod (123456789012)")
        assertThat(mail.html).contains("is now CLOSED", "owner moved security ticket", "https://secman.example.test/security-tickets/10")
    }

    @Test
    fun `a reopen names OPEN`() {
        val mail = renderer().single(CyberdefTicketWriter.KIND_STATUS_CHANGED, ticket(), statusEvent(CyberdefTicketStatus.OPEN, actor = "soc"))

        assertThat(mail.text).contains("is now OPEN", "soc moved")
    }

    @Test
    fun `the comment appears only when the operator includes summaries`() {
        val event = statusEvent(CyberdefTicketStatus.CLOSED, comment = "Public access removed")

        val hidden = renderer(includeSummary = false).single(CyberdefTicketWriter.KIND_STATUS_CHANGED, ticket(), event)
        val shown = renderer(includeSummary = true).single(CyberdefTicketWriter.KIND_STATUS_CHANGED, ticket(), event)

        assertThat(hidden.text + hidden.html).doesNotContain("Public access removed", "Comment:")
        assertThat(shown.text).contains("Comment:", "Public access removed")
        assertThat(shown.html).contains("Public access removed")
    }

    @Test
    fun `the HTML part escapes title, actor and comment while the text part stays literal`() {
        val event = statusEvent(CyberdefTicketStatus.CLOSED, actor = "<i>eve</i>", comment = "<script>alert(1)</script> & \"q\"")

        val mail = renderer(includeSummary = true).single(CyberdefTicketWriter.KIND_STATUS_CHANGED,
            ticket(title = "<img src=x onerror=alert(1)>"), event)

        assertThat(mail.html).contains("&lt;img src=x onerror=alert(1)&gt;", "&lt;i&gt;eve&lt;/i&gt;",
            "&lt;script&gt;alert(1)&lt;/script&gt; &amp; &quot;q&quot;")
        assertThat(mail.html).doesNotContain("<img src=x", "<script>alert", "<i>eve")
        assertThat(mail.text).contains("<img src=x onerror=alert(1)>", "<script>alert(1)</script> & \"q\"")
    }

    @Test
    fun `newlines and control characters in a title cannot split the subject`() {
        val mail = renderer().single(CyberdefTicketWriter.KIND_CREATED,
            ticket(title = "Line1\r\nBcc: evil@example.test\u0000\tTail"), null)

        assertThat(mail.subject).doesNotContain("\r", "\n", "\u0000", "\t")
        assertThat(mail.subject).startsWith("[HIGH] New security ticket CD-2026-000010 for AWS account 123456789012: Line1")
    }

    @Test
    fun `a long title is cut to 120 characters in the subject only`() {
        val mail = renderer().single(CyberdefTicketWriter.KIND_CREATED, ticket(title = "x".repeat(200)), null)

        assertThat(mail.subject).endsWith(": " + "x".repeat(120))
        assertThat(mail.text).contains("x".repeat(200))
    }

    @Test
    fun `a due date is shown in UTC and omitted when there is none`() {
        val due = renderer().single(CyberdefTicketWriter.KIND_CREATED, ticket(dueAt = Instant.parse("2026-03-05T12:30:00Z")), null)
        val none = renderer().single(CyberdefTicketWriter.KIND_CREATED, ticket(dueAt = null), null)

        assertThat(due.text).contains("2026-03-05 12:30 UTC")
        assertThat(none.text).doesNotContain("Due:").doesNotContain("UTC")
        assertThat(none.text + none.html).doesNotContain("{ifDue}", "{/ifDue}")
    }

    @Test
    fun `placeholders inside a title stay literal in a single mail`() {
        val title = "{ticketKey} {ticketUrl} {comment} {summary} {actor} {ticketList}"

        val mail = renderer(includeSummary = true).single(CyberdefTicketWriter.KIND_STATUS_CHANGED,
            ticket(title = title), statusEvent(CyberdefTicketStatus.CLOSED, comment = "fixed"))

        assertThat(mail.text).contains("Title:     $title")
        assertThat(mail.subject).endsWith(": $title")
    }

    @Test
    fun `a digest lists the most severe first and ties by id`() {
        val mail = renderer().digest(listOf(
            ticket(12, "Low one", CyberdefSeverity.LOW), ticket(11, "Critical b", CyberdefSeverity.CRITICAL),
            ticket(10, "Critical a", CyberdefSeverity.CRITICAL), ticket(13, "Medium", CyberdefSeverity.MEDIUM)
        ))

        val order = listOf("Critical a", "Critical b", "Medium", "Low one").map { mail.text.indexOf(it) }
        assertThat(order).isSorted().doesNotContain(-1)
        assertThat(mail.subject).startsWith("[CRITICAL] 4 new security tickets")
        assertThat(mail.text).contains("https://secman.example.test/security-tickets/10", "https://secman.example.test/security-tickets")
    }

    @Test
    fun `a digest names its single account or counts several`() {
        val one = renderer().digest(listOf(ticket(10), ticket(11)))
        val several = renderer().digest(listOf(ticket(10), ticket(11, account = "210987654321"), ticket(12, account = "210987654321")))

        assertThat(one.subject).isEqualTo("[HIGH] 2 new security tickets for AWS account 123456789012")
        assertThat(several.subject).isEqualTo("[HIGH] 3 new security tickets for 2 of your AWS accounts")
        assertThat(several.text).contains("3 new security tickets", "2 AWS account(s)")
    }

    @Test
    fun `placeholders inside a digest title are not expanded and the list is inserted once`() {
        val mail = renderer().digest(listOf(ticket(10, "{ticketList}"), ticket(11, "{ticketsUrl} {count}")))

        assertThat(mail.text).contains("{ticketsUrl} {count}")
        assertThat(mail.html).contains("{ticketsUrl} {count}")
        assertThat(Regex.escape("{ticketList}").toRegex().findAll(mail.text).count()).isEqualTo(1)
        assertThat(Regex.escape("{ticketList}").toRegex().findAll(mail.html).count()).isEqualTo(1)
        assertThat(mail.text.indexOf("{ticketList}")).isGreaterThan(mail.text.indexOf("CD-2026-000010"))
    }

    @Test
    fun `the digest html escapes titles and the link target`() {
        val mail = renderer().digest(listOf(ticket(10, "<b onmouseover=x>t</b>"), ticket(11, "ok")))

        assertThat(mail.html).contains("&lt;b onmouseover=x&gt;t&lt;/b&gt;").doesNotContain("<b onmouseover")
        assertThat(mail.html).contains("href=\"https://secman.example.test/security-tickets/10\"")
    }
}
