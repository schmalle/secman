package com.secman.service

import com.secman.domain.GithubAppConfig
import com.secman.repository.GithubAppConfigRepository
import io.micronaut.data.model.Sort
import io.micronaut.serde.annotation.Serdeable
import io.micronaut.transaction.annotation.Transactional
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory

/**
 * Management of GitHub App connections, shared by the ADMIN REST controller and the MCP tools so
 * both enforce the same rules: host policy, unique (instance, App), organisation-name validation,
 * masked secrets. Every response is the masked copy; secrets never leave this service.
 */
@Singleton
open class GithubConnectionService(
    private val repository: GithubAppConfigRepository,
    private val client: GithubAppClientService,
    private val hostPolicy: GithubApiHostPolicy
) {
    private val log = LoggerFactory.getLogger(GithubConnectionService::class.java)

    /** The request cannot be applied; the message is client-safe. */
    class InvalidConnectionException(message: String) : RuntimeException(message)

    /** The connection does not exist. */
    class ConnectionNotFoundException(id: Long) : RuntimeException("GitHub connection $id not found")

    /** Fields of a new connection; the private key and webhook secret are accepted here (REST only). */
    data class NewConnection(
        val appId: String,
        val privateKeyPem: String,
        val installationId: String? = null,
        val organization: String? = null,
        val apiBaseUrl: String? = null,
        val displayName: String? = null,
        val allowedOrganizations: String? = null,
        val ownerDiscoveryEnabled: Boolean = true,
        val webhookSecret: String? = null,
        val enabled: Boolean = true
    )

    /**
     * Partial update: null leaves a field unchanged, a blank string clears an optional text field.
     * [privateKeyPem] and [webhookSecret] keep the stored value when null or the mask.
     */
    data class ConnectionUpdate(
        val appId: String? = null,
        val privateKeyPem: String? = null,
        val installationId: String? = null,
        val organization: String? = null,
        val apiBaseUrl: String? = null,
        val displayName: String? = null,
        val allowedOrganizations: String? = null,
        val ownerDiscoveryEnabled: Boolean? = null,
        val webhookSecret: String? = null,
        val enabled: Boolean? = null
    )

    /** Outcome of [test]: reachable or not, a one-line summary and the per-installation permission report. */
    @Serdeable
    data class TestResult(
        val success: Boolean,
        val message: String,
        val installations: List<GithubAppClientService.InstallationReport> = emptyList()
    )

    @Transactional(readOnly = true)
    open fun list(): List<GithubAppConfig> =
        repository.findAll(Sort.of(Sort.Order.asc("id"))).map { it.toSafeResponse() }

    @Transactional(readOnly = true)
    open fun get(id: Long): GithubAppConfig =
        (repository.findById(id).orElse(null) ?: throw ConnectionNotFoundException(id)).toSafeResponse()

    /** Validates and stores a new connection (host policy, unique App per instance); returns the masked copy. */
    @Transactional
    open fun create(request: NewConnection, actor: String): GithubAppConfig {
        val apiBaseUrl = request.apiBaseUrl.clean()
        val candidate = GithubAppConfig(
            appId = request.appId.trim(),
            privateKeyPem = request.privateKeyPem,
            installationId = request.installationId.clean(),
            organization = request.organization.clean(),
            apiBaseUrl = apiBaseUrl,
            isActive = request.enabled,
            displayName = request.displayName.clean(),
            instanceHost = instanceHostOf(apiBaseUrl),
            allowedOrganizations = normalizeOrganizations(request.allowedOrganizations),
            ownerDiscoveryEnabled = request.ownerDiscoveryEnabled,
            webhookSecret = request.webhookSecret.clean()
        )
        validate(candidate, existingId = null)
        val saved = repository.save(candidate)
        log.info("AUDIT: GitHub connection {} ({}) created by {}", saved.id, saved.instanceHost, actor)
        return saved.toSafeResponse()
    }

    /** Applies a partial update, re-derives the instance host and drops cached tokens of the connection. */
    @Transactional
    open fun update(id: Long, update: ConnectionUpdate, actor: String): GithubAppConfig {
        val existing = repository.findById(id).orElse(null) ?: throw ConnectionNotFoundException(id)
        var updated = existing.withUpdatedCredentials(update.privateKeyPem)
        update.appId?.let { updated = updated.copy(appId = it.trim()) }
        update.installationId?.let { updated = updated.copy(installationId = it.clean()) }
        update.organization?.let { updated = updated.copy(organization = it.clean()) }
        update.displayName?.let { updated = updated.copy(displayName = it.clean()) }
        update.allowedOrganizations?.let { updated = updated.copy(allowedOrganizations = normalizeOrganizations(it)) }
        update.ownerDiscoveryEnabled?.let { updated = updated.copy(ownerDiscoveryEnabled = it) }
        update.enabled?.let { updated = updated.copy(isActive = it) }
        if (update.webhookSecret != null && update.webhookSecret != GithubAppConfig.WEBHOOK_SECRET_MASK) {
            updated = updated.copy(webhookSecret = update.webhookSecret.clean())
        }
        update.apiBaseUrl?.let { updated = updated.copy(apiBaseUrl = it.clean()) }
        updated = updated.copy(instanceHost = instanceHostOf(updated.apiBaseUrl))
        validate(updated, existingId = id)
        val saved = repository.update(updated)
        client.forgetConnection(id)
        log.info("AUDIT: GitHub connection {} updated by {}", id, actor)
        return saved.toSafeResponse()
    }

    /** Deletes the connection and its cached tokens; repositories keep their data. */
    @Transactional
    open fun delete(id: Long, actor: String) {
        val config = repository.findById(id).orElse(null) ?: throw ConnectionNotFoundException(id)
        repository.delete(config)
        client.forgetConnection(id)
        log.info("AUDIT: GitHub connection {} ({}) deleted by {}", id, config.instanceHost, actor)
    }

    /** Enables or disables one connection; other connections are never touched. */
    @Transactional
    open fun setEnabled(id: Long, enabled: Boolean, actor: String): GithubAppConfig {
        val config = repository.findById(id).orElse(null) ?: throw ConnectionNotFoundException(id)
        val saved = repository.update(config.copy(isActive = enabled))
        log.info("AUDIT: GitHub connection {} {} by {}", id, if (enabled) "enabled" else "disabled", actor)
        return saved.toSafeResponse()
    }

    /**
     * Credential and permission check: signs an App JWT, lists the installations and reports their
     * granted and missing permissions. Not transactional: it makes HTTP calls.
     */
    open fun test(id: Long, actor: String): TestResult {
        val config = findConfig(id)
        return try {
            hostPolicy.validate(config.effectiveApiBaseUrl())
            val installations = client.testConnection(config)
            log.info("AUDIT: GitHub connection {} tested by {}: {} installation(s)", id, actor, installations.size)
            TestResult(success = true, message = describe(config, installations), installations = installations)
        } catch (e: IllegalArgumentException) {
            TestResult(success = false, message = e.message ?: "API base URL rejected")
        } catch (e: GithubAppClientService.GithubApiException) {
            TestResult(success = false, message = e.message ?: "Connection test failed")
        }
    }

    @Transactional(readOnly = true)
    open fun findConfig(id: Long): GithubAppConfig =
        repository.findById(id).orElse(null) ?: throw ConnectionNotFoundException(id)

    private fun describe(config: GithubAppConfig, installations: List<GithubAppClientService.InstallationReport>): String {
        val imported = installations.count { it.imported }
        val lacking = installations.count { it.permissionsMissing.isNotEmpty() }
        return "OK — App ${config.appId} on ${config.instanceHost}: ${installations.size} installation(s), " +
            "$imported imported" + if (lacking > 0) ", $lacking missing required permissions" else ""
    }

    private fun validate(candidate: GithubAppConfig, existingId: Long?) {
        val errors = candidate.validate() + hostErrors(candidate) + duplicateErrors(candidate, existingId)
        if (errors.isNotEmpty()) throw InvalidConnectionException(errors.joinToString("; "))
    }

    /** Host allowlist / address check; only runs for a syntactically valid https URL so the user sees one error. */
    private fun hostErrors(config: GithubAppConfig): List<String> {
        val raw = config.apiBaseUrl
        if (!raw.isNullOrBlank() && !raw.trim().startsWith("https://", ignoreCase = true)) return emptyList()
        return try {
            hostPolicy.validate(config.effectiveApiBaseUrl())
            emptyList()
        } catch (e: IllegalArgumentException) {
            log.warn("GitHub API base URL rejected: {}", e.message)
            listOf(e.message ?: "API base URL rejected")
        }
    }

    private fun duplicateErrors(config: GithubAppConfig, existingId: Long?): List<String> {
        if (config.appId.isBlank() || config.instanceHost.isBlank()) return emptyList()
        val other = repository.findByInstanceHostAndAppId(config.instanceHost, config.appId).orElse(null)
        return if (other != null && other.id != existingId) {
            listOf("A connection for App ${config.appId} on ${config.instanceHost} already exists")
        } else emptyList()
    }

    private fun instanceHostOf(apiBaseUrl: String?): String {
        val base = apiBaseUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotBlank() } ?: GithubAppConfig.PUBLIC_API_BASE_URL
        return try {
            GithubInstances.hostFor(base)
        } catch (e: Exception) {
            ""
        }
    }

    /** Lower-cased, trimmed, de-duplicated comma list; blank clears the filter. */
    private fun normalizeOrganizations(value: String?): String? =
        value?.split(',')?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }?.distinct()
            ?.takeIf { it.isNotEmpty() }?.joinToString(",")

    private fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotBlank() }
}
