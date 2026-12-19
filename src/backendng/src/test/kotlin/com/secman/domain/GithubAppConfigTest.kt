package com.secman.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Masking, validation and label rules of a GitHub App connection. */
class GithubAppConfigTest {

    private val config = GithubAppConfig(
        id = 1,
        appId = "12345",
        privateKeyPem = "-----BEGIN RSA PRIVATE KEY-----\nsecret\n-----END RSA PRIVATE KEY-----",
        installationId = "678",
        organization = "my-org"
    )

    @Test
    fun `toSafeResponse masks only the private key`() {
        val safe = config.toSafeResponse()
        assertThat(safe.privateKeyPem).isEqualTo(GithubAppConfig.PRIVATE_KEY_MASK)
        assertThat(safe.appId).isEqualTo("12345")
        assertThat(safe.installationId).isEqualTo("678")
        assertThat(safe.organization).isEqualTo("my-org")
    }

    @Test
    fun `toSafeResponse masks the webhook secret and leaves an unset one null`() {
        assertThat(config.toSafeResponse().webhookSecret).isNull()
        val fakeValue = listOf("whsec", "fake").joinToString("-")
        val safe = config.copy(webhookSecret = fakeValue).toSafeResponse()
        assertThat(safe.webhookSecret).isEqualTo(GithubAppConfig.WEBHOOK_SECRET_MASK)
        assertThat(safe.toString()).doesNotContain(fakeValue).doesNotContain("BEGIN")
    }

    @Test
    fun `allowed organizations are lower-cased and validated`() {
        val padded = config.copy(allowedOrganizations = " Acme, corp-two ,")
        assertThat(padded.allowedOrganizationSet()).containsExactlyInAnyOrder("acme", "corp-two")
        assertThat(padded.validate()).isEmpty()
        assertThat(config.copy(allowedOrganizations = "ok,bad/name").validate()).anySatisfy {
            assertThat(it).contains("not a valid GitHub login")
        }
        assertThat(config.allowedOrganizationSet()).isEmpty()
    }

    @Test
    fun `label falls back to app id and instance`() {
        assertThat(config.label()).isEqualTo("GitHub App 12345 (github.com)")
        assertThat(config.copy(displayName = "Corp GHES").label()).isEqualTo("Corp GHES")
    }

    @Test
    fun `masked sentinel does not overwrite the stored key`() {
        assertThat(config.shouldUpdateCredentials(GithubAppConfig.PRIVATE_KEY_MASK)).isFalse()
        assertThat(config.shouldUpdateCredentials(null)).isFalse()
        val updated = config.withUpdatedCredentials(GithubAppConfig.PRIVATE_KEY_MASK)
        assertThat(updated.privateKeyPem).isEqualTo(config.privateKeyPem)
    }

    @Test
    fun `real new key replaces the stored key`() {
        val newKey = "-----BEGIN PRIVATE KEY-----\nnew\n-----END PRIVATE KEY-----"
        assertThat(config.shouldUpdateCredentials(newKey)).isTrue()
        assertThat(config.withUpdatedCredentials(newKey).privateKeyPem).isEqualTo(newKey)
    }

    @Test
    fun `validate rejects non-numeric appId and non-PEM key`() {
        assertThat(config.validate()).isEmpty()
        assertThat(config.copy(appId = "abc").validate()).anySatisfy {
            assertThat(it).contains("App ID must be numeric")
        }
        assertThat(config.copy(privateKeyPem = "not a pem").validate()).anySatisfy {
            assertThat(it).contains("PEM")
        }
        assertThat(config.copy(installationId = "x1").validate()).anySatisfy {
            assertThat(it).contains("Installation ID must be numeric")
        }
        assertThat(config.copy(apiBaseUrl = "ghe.example.com/api/v3").validate()).anySatisfy {
            assertThat(it).contains("API base URL must start with https://")
        }
        assertThat(config.copy(apiBaseUrl = "http://ghe.example.com/api/v3").validate()).anySatisfy {
            assertThat(it).contains("API base URL must start with https://")
        }
        assertThat(config.copy(apiBaseUrl = "https://ghe.example.com/api/v3").validate()).isEmpty()
    }

    @Test
    fun `effectiveApiBaseUrl falls back to public GitHub when unset`() {
        assertThat(config.effectiveApiBaseUrl()).isEqualTo("https://api.github.com")
        assertThat(config.copy(apiBaseUrl = "").effectiveApiBaseUrl()).isEqualTo("https://api.github.com")
    }

    @Test
    fun `effectiveApiBaseUrl trims whitespace and a trailing slash for GHE tenants`() {
        val ghe = config.copy(apiBaseUrl = " https://ghe.corp.example.com/api/v3/ ")
        assertThat(ghe.effectiveApiBaseUrl()).isEqualTo("https://ghe.corp.example.com/api/v3")
    }
}
