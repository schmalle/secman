package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.GithubAppConfig
import com.secman.domain.GithubWebhookDelivery
import com.secman.domain.GithubWebhookRouting
import com.secman.domain.GithubWebhookStatus
import com.secman.repository.GithubAppConfigRepository
import com.secman.repository.GithubWebhookDeliveryRepository
import io.micronaut.data.exceptions.DataAccessException
import io.micronaut.data.model.Pageable
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.Optional

/** Order of the checks of a webhook receipt, what is stored and what is not. */
class GithubWebhookServiceTest {

    private lateinit var configs: GithubAppConfigRepository
    private lateinit var deliveries: GithubWebhookDeliveryRepository
    private lateinit var connections: GithubConnectionService
    private val secret = "fake-${java.util.UUID.randomUUID()}"
    private val delivery = "11111111-2222-3333-4444-555555555555"
    private val body = """{"action":"created","repository":{"id":7},"installation":{"id":9}}""".toByteArray()

    private fun settings(enabled: Boolean = true, max: Int = 1024 * 1024, queued: Int = 1000) =
        GithubWebhookSettings(enabled, max, queued, 50, 7)

    private fun service(settings: GithubWebhookSettings = settings()) =
        GithubWebhookService(configs, deliveries, connections, settings, ObjectMapper())

    private fun sign(bytes: ByteArray = body, with: String = secret) = GithubWebhookSignature.headerFor(with, bytes)

    @BeforeEach
    fun setUp() {
        configs = mockk()
        deliveries = mockk()
        connections = mockk()
        every { configs.findById(1L) } returns Optional.of(GithubAppConfig(id = 1, appId = "1", privateKeyPem = "pem", webhookSecret = secret))
        every { deliveries.existsByDeliveryId(any()) } returns false
        every { deliveries.countByStatus(GithubWebhookStatus.QUEUED) } returns 0
        every { deliveries.save(any<GithubWebhookDelivery>()) } answers { firstArg<GithubWebhookDelivery>().copy(id = 55) }
    }

    @Test
    fun `a signed supported delivery is stored as QUEUED with only routing facts`() {
        val row = slot<GithubWebhookDelivery>()
        every { deliveries.save(capture(row)) } answers { row.captured.copy(id = 55) }

        val receipt = service().receive(1, sign(), delivery, "dependabot_alert", body)

        assertThat(receipt).isEqualTo(GithubWebhookReceipt.Queued(55))
        assertThat(row.captured.status).isEqualTo(GithubWebhookStatus.QUEUED)
        assertThat(row.captured.routing).isEqualTo(GithubWebhookRouting.REFRESH_REPO)
        assertThat(row.captured.repoGithubId).isEqualTo(7)
        assertThat(row.captured.installationId).isEqualTo(9)
        assertThat(row.captured.connectionId).isEqualTo(1)
        assertThat(row.captured.action).isEqualTo("created")
        assertThat(row.captured.toString()).doesNotContain(secret)
    }

    @Test
    fun `webhooks switched off answer Disabled before anything is read`() {
        assertThat(service(settings(enabled = false)).receive(1, sign(), delivery, "ping", body)).isEqualTo(GithubWebhookReceipt.Disabled)
        verify(exactly = 0) { configs.findById(any<Long>()) }
        verify(exactly = 0) { deliveries.save(any<GithubWebhookDelivery>()) }
    }

    @Test
    fun `a body over the limit is refused before the signature is checked`() {
        val big = ByteArray(2048) { 'a'.code.toByte() }
        assertThat(service(settings(max = 1024)).receive(1, sign(big), delivery, "dependabot_alert", big)).isEqualTo(GithubWebhookReceipt.TooLarge)
        verify(exactly = 0) { configs.findById(any<Long>()) }
        verify(exactly = 0) { deliveries.save(any<GithubWebhookDelivery>()) }
    }

    @Test
    fun `a body exactly at the limit is accepted`() {
        val exact = ByteArray(1024)
        val receipt = service(settings(max = 1024)).receive(1, sign(exact), delivery, "dependabot_alert", exact)
        assertThat(receipt).isEqualTo(GithubWebhookReceipt.Rejected("invalid payload"))
    }

