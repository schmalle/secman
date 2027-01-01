package com.secman.service

import com.secman.dto.IntegrationPrivacyNotificationRequest
import com.secman.dto.PrivacyInventorySummary
import com.secman.dto.PrivacyTraceLocation
import com.secman.repository.AssetRepository
import com.secman.testutil.TestDataFactory
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.Optional

/** Synthetic addresses on reserved domains only. */
class IntegrationPrivacyNotificationServiceTest {
    private val writer = mockk<IntegrationRunWriter>()
    private val assets = mockk<AssetRepository>()
    private val sender = mockk<EmailSender>()
    private val limiter = AccountOnboardingRateLimiter()
    private val service = IntegrationPrivacyNotificationService(
        writer, assets, sender, EmailTemplateRenderer(), limiter, "example.com, Privacy.Example.org, not a domain")
    private val auth = Authentication.build("scanner-bot", listOf("USER"))
    private val asset = TestDataFactory.createAsset().also { it.id = 3; it.name = "org/payments" }

    private fun request(recipients: List<String> = listOf("dpo@example.com"),
                        locations: List<PrivacyTraceLocation> = listOf(
                            PrivacyTraceLocation("app/models.py", 6, "PDP-SINK", "special-category", "medium")),
                        tables: List<String> = listOf("patients", "billing.customers")) =
        IntegrationPrivacyNotificationRequest(
            scannerId = 1, subjectId = 2, recipients = recipients, revision = "a".repeat(40), scanStatus = "COMPLETE",
            inventory = PrivacyInventorySummary(3, mapOf("special-category" to 1, "contact" to 2), specialCategories = true),
            locations = locations, tables = tables)

    @BeforeEach
    fun setUp() {
        limiter.reset()
        every { writer.authorizePrivacy(1, 2, auth) } returns false
        every { writer.subjectAssetId(2) } returns 3
        every { assets.findById(3) } returns Optional.of(asset)
        every { sender.sendEmail(any()) } returns EmailSender.SendResult(true, attemptCount = 1)
    }

    @Test
    fun `mails the inventory to the named privacy contact through the shared email sender`() {
        val mail = slot<EmailSender.EmailMessage>()
        every { sender.sendEmail(capture(mail)) } returns EmailSender.SendResult(true, attemptCount = 1)

        val ack = service.send(request(), auth)

        assertThat(ack.delivered).isEqualTo(1)
        assertThat(ack.failed).isZero()
        assertThat(mail.captured.to).isEqualTo("dpo@example.com")
        assertThat(mail.captured.subject).isEqualTo("SecMan personal-data inventory: org/payments")
        assertThat(mail.captured.plainTextBody).contains("- [medium] PDP-SINK special-category app/models.py:6")
            .contains("Special categories (GDPR Art. 9/10): yes").contains("- contact: 2 file(s)")
            .contains("potentially processes personal data").contains("- billing.customers\n- patients")
        assertThat(mail.captured.htmlBody).contains("PDP-SINK")
    }

    @Test
    fun `authorization runs before anything else`() {
        every { writer.authorizePrivacy(1, 2, auth) } throws HttpStatusException(HttpStatus.FORBIDDEN, "Scanner submission is not permitted")
        assertThatThrownBy { service.send(request(), auth) }.isInstanceOf(HttpStatusException::class.java)
        verify(exactly = 0) { sender.sendEmail(any()) }
    }

    @Test
    fun `recipients must be on an allowed domain and need no SecMan account`() {
        assertThat(service.send(request(listOf("DPO@Privacy.Example.ORG")), auth).delivered).isEqualTo(1)
        verify { sender.sendEmail(match { it.to == "dpo@privacy.example.org" }) }
        for (address in listOf("dpo@example.net", "dpo@sub.example.com", "dpo@example.com.attacker.test")) {
            assertThatThrownBy { service.send(request(listOf(address)), auth) }
                .isInstanceOfSatisfying(HttpStatusException::class.java) {
                    assertThat(it.status).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY)
                }
        }
        verify(exactly = 1) { sender.sendEmail(any()) }
    }

    @Test
    fun `endpoint is off without an allowlist`() {
        val off = IntegrationPrivacyNotificationService(writer, assets, sender, EmailTemplateRenderer(), limiter, "")
        assertThatThrownBy { off.send(request(), auth) }
            .isInstanceOfSatisfying(HttpStatusException::class.java) { assertThat(it.status).isEqualTo(HttpStatus.FORBIDDEN) }
        verify(exactly = 0) { sender.sendEmail(any()) }
        assertThat(IntegrationPrivacyNotificationService.parseDomains(" a.example , *.b.example, c.example\r\n"))
            .containsExactlyInAnyOrder("a.example", "c.example")
    }

    @Test
    fun `rejects header injection, oversized lists and free text in locations`() {
        val bad = listOf(
            request(listOf("dpo@example.com\r\nBcc: x@example.com")),
            request(List(6) { "dpo$it@example.com" }),
            request(locations = List(501) { PrivacyTraceLocation("a.py", 1, "PDP-IDENT", "contact", "info") }),
            request(locations = listOf(PrivacyTraceLocation("a.py", 1, "alice@example.com", "contact", "info"))),
            request(locations = listOf(PrivacyTraceLocation("a.py", 1, "PDP-IDENT", "Contact <b>", "info"))),
            request(locations = listOf(PrivacyTraceLocation("a.py", 1, "PDP-IDENT", "contact", "critical"))),
            request(locations = listOf(PrivacyTraceLocation("a.py", 0, "PDP-IDENT", "contact", "info"))),
            request(tables = listOf("users; DROP TABLE x")),
            request(tables = List(101) { "t$it" })
        )
        bad.forEach { assertThatThrownBy { service.send(it, auth) }.isInstanceOf(HttpStatusException::class.java) }
        verify(exactly = 0) { sender.sendEmail(any()) }
    }

    @Test
    fun `html part escapes file paths`() {
        val message = service.render(request(locations = listOf(
            PrivacyTraceLocation("<script>x</script>.py", 2, "PDP-IDENT", "contact", "info"))), "org/payments")
        assertThat(message.htmlBody).doesNotContain("<script>").contains("&lt;script&gt;")
    }

    @Test
    fun `reports failed deliveries and enforces the per-scanner limit`() {
        every { sender.sendEmail(any()) } returns EmailSender.SendResult(false, "smtp down", 3)
        assertThat(service.send(request(), auth).failed).isEqualTo(1)
        repeat(AccountOnboardingRateLimiter.PRIVACY_NOTIFICATION_LIMIT - 1) { service.send(request(), auth) }
        assertThatThrownBy { service.send(request(), auth) }
            .isInstanceOfSatisfying(HttpStatusException::class.java) { assertThat(it.status).isEqualTo(HttpStatus.TOO_MANY_REQUESTS) }
    }
}
