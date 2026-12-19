package com.secman.controller

import com.secman.domain.GithubAppConfig
import com.secman.repository.GithubAppConfigRepository
import com.secman.repository.GithubWebhookDeliveryRepository
import com.secman.service.GithubWebhookSignature
import com.secman.testutil.BaseIntegrationTest
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** With the default configuration (`secman.github.webhooks.enabled` unset) the endpoint does not exist: 404, nothing stored. */
@MicronautTest(environments = ["test"], transactional = false)
class GithubWebhookDisabledIntegrationTest : BaseIntegrationTest() {

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Inject
    lateinit var configRepository: GithubAppConfigRepository

    @Inject
    lateinit var deliveryRepository: GithubWebhookDeliveryRepository

    @Test
    fun `a perfectly signed delivery is 404 while webhooks are switched off`() {
        val secret = "fake-${java.util.UUID.randomUUID()}"
        val connectionId = configRepository.save(
            GithubAppConfig(appId = "off-${System.nanoTime()}", privateKeyPem = "-----BEGIN RSA PRIVATE KEY-----\nk\n-----END RSA PRIVATE KEY-----", webhookSecret = secret)
        ).id!!
        try {
            val body = """{"action":"created","repository":{"id":7},"installation":{"id":9}}""".toByteArray()
            val before = deliveryRepository.count()
            val request = HttpRequest.POST("/api/public/github/webhooks/$connectionId", body)
                .contentType(MediaType.APPLICATION_JSON_TYPE)
                .header("X-GitHub-Delivery", java.util.UUID.randomUUID().toString())
                .header("X-GitHub-Event", "dependabot_alert")
                .header("X-Hub-Signature-256", GithubWebhookSignature.headerFor(secret, body))

            val status = try {
                client.toBlocking().exchange(request, ByteArray::class.java).status
            } catch (e: HttpClientResponseException) {
                e.status
            }

            assertThat(status).isEqualTo(HttpStatus.NOT_FOUND)
            assertThat(deliveryRepository.count()).isEqualTo(before)
        } finally {
            configRepository.deleteById(connectionId)
        }
    }
}