    @Test
    fun `a wrong signature, a missing header and a malformed header are all Unauthorized and store nothing`() {
        listOf(sign(with = "other-secret"), null, "sha256=zz", sign(body + 1)).forEach {
            assertThat(service().receive(1, it, delivery, "dependabot_alert", body)).isEqualTo(GithubWebhookReceipt.Unauthorized)
        }
        verify(exactly = 0) { deliveries.save(any<GithubWebhookDelivery>()) }
        verify(exactly = 0) { deliveries.existsByDeliveryId(any()) }
    }

    @Test
    fun `an unknown connection is Unauthorized, the same answer as a wrong signature`() {
        every { configs.findById(99L) } returns Optional.empty()
        assertThat(service().receive(99, sign(), delivery, "dependabot_alert", body)).isEqualTo(GithubWebhookReceipt.Unauthorized)
        verify(exactly = 0) { deliveries.save(any<GithubWebhookDelivery>()) }
    }

    @Test
    fun `a disabled connection is Unauthorized`() {
        every { configs.findById(1L) } returns Optional.of(
            GithubAppConfig(id = 1, appId = "1", privateKeyPem = "pem", webhookSecret = secret, isActive = false)
        )
        assertThat(service().receive(1, sign(), delivery, "dependabot_alert", body)).isEqualTo(GithubWebhookReceipt.Unauthorized)
    }

    @Test
    fun `a connection without a webhook secret is Unauthorized even with a well-formed signature`() {
        every { configs.findById(2L) } returns Optional.of(GithubAppConfig(id = 2, appId = "2", privateKeyPem = "pem", webhookSecret = null))
        every { configs.findById(3L) } returns Optional.of(GithubAppConfig(id = 3, appId = "3", privateKeyPem = "pem", webhookSecret = " "))
        listOf(2L, 3L).forEach {
            assertThat(service().receive(it, sign(with = "x"), delivery, "dependabot_alert", body)).isEqualTo(GithubWebhookReceipt.Unauthorized)
        }
        verify(exactly = 0) { deliveries.save(any<GithubWebhookDelivery>()) }
    }

    @Test
    fun `a replayed delivery id is a Duplicate and nothing is queued`() {
        every { deliveries.existsByDeliveryId(delivery) } returns true
        assertThat(service().receive(1, sign(), delivery, "dependabot_alert", body)).isEqualTo(GithubWebhookReceipt.Duplicate)
        verify(exactly = 0) { deliveries.save(any<GithubWebhookDelivery>()) }
    }

    @Test
    fun `losing the race on the unique delivery id is also a Duplicate`() {
        every { deliveries.existsByDeliveryId(delivery) } returnsMany listOf(false, true)
        every { deliveries.save(any<GithubWebhookDelivery>()) } throws DataAccessException("Duplicate entry")
        assertThat(service().receive(1, sign(), delivery, "dependabot_alert", body)).isEqualTo(GithubWebhookReceipt.Duplicate)
    }

    @Test
    fun `a failing save that is not a duplicate is not hidden`() {
        every { deliveries.save(any<GithubWebhookDelivery>()) } throws DataAccessException("connection lost")
        org.assertj.core.api.Assertions.assertThatThrownBy { service().receive(1, sign(), delivery, "dependabot_alert", body) }
            .isInstanceOf(DataAccessException::class.java)
    }

    @Test
    fun `unknown events and actions are stored as IGNORED, not queued`() {
        val rows = mutableListOf<GithubWebhookDelivery>()
        every { deliveries.save(any<GithubWebhookDelivery>()) } answers { firstArg<GithubWebhookDelivery>().also { rows.add(it) }.copy(id = 1) }
        val push = """{"ref":"refs/heads/main","repository":{"id":7},"installation":{"id":9}}""".toByteArray()
        val ping = """{"zen":"keep it simple"}""".toByteArray()
        val other = """{"action":"assigned","repository":{"id":7},"installation":{"id":9}}""".toByteArray()

        assertThat(service().receive(1, sign(push), "aaaaaaaa-1", "push", push)).isEqualTo(GithubWebhookReceipt.Ignored)
        assertThat(service().receive(1, sign(ping), "aaaaaaaa-2", "ping", ping)).isEqualTo(GithubWebhookReceipt.Ignored)
        assertThat(service().receive(1, sign(other), "aaaaaaaa-3", "dependabot_alert", other)).isEqualTo(GithubWebhookReceipt.Ignored)

        assertThat(rows).hasSize(3)
        assertThat(rows.map { it.status }).containsOnly(GithubWebhookStatus.IGNORED)
        assertThat(rows.map { it.processedAt }).doesNotContainNull()
    }

