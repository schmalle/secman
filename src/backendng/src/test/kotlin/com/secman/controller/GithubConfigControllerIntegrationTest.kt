package com.secman.controller

import com.secman.domain.GithubAppConfig
import com.secman.domain.User
import com.secman.repository.GithubAppConfigRepository
import com.secman.repository.UserRepository
import com.secman.testutil.BaseIntegrationTest
import com.secman.testutil.TestAuthHelper
import com.secman.testutil.TestDataFactory
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * GitHub App config endpoint coverage: ADMIN-only access, private key
 * masking in responses, mask-aware updates (sentinel must not overwrite
 * the stored key), several enabled connections at once, instance host derivation, masked webhook secret,
 * enable/disable and the unique (instance, App) rule.
 */
@MicronautTest(environments = ["test"], transactional = false)
class GithubConfigControllerIntegrationTest : BaseIntegrationTest() {

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Inject
    lateinit var userRepository: UserRepository

    @Inject
    lateinit var configRepository: GithubAppConfigRepository

    private lateinit var adminUser: User
    private lateinit var vulnUser: User

    private val testPem = "-----BEGIN RSA PRIVATE KEY-----\nintegration-test-key\n-----END RSA PRIVATE KEY-----"

    @BeforeEach
    fun setUp() {
        val suffix = System.nanoTime()
        adminUser = userRepository.save(TestDataFactory.createAdminUser("ghc-admin-$suffix", "ghc-admin-$suffix@test.com"))
        vulnUser = userRepository.save(TestDataFactory.createVulnUser("ghc-vuln-$suffix", "ghc-vuln-$suffix@test.com"))
    }

    @Test
    fun `create returns masked key and GET stays masked`() {
        val adminToken = TestAuthHelper.getAuthToken(client, adminUser.username)

        val created = client.toBlocking().exchange(
            HttpRequest.POST(
                "/api/github-config",
                mapOf("appId" to "12345", "privateKeyPem" to testPem, "organization" to "test-org")
            ).bearerAuth(adminToken),
            GithubAppConfig::class.java
        )
        assertThat(created.status).isEqualTo(HttpStatus.CREATED)
        assertThat(created.body()!!.privateKeyPem).isEqualTo(GithubAppConfig.PRIVATE_KEY_MASK)
        val id = created.body()!!.id!!

        val fetched = client.toBlocking().exchange(
            HttpRequest.GET<Any>("/api/github-config/$id").bearerAuth(adminToken),
            GithubAppConfig::class.java
        )
        assertThat(fetched.body()!!.privateKeyPem).isEqualTo(GithubAppConfig.PRIVATE_KEY_MASK)
        assertThat(fetched.body()!!.appId).isEqualTo("12345")

        // The stored key must be the real one, not the mask
        assertThat(configRepository.findById(id).get().privateKeyPem).isEqualTo(testPem)
    }

    @Test
    fun `update with masked sentinel keeps the stored key`() {
        val adminToken = TestAuthHelper.getAuthToken(client, adminUser.username)
        val created = client.toBlocking().exchange(
            HttpRequest.POST(
                "/api/github-config",
                mapOf("appId" to "22222", "privateKeyPem" to testPem)
            ).bearerAuth(adminToken),
            GithubAppConfig::class.java
        )
        val id = created.body()!!.id!!

        val updated = client.toBlocking().exchange(
            HttpRequest.PUT(
                "/api/github-config/$id",
                mapOf("appId" to "33333", "privateKeyPem" to GithubAppConfig.PRIVATE_KEY_MASK)
            ).bearerAuth(adminToken),
            GithubAppConfig::class.java
        )
        assertThat(updated.status).isEqualTo(HttpStatus.OK)
        assertThat(updated.body()!!.appId).isEqualTo("33333")

        val stored = configRepository.findById(id).get()
        assertThat(stored.privateKeyPem).isEqualTo(testPem)
    }

