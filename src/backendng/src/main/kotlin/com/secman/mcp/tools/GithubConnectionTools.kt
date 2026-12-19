package com.secman.mcp.tools

import com.secman.domain.GithubAppConfig
import com.secman.domain.McpOperation
import com.secman.dto.mcp.McpExecutionContext
import com.secman.service.GithubConnectionService
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory

/**
 * MCP tools for GitHub App connections (ADMIN only, like `/api/github-config`). None of them accepts or
 * returns a secret: the private key and the webhook secret are set through the admin UI or REST only,
 * so they never pass through an AI client's context or logs (OWASP A02). Connections are returned as
 * [connectionView]: the stored secrets are reported as "configured" booleans, never as values.
 */
internal fun connectionView(config: GithubAppConfig): Map<String, Any?> = mapOf(
    "id" to config.id,
    "displayName" to config.label(),
    "appId" to config.appId,
    "instanceHost" to config.instanceHost,
    "apiBaseUrl" to config.effectiveApiBaseUrl(),
    "installationId" to config.installationId,
    "organization" to config.organization,
    "allowedOrganizations" to config.allowedOrganizationSet().sorted(),
    "enabled" to config.isActive,
    "ownerDiscoveryEnabled" to config.ownerDiscoveryEnabled,
    "privateKeyConfigured" to config.privateKeyPem.isNotBlank(),
    "webhookSecretConfigured" to !config.webhookSecret.isNullOrBlank(),
    "createdAt" to config.createdAt?.toString(),
    "updatedAt" to config.updatedAt?.toString()
)

private const val ADMIN_MESSAGE = "ADMIN role required to manage GitHub App connections"

/** Gate shared by the connection tools: delegation plus ADMIN (an admin API key also passes). */
private fun connectionGuard(context: McpExecutionContext): McpToolResult.Error? =
    requireDelegation(context) ?: requireAnyRole(context, code = "ADMIN_REQUIRED", message = ADMIN_MESSAGE)

private fun idOf(arguments: Map<String, Any>): Long? = (arguments["id"] as? Number)?.toLong()

private val idSchema = mapOf("id" to mapOf("type" to "number", "description" to "Connection ID"))

private fun mapFailure(e: Exception, what: String): McpToolResult = when (e) {
    is GithubConnectionService.ConnectionNotFoundException -> McpToolResult.error("NOT_FOUND", e.message ?: "GitHub connection not found")
    is GithubConnectionService.InvalidConnectionException -> McpToolResult.error("VALIDATION_ERROR", e.message ?: "Invalid request")
    else -> McpToolResult.error("EXECUTION_ERROR", "Failed to $what")
}

/** Lists every connection (enabled or not) so an operator can see which GitHub instances are imported. */
@Singleton
class ListGithubConnectionsTool(private val connections: GithubConnectionService) : McpTool {
    override val name = "list_github_connections"
    override val description = "List the GitHub App connections (one App on one GitHub instance each; several can be enabled). Secrets are never returned (ADMIN only, requires User Delegation)"
    override val operation = McpOperation.READ
    override val inputSchema = mapOf("type" to "object", "properties" to emptyMap<String, Any>(), "required" to emptyList<String>())

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        connectionGuard(context)?.let { return it }
        return try {
            val all = connections.list().map(::connectionView)
            McpToolResult.success(mapOf("connections" to all, "count" to all.size))
        } catch (e: Exception) {
            mapFailure(e, "list GitHub connections")
        }
    }
}

/** Reads one connection by id, e.g. before changing its filters. */
@Singleton
class GetGithubConnectionTool(private val connections: GithubConnectionService) : McpTool {
    override val name = "get_github_connection"
    override val description = "Get one GitHub App connection by id. Secrets are never returned (ADMIN only, requires User Delegation)"
    override val operation = McpOperation.READ
    override val inputSchema = mapOf("type" to "object", "properties" to idSchema, "required" to listOf("id"))

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        connectionGuard(context)?.let { return it }
        val id = idOf(arguments) ?: return McpToolResult.error("VALIDATION_ERROR", "id is required and must be a number")
        return try {
            McpToolResult.success(connectionView(connections.get(id)))
        } catch (e: Exception) {
            mapFailure(e, "read the GitHub connection")
        }
    }
}

/**
 * Updates the non-secret fields of a connection. The private key, the webhook secret and the App ID
 * are not arguments: sending one is refused instead of being ignored, so a client cannot believe a
 * secret was rotated through MCP.
 */
@Singleton
class UpdateGithubConnectionTool(private val connections: GithubConnectionService) : McpTool {
    private val log = LoggerFactory.getLogger(UpdateGithubConnectionTool::class.java)