    @Test
    fun `a full queue answers Busy and stores nothing`() {
        every { deliveries.countByStatus(GithubWebhookStatus.QUEUED) } returns 3
        assertThat(service(settings(queued = 3)).receive(1, sign(), delivery, "dependabot_alert", body)).isEqualTo(GithubWebhookReceipt.Busy)
        verify(exactly = 0) { deliveries.save(any<GithubWebhookDelivery>()) }
    }

    @Test
    fun `an ignored delivery is still stored when the queue is full`() {
        every { deliveries.countByStatus(GithubWebhookStatus.QUEUED) } returns 3
        val ping = """{"zen":"x"}""".toByteArray()
        assertThat(service(settings(queued = 3)).receive(1, sign(ping), delivery, "ping", ping)).isEqualTo(GithubWebhookReceipt.Ignored)
    }

    @Test
    fun `an authentic request with a bad delivery id, event or payload is Rejected`() {
        assertThat(service().receive(1, sign(), null, "dependabot_alert", body)).isInstanceOf(GithubWebhookReceipt.Rejected::class.java)
        assertThat(service().receive(1, sign(), "short", "dependabot_alert", body)).isInstanceOf(GithubWebhookReceipt.Rejected::class.java)
        assertThat(service().receive(1, sign(), "bad id with spaces\nand newline", "dependabot_alert", body)).isInstanceOf(GithubWebhookReceipt.Rejected::class.java)
        assertThat(service().receive(1, sign(), delivery, null, body)).isInstanceOf(GithubWebhookReceipt.Rejected::class.java)
        assertThat(service().receive(1, sign(), delivery, "Dependabot Alert", body)).isInstanceOf(GithubWebhookReceipt.Rejected::class.java)
        val junk = "not json".toByteArray()
        assertThat(service().receive(1, sign(junk), delivery, "dependabot_alert", junk)).isEqualTo(GithubWebhookReceipt.Rejected("invalid payload"))
        verify(exactly = 0) { deliveries.save(any<GithubWebhookDelivery>()) }
    }

    @Test
    fun `list bounds the page size`() {
        val pageable = slot<Pageable>()
        every { deliveries.findAllOrderByIdDesc(capture(pageable)) } returns io.micronaut.data.model.Page.empty()
        service().list(-3, 100_000)
        assertThat(pageable.captured.size).isEqualTo(GithubWebhookService.MAX_PAGE_SIZE)
        assertThat(pageable.captured.number).isEqualTo(0)
    }

    @Test
    fun `status reports the endpoint path and whether a secret is set, never the secret`() {
        val masked = GithubAppConfig(id = 1, appId = "1", privateKeyPem = "pem", webhookSecret = GithubAppConfig.WEBHOOK_SECRET_MASK)
        val bare = GithubAppConfig(id = 2, appId = "2", privateKeyPem = "pem", webhookSecret = null)
        every { connections.list() } returns listOf(masked, bare)
        every { deliveries.findFirstByConnectionIdOrderByIdDesc(1) } returns GithubWebhookDelivery(id = 5, connectionId = 1, status = "DONE")
        every { deliveries.findFirstByConnectionIdOrderByIdDesc(2) } returns null

        val report = service().status()

        assertThat(report.webhooksEnabled).isTrue()
        assertThat(report.connections.map { it.endpointPath }).containsExactly("/api/public/github/webhooks/1", "/api/public/github/webhooks/2")
        assertThat(report.connections.map { it.secretConfigured }).containsExactly(true, false)
        assertThat(report.connections[0].lastDeliveryStatus).isEqualTo("DONE")
        assertThat(report.toString()).doesNotContain(GithubAppConfig.WEBHOOK_SECRET_MASK).doesNotContain(secret)
    }

    @Test
    fun `loggable removes control characters and bounds a client header`() {
        assertThat(GithubWebhookService.loggable("abc\r\nINFO forged")).isEqualTo("abc??INFO?forged")
        assertThat(GithubWebhookService.loggable("x".repeat(500))).hasSize(64)
        assertThat(GithubWebhookService.loggable(null)).isEqualTo("-")
    }
}