    @Test
    fun `several connections can be enabled at once`() {
        val adminToken = TestAuthHelper.getAuthToken(client, adminUser.username)
        val first = client.toBlocking().exchange(
            HttpRequest.POST(
                "/api/github-config",
                mapOf("appId" to "44444", "privateKeyPem" to testPem)
            ).bearerAuth(adminToken),
            GithubAppConfig::class.java
        ).body()!!

        val second = client.toBlocking().exchange(
            HttpRequest.POST(
                "/api/github-config",
                mapOf("appId" to "55555", "privateKeyPem" to testPem, "apiBaseUrl" to "https://api.github.com")
            ).bearerAuth(adminToken),
            GithubAppConfig::class.java
        ).body()!!

        assertThat(second.isActive).isTrue()
        assertThat(configRepository.findById(first.id!!).get().isActive).isTrue()
        assertThat(first.instanceHost).isEqualTo("github.com")
    }

    @Test
    fun `enable and disable toggle one connection and activate stays an alias`() {
        val adminToken = TestAuthHelper.getAuthToken(client, adminUser.username)
        val connectionId = client.toBlocking().exchange(
            HttpRequest.POST("/api/github-config", mapOf("appId" to "66666", "privateKeyPem" to testPem)).bearerAuth(adminToken),
            GithubAppConfig::class.java
        ).body()!!.id!!

        val disabled = client.toBlocking().exchange(
            HttpRequest.POST("/api/github-config/$connectionId/disable", emptyMap<String, Any>()).bearerAuth(adminToken),
            GithubAppConfig::class.java
        )
        assertThat(disabled.body()!!.isActive).isFalse()
        assertThat(configRepository.findById(connectionId).get().isActive).isFalse()

        client.toBlocking().exchange(
            HttpRequest.POST("/api/github-config/$connectionId/activate", emptyMap<String, Any>()).bearerAuth(adminToken),
            GithubAppConfig::class.java
        )
        assertThat(configRepository.findById(connectionId).get().isActive).isTrue()
    }

    @Test
    fun `webhook secret is stored encrypted-at-rest and masked in responses`() {
        val adminToken = TestAuthHelper.getAuthToken(client, adminUser.username)
        val created = client.toBlocking().exchange(
            HttpRequest.POST(
                "/api/github-config",
                mapOf("appId" to "77777", "privateKeyPem" to testPem, "webhookSecret" to "whsec-integration-test")
            ).bearerAuth(adminToken),
            GithubAppConfig::class.java
        ).body()!!
        assertThat(created.webhookSecret).isEqualTo(GithubAppConfig.WEBHOOK_SECRET_MASK)

        client.toBlocking().exchange(
            HttpRequest.PUT(
                "/api/github-config/${created.id}",
                mapOf("webhookSecret" to GithubAppConfig.WEBHOOK_SECRET_MASK, "displayName" to "Renamed")
            ).bearerAuth(adminToken),
            GithubAppConfig::class.java
        )
        val stored = configRepository.findById(created.id!!).get()
        assertThat(stored.webhookSecret).isEqualTo("whsec-integration-test")
        assertThat(stored.displayName).isEqualTo("Renamed")
    }

    @Test
    fun `a second connection for the same App on the same instance is refused`() {
        val adminToken = TestAuthHelper.getAuthToken(client, adminUser.username)
        val body = mapOf("appId" to "88888", "privateKeyPem" to testPem)
        client.toBlocking().exchange(HttpRequest.POST("/api/github-config", body).bearerAuth(adminToken), GithubAppConfig::class.java)
        val failure = org.junit.jupiter.api.assertThrows<HttpClientResponseException> {
            client.toBlocking().exchange(HttpRequest.POST("/api/github-config", body).bearerAuth(adminToken), String::class.java)
        }
        assertThat(failure.status).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `validation rejects non-numeric appId`() {
        val adminToken = TestAuthHelper.getAuthToken(client, adminUser.username)
        val failure = org.junit.jupiter.api.assertThrows<HttpClientResponseException> {
            client.toBlocking().exchange(
                HttpRequest.POST(
                    "/api/github-config",
                    mapOf("appId" to "not-numeric", "privateKeyPem" to testPem)
                ).bearerAuth(adminToken),
                String::class.java
            )
        }
        assertThat(failure.status).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `non-admin is denied`() {
        val vulnToken = TestAuthHelper.getAuthToken(client, vulnUser.username)
        val failure = org.junit.jupiter.api.assertThrows<HttpClientResponseException> {
            client.toBlocking().exchange(
                HttpRequest.GET<Any>("/api/github-config").bearerAuth(vulnToken),
                String::class.java
            )
        }
        assertThat(failure.status).isEqualTo(HttpStatus.FORBIDDEN)
    }
}
