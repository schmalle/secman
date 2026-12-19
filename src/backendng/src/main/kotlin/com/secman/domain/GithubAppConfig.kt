package com.secman.domain

import com.secman.util.EncryptedStringConverter
import io.micronaut.serde.annotation.Serdeable
import jakarta.persistence.*
import jakarta.validation.constraints.NotBlank
import org.hibernate.annotations.CreationTimestamp
import org.hibernate.annotations.UpdateTimestamp
import java.time.LocalDateTime

/**
 * One GitHub App **connection**: the credentials of an App on one GitHub deployment (github.com,
 * a GHE.com tenant or a GHES host), used to import repositories and their open Dependabot alerts.
 * Several connections can be enabled at once ([isActive] means enabled). The private key and the
 * webhook secret are secrets: encrypted at rest and masked in every API response. App ID,
 * installation ID and organization are public identifiers.
 */
@Entity
@Table(
    name = "github_app_config",
    uniqueConstraints = [UniqueConstraint(name = "uk_github_app_instance_app", columnNames = ["instance_host", "app_id"])]
)
@Serdeable
data class GithubAppConfig(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,

    @Column(name = "app_id", nullable = false, length = 64)
    @NotBlank
    val appId: String,

    @Column(name = "private_key_pem", nullable = false, columnDefinition = "TEXT")
    @NotBlank
    @Convert(converter = EncryptedStringConverter::class)
    val privateKeyPem: String,

    /** Installation ID; when null the installation is resolved via the organization. */
    @Column(name = "installation_id", length = 64)
    val installationId: String? = null,

    /** Organization login used to pick the installation when installationId is unset. */
    @Column(name = "organization", length = 255)
    val organization: String? = null,

    /** REST API root for GitHub Enterprise Server tenants, e.g. "https://ghe.corp.example.com/api/v3". Null/blank = public GitHub. */
    @Column(name = "api_base_url", length = 512)
    val apiBaseUrl: String? = null,

    /** Enabled connections take part in the import; any number may be enabled. */
    @Column(name = "is_active", nullable = false)
    val isActive: Boolean = true,

    /** Label shown in the UI, mails and MCP output. */
    @Column(name = "display_name", length = 255)
    val displayName: String? = null,

    /** Web host of the deployment, derived from [apiBaseUrl] on save (see [GithubInstances.hostFor]). */
    @Column(name = "instance_host", nullable = false, length = 255)
    val instanceHost: String = "github.com",

    /** Optional comma list of organisation/account logins to import; null or blank = every installation. */
    @Column(name = "allowed_organizations", length = 1024)
    val allowedOrganizations: String? = null,

    /** Owner resolution runs for this connection (used from a later phase on). */
    @Column(name = "owner_discovery_enabled", nullable = false)
    val ownerDiscoveryEnabled: Boolean = true,

    /** Webhook HMAC secret; stored encrypted, masked in responses, no behaviour yet. */
    @Column(name = "webhook_secret", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter::class)
    val webhookSecret: String? = null,

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    val createdAt: LocalDateTime? = null,

    @UpdateTimestamp
    @Column(name = "updated_at")
    val updatedAt: LocalDateTime? = null
) {
    companion object {
        const val PRIVATE_KEY_MASK = "***HIDDEN***"
        const val WEBHOOK_SECRET_MASK = PRIVATE_KEY_MASK
        const val MAX_WEBHOOK_SECRET_LENGTH = 255
        const val PUBLIC_API_BASE_URL = "https://api.github.com"
    }

    /** Resolved REST API root: the configured tenant URL (trimmed, no trailing slash) or public GitHub. */
    fun effectiveApiBaseUrl(): String =
        apiBaseUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotBlank() } ?: PUBLIC_API_BASE_URL

    /** Copy with the private key and the webhook secret masked for API responses. */
    fun toSafeResponse(): GithubAppConfig {
        return copy(
            privateKeyPem = if (privateKeyPem.isNotBlank()) PRIVATE_KEY_MASK else "",
            webhookSecret = if (webhookSecret.isNullOrBlank()) null else WEBHOOK_SECRET_MASK
        )
    }

    /** Label for logs and mails; never contains a secret. */
    fun label(): String = displayName?.takeIf { it.isNotBlank() } ?: "GitHub App $appId ($instanceHost)"

    /** Lower-cased organisation filter; empty = every installation is imported. */
    fun allowedOrganizationSet(): Set<String> =
        allowedOrganizations.orEmpty().split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()

    /** True when the caller sent a real new key (not the mask). */
    fun shouldUpdateCredentials(newPrivateKeyPem: String?): Boolean {
        return newPrivateKeyPem != null && newPrivateKeyPem != PRIVATE_KEY_MASK
    }

    fun withUpdatedCredentials(newPrivateKeyPem: String?): GithubAppConfig {
        return copy(
            privateKeyPem = if (shouldUpdateCredentials(newPrivateKeyPem)) newPrivateKeyPem!! else privateKeyPem
        )
    }

    fun activate(): GithubAppConfig = copy(isActive = true)

    fun deactivate(): GithubAppConfig = copy(isActive = false)

    fun validate(): List<String> {
        val errors = mutableListOf<String>()
        if (instanceHost.isBlank()) {
            errors.add("Instance host could not be derived from the API base URL")
        }
        allowedOrganizationSet().filterNot { com.secman.service.GithubNames.isValidOwner(it) }.forEach {
            errors.add("Allowed organization '${it.take(40)}' is not a valid GitHub login")
        }
        if ((displayName?.length ?: 0) > 255) {
            errors.add("Display name must not exceed 255 characters")
        }
        if ((webhookSecret?.length ?: 0) > MAX_WEBHOOK_SECRET_LENGTH) {
            errors.add("Webhook secret must not exceed $MAX_WEBHOOK_SECRET_LENGTH characters")
        }
        if (appId.isBlank()) {
            errors.add("App ID cannot be empty")
        } else if (!appId.all { it.isDigit() }) {
            errors.add("App ID must be numeric")
        }
        if (privateKeyPem.isBlank()) {
            errors.add("Private key cannot be empty")
        } else if (!privateKeyPem.contains("PRIVATE KEY")) {
            errors.add("Private key must be a PEM-encoded RSA key (BEGIN [RSA] PRIVATE KEY)")
        }
        val installationIdValue = installationId
        if (installationIdValue != null && installationIdValue.isNotBlank() && !installationIdValue.all { it.isDigit() }) {
            errors.add("Installation ID must be numeric")
        }
        val apiBaseUrlValue = apiBaseUrl
        if (apiBaseUrlValue != null && apiBaseUrlValue.isNotBlank() &&
            !apiBaseUrlValue.trim().startsWith("https://", ignoreCase = true)
        ) {
            errors.add("API base URL must start with https://")
        }
        return errors
    }

    override fun toString(): String {
        return "GithubAppConfig(id=$id, appId='$appId', installationId=$installationId, organization=$organization, apiBaseUrl=$apiBaseUrl, instanceHost=$instanceHost, isActive=$isActive)"
    }
}
