package com.secman.controller

import com.secman.domain.GithubAppConfig
import com.secman.domain.User
import com.secman.repository.GithubAppConfigRepository
import com.secman.repository.GithubWebhookDeliveryRepository
import com.secman.repository.UserRepository
import com.secman.service.GithubWebhookSignature
import com.secman.testutil.BaseIntegrationTest
import com.secman.testutil.TestAuthHelper
import com.secman.testutil.TestDataFactory
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import io.micronaut.test.support.TestPropertyProvider
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

/**
 * The public webhook endpoint end to end through the real filter chain, security rules and the raw
 * body binding: signed delivery, bad signature, replay, oversized, unknown connection, and the ADMIN
 * view. Webhooks are switched on for this class; the 404 of the switched-off default is covered by
 * [GithubWebhookDisabledIntegrationTest]. GitHub itself is never contacted: the worker is not run.
 */
@MicronautTest(environments = ["test"], transactional = false)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GithubWebhookEndpointIntegrationTest : BaseIntegrationTest(), TestPropertyProvider {

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Inject
    lateinit var userRepository: UserRepository

    @Inject
    lateinit var configRepository: GithubAppConfigRepository

    @Inject
    lateinit var deliveryRepository: GithubWebhookDeliveryRepository

    override fun getProperties(): Map<String, String> = mapOf(
        "secman.github.webhooks.enabled" to "true",
        "secman.github.webhooks.max-body-bytes" to "2048"
    )

    private val secret = "fake-${java.util.UUID.randomUUID()}"
    private lateinit var admin: User
    private lateinit var normal: User
    private var connectionId = 0L
    private var noSecretConnectionId = 0L

    private val pem = "-----BEGIN RSA PRIVATE KEY-----\nintegration-test-key\n-----END RSA PRIVATE KEY-----"
    private val payload = """{"action":"created","repository":{"id":7},"installation":{"id":9}}""".toByteArray()

    @BeforeEach
    fun setUp() {
        val suffix = System.nanoTime()
        admin = userRepository.save(TestDataFactory.createAdminUser("ghw-admin-$suffix", "ghw-admin-$suffix@test.com"))
        normal = userRepository.save(TestDataFactory.createRegularUser("ghw-user-$suffix", "ghw-user-$suffix@test.com"))
        connectionId = configRepository.save(
            GithubAppConfig(appId = "wh-$suffix", privateKeyPem = pem, webhookSecret = secret)
        ).id!!
        noSecretConnectionId = configRepository.save(GithubAppConfig(appId = "wn-$suffix", privateKeyPem = pem)).id!!
    }

    @AfterEach
    fun tearDown() {
        deliveryRepository.deleteAll()
        configRepository.deleteById(connectionId)
        configRepository.deleteById(noSecretConnectionId)
    }

    private fun post(
        id: Long = connectionId,
        body: ByteArray = payload,
        signature: String? = GithubWebhookSignature.headerFor(secret, body),
        delivery: String = java.util.UUID.randomUUID().toString(),
        event: String = "dependabot_alert"
    ): HttpStatus {
        var request = HttpRequest.POST("/api/public/github/webhooks/$id", body)
            .contentType(MediaType.APPLICATION_JSON_TYPE)
            .header("X-GitHub-Delivery", delivery)
            .header("X-GitHub-Event", event)
        if (signature != null) request = request.header("X-Hub-Signature-256", signature)
        return try {
            client.toBlocking().exchange(request, ByteArray::class.java).status
        } catch (e: HttpClientResponseException) {
            e.status
        }
    }

    @Test
    fun `a signed delivery is accepted and queued`() {
        val delivery = java.util.UUID.randomUUID().toString()

        assertThat(post(delivery = delivery)).isEqualTo(HttpStatus.ACCEPTED)

        val stored = deliveryRepository.findByDeliveryId(delivery).get()
        assertThat(stored.status).isEqualTo("QUEUED")
        assertThat(stored.connectionId).isEqualTo(connectionId)
        assertThat(stored.repoGithubId).isEqualTo(7)
    }

    @Test
    fun `a signed delivery needs no session, and a stale cookie does not turn it into a 401`() {
        val body = payload
        val request = HttpRequest.POST("/api/public/github/webhooks/$connectionId", body)
            .contentType(MediaType.APPLICATION_JSON_TYPE)
            .header("X-GitHub-Delivery", java.util.UUID.randomUUID().toString())
            .header("X-GitHub-Event", "dependabot_alert")
            .header("X-Hub-Signature-256", GithubWebhookSignature.headerFor(secret, body))
            .header("Cookie", "secman_auth=stale-invalid-token")
        assertThat(client.toBlocking().exchange(request, ByteArray::class.java).status).isEqualTo(HttpStatus.ACCEPTED)
    }

    @Test
    fun `a bad signature is 401 and nothing is stored`() {
        val before = deliveryRepository.count()
        val delivery = java.util.UUID.randomUUID().toString()

        assertThat(post(signature = GithubWebhookSignature.headerFor("wrong-secret", payload), delivery = delivery)).isEqualTo(HttpStatus.UNAUTHORIZED)
        assertThat(post(signature = null)).isEqualTo(HttpStatus.UNAUTHORIZED)
        assertThat(post(signature = "sha256=nothex")).isEqualTo(HttpStatus.UNAUTHORIZED)
        assertThat(post(body = payload + 0x20, signature = GithubWebhookSignature.headerFor(secret, payload))).isEqualTo(HttpStatus.UNAUTHORIZED)

        assertThat(deliveryRepository.count()).isEqualTo(before)
    }

    @Test
    fun `an unknown connection and a connection without a secret are 401`() {
        assertThat(post(id = 9_999_999L)).isEqualTo(HttpStatus.UNAUTHORIZED)
        assertThat(post(id = noSecretConnectionId, signature = GithubWebhookSignature.headerFor("x", payload))).isEqualTo(HttpStatus.UNAUTHORIZED)
    }

    @Test
    fun `a replayed delivery id is acknowledged and queued only once`() {
        val delivery = java.util.UUID.randomUUID().toString()

        assertThat(post(delivery = delivery)).isEqualTo(HttpStatus.ACCEPTED)
        assertThat(post(delivery = delivery)).isEqualTo(HttpStatus.OK)

        assertThat(deliveryRepository.existsByDeliveryId(delivery)).isTrue()
    }

    @Test
    fun `an oversized body is 413 and nothing is stored`() {
        val before = deliveryRepository.count()
        val big = ByteArray(4096) { 'a'.code.toByte() }

        assertThat(post(body = big)).isEqualTo(HttpStatus.REQUEST_ENTITY_TOO_LARGE)

        assertThat(deliveryRepository.count()).isEqualTo(before)
    }

    @Test
    fun `an unsupported event is acknowledged and stored as ignored`() {
        val delivery = java.util.UUID.randomUUID().toString()
        val push = """{"ref":"refs/heads/main"}""".toByteArray()

        assertThat(post(body = push, signature = GithubWebhookSignature.headerFor(secret, push), delivery = delivery, event = "push")).isEqualTo(HttpStatus.OK)

        assertThat(deliveryRepository.findByDeliveryId(delivery).get().status).isEqualTo("IGNORED")
    }

    @Test
    fun `the delivery list is ADMIN only and carries no secret`() {
        post()
        val adminToken = TestAuthHelper.getAuthToken(client, admin.username)
        val userToken = TestAuthHelper.getAuthToken(client, normal.username)

        val list = client.toBlocking().exchange(
            HttpRequest.GET<Any>("/api/github/webhooks/deliveries?size=5").bearerAuth(adminToken), String::class.java
        )
        assertThat(list.status).isEqualTo(HttpStatus.OK)
        assertThat(list.body()).contains("dependabot_alert").doesNotContain(secret)

        val status = client.toBlocking().exchange(
            HttpRequest.GET<Any>("/api/github/webhooks/status").bearerAuth(adminToken), String::class.java
        )
        assertThat(status.body()).contains("\"secretConfigured\":true").contains("/api/public/github/webhooks/$connectionId").doesNotContain(secret)

        listOf("/api/github/webhooks/deliveries", "/api/github/webhooks/status").forEach { path ->
            val denied = org.junit.jupiter.api.Assertions.assertThrows(HttpClientResponseException::class.java) {
                client.toBlocking().exchange(HttpRequest.GET<Any>(path).bearerAuth(userToken), String::class.java)
            }
            assertThat(denied.status).isEqualTo(HttpStatus.FORBIDDEN)
            val anonymous = org.junit.jupiter.api.Assertions.assertThrows(HttpClientResponseException::class.java) {
                client.toBlocking().exchange(HttpRequest.GET<Any>(path), String::class.java)
            }
            assertThat(anonymous.status).isEqualTo(HttpStatus.UNAUTHORIZED)
        }
    }
}