    override val name = "update_github_connection"
    override val description = "Update non-secret fields of a GitHub App connection (display name, API base URL, allowed organizations, installation ID, organization, owner discovery). The private key and webhook secret can only be set in the admin UI (ADMIN only, requires User Delegation)"
    override val operation = McpOperation.WRITE
    override val inputSchema = mapOf(
        "type" to "object",
        "properties" to idSchema + mapOf(
            "displayName" to mapOf("type" to "string", "description" to "Label shown in the UI; blank clears it"),
            "apiBaseUrl" to mapOf("type" to "string", "description" to "REST API root, e.g. https://api.github.com or https://ghe.corp.example/api/v3; blank = public GitHub"),
            "allowedOrganizations" to mapOf("type" to "string", "description" to "Comma-separated organization/account logins to import; blank = every installation"),
            "installationId" to mapOf("type" to "string", "description" to "Pin one installation; blank clears the pin"),
            "organization" to mapOf("type" to "string", "description" to "Pin the installation of one organization; blank clears the pin"),
            "ownerDiscoveryEnabled" to mapOf("type" to "boolean", "description" to "Run owner resolution for this connection")
        ),
        "required" to listOf("id"),
        "additionalProperties" to false
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        connectionGuard(context)?.let { return it }
        val forbidden = arguments.keys.filter { it.lowercase() in SECRET_ARGUMENTS }
        if (forbidden.isNotEmpty()) {
            return McpToolResult.error(
                "VALIDATION_ERROR",
                "Secrets cannot be set over MCP; use the admin UI for: ${forbidden.joinToString()}"
            )
        }
        val unknown = arguments.keys - ALLOWED_ARGUMENTS
        if (unknown.isNotEmpty()) {
            return McpToolResult.error("VALIDATION_ERROR", "Unsupported argument(s): ${unknown.joinToString()}")
        }
        val id = idOf(arguments) ?: return McpToolResult.error("VALIDATION_ERROR", "id is required and must be a number")
        return try {
            val updated = connections.update(
                id,
                GithubConnectionService.ConnectionUpdate(
                    displayName = arguments["displayName"] as? String,
                    apiBaseUrl = arguments["apiBaseUrl"] as? String,
                    allowedOrganizations = arguments["allowedOrganizations"] as? String,
                    installationId = arguments["installationId"] as? String,
                    organization = arguments["organization"] as? String,
                    ownerDiscoveryEnabled = arguments["ownerDiscoveryEnabled"] as? Boolean
                ),
                context.delegatedUserEmail ?: "mcp"
            )
            McpToolResult.success(mapOf("connection" to connectionView(updated), "message" to "GitHub connection $id updated"))
        } catch (e: Exception) {
            log.debug("update_github_connection failed: {}", e.javaClass.simpleName)
            mapFailure(e, "update the GitHub connection")
        }
    }

    private companion object {
        val SECRET_ARGUMENTS = setOf("privatekey", "privatekeypem", "private_key", "private_key_pem", "webhooksecret", "webhook_secret", "secret", "token")
        val ALLOWED_ARGUMENTS = setOf("id", "displayName", "apiBaseUrl", "allowedOrganizations", "installationId", "organization", "ownerDiscoveryEnabled")
    }
}

/** Deletes a connection; guarded by `confirm: true` because the stored key is gone afterwards. */
@Singleton
class DeleteGithubConnectionTool(private val connections: GithubConnectionService) : McpTool {
    override val name = "delete_github_connection"
    override val description = "Delete a GitHub App connection. Its imported repositories stay but lose the link. Requires confirm: true (ADMIN only, requires User Delegation)"
    override val operation = McpOperation.DELETE
    override val inputSchema = mapOf(
        "type" to "object",
        "properties" to idSchema + mapOf("confirm" to mapOf("type" to "boolean", "description" to "Must be true")),
        "required" to listOf("id", "confirm")
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        connectionGuard(context)?.let { return it }
        val id = idOf(arguments) ?: return McpToolResult.error("VALIDATION_ERROR", "id is required and must be a number")
        if (arguments["confirm"] != true) {
            return McpToolResult.error("CONFIRMATION_REQUIRED", "Deleting a connection needs confirm: true")
        }
        return try {
            connections.delete(id, context.delegatedUserEmail ?: "mcp")
            McpToolResult.success(mapOf("message" to "GitHub connection $id deleted"))
        } catch (e: Exception) {
            mapFailure(e, "delete the GitHub connection")
        }
    }
}

/** Switches a connection on or off without touching its credentials. */
@Singleton
class SetGithubConnectionEnabledTool(private val connections: GithubConnectionService) : McpTool {
    override val name = "set_github_connection_enabled"
    override val description = "Enable or disable a GitHub App connection; only enabled connections take part in the import (ADMIN only, requires User Delegation)"
    override val operation = McpOperation.WRITE
    override val inputSchema = mapOf(
        "type" to "object",
        "properties" to idSchema + mapOf("enabled" to mapOf("type" to "boolean", "description" to "true to enable, false to disable")),
        "required" to listOf("id", "enabled")
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        connectionGuard(context)?.let { return it }
        val id = idOf(arguments) ?: return McpToolResult.error("VALIDATION_ERROR", "id is required and must be a number")
        val enabled = arguments["enabled"] as? Boolean
            ?: return McpToolResult.error("VALIDATION_ERROR", "enabled is required and must be a boolean")
        return try {
            val updated = connections.setEnabled(id, enabled, context.delegatedUserEmail ?: "mcp")
            McpToolResult.success(mapOf("connection" to connectionView(updated)))
        } catch (e: Exception) {
            mapFailure(e, "change the GitHub connection")
        }
    }
}

/** Checks credentials and App permissions of a connection without importing anything. */
@Singleton
class TestGithubConnectionTool(private val connections: GithubConnectionService) : McpTool {
    override val name = "test_github_connection"
    override val description = "Test a GitHub App connection: lists its installations (account, type) with granted and missing App permissions. Required: Metadata and Dependabot alerts read; optional: Contents, Administration, Members (ADMIN only, requires User Delegation)"
    override val operation = McpOperation.READ
    override val inputSchema = mapOf("type" to "object", "properties" to idSchema, "required" to listOf("id"))

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        connectionGuard(context)?.let { return it }
        val id = idOf(arguments) ?: return McpToolResult.error("VALIDATION_ERROR", "id is required and must be a number")
        return try {
            val result = connections.test(id, context.delegatedUserEmail ?: "mcp")
            McpToolResult.success(
                mapOf("success" to result.success, "message" to result.message, "installations" to result.installations)
            )
        } catch (e: Exception) {
            mapFailure(e, "test the GitHub connection")
        }
    }
}
