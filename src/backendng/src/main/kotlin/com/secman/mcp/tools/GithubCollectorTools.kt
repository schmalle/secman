package com.secman.mcp.tools

import com.secman.domain.McpOperation
import com.secman.domain.McpPermission
import com.secman.dto.mcp.McpExecutionContext
import com.secman.repository.UserRepository
import com.secman.service.GithubCollectorService
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton

/**
 * MCP twins of the Dependabot collector endpoints (`POST /api/integrations/v1/dependabot-snapshots` and
 * `GET /api/integrations/v1/dependabot-collectors`). The submit tool shares the REST service, so it has the same
 * validation, the same 5 MiB limit and the same authorization: the delegated user must hold ADMIN **and** be the
 * scanner's assigned service user. Neither tool returns evidence, e-mail addresses or a secret.
 */
@Singleton
class SubmitGithubDependabotSnapshotTool(
    private val service: GithubCollectorService,
    private val users: UserRepository
) : McpTool {
    override val name = "submit_github_dependabot_snapshot"
    override val description = "Submit one page of a Dependabot edge-collector run (contract dependabot-snapshot-v1: scannerId, instance, collectedAt, complete, repositories with counts, alerts and raw ownerEvidence). Idempotent per scanner, instance, collectedAt and repository; at most 500 repositories and 5 MiB; only the last page of a full run sets complete=true, which marks repositories this collector no longer reports as removed. ADMIN who is the scanner's assigned service user (requires User Delegation)"
    override val operation = McpOperation.WRITE
    override val inputSchema: Map<String, Any> = mapOf(
        "type" to "object",
        "required" to listOf("schemaVersion", "scannerId", "instance", "collectedAt", "complete", "repositories"),
        "properties" to mapOf(
            "schemaVersion" to mapOf("type" to "integer", "enum" to listOf(1)),
            "scannerId" to mapOf("type" to "integer", "description" to "Registered DEPENDABOT_COLLECTOR scanner"),
            "instance" to mapOf("type" to "string", "description" to "Web host of the GitHub instance the scanner is bound to"),
            "collectedAt" to mapOf("type" to "string", "format" to "date-time", "description" to "Shared by every page of one run"),
            "complete" to mapOf("type" to "boolean", "description" to "true only on the last page of a full, uninterrupted run"),
            "repositories" to mapOf("type" to "array", "maxItems" to 500, "items" to mapOf("type" to "object"))
        )
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        requireDelegation(context)?.let { return it }
        requireAnyUserRole(context, "ADMIN", code = "ADMIN_REQUIRED", message = "ADMIN role required to submit a Dependabot snapshot")?.let { return it }
        if (!context.hasPermission(McpPermission.INTEGRATIONS_WRITE)) return McpToolResult.error("FORBIDDEN", "Integration write permission required")
        val user = users.findById(context.delegatedUserId!!).orElse(null) ?: return McpToolResult.error("FORBIDDEN", "Delegated user unavailable")
        return try {
            val auth = Authentication.build(user.username, user.roles.map { it.name }, mapOf("userId" to user.id!!, "email" to user.email))
            McpToolResult.success(service.submit(service.parse(arguments), auth))
        } catch (e: HttpStatusException) {
            McpToolResult.error(e.status.name, e.message ?: "Snapshot rejected")
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to store the snapshot")
        }
    }
}

/** Registered collectors with instance, last submission and last run status. */
@Singleton
class ListGithubCollectorsTool(private val service: GithubCollectorService) : McpTool {
    override val name = "list_github_collectors"
    override val description = "List the registered Dependabot edge collectors: scanner, bound GitHub instance, enabled, last submission and collectedAt, last run status and repositories, active repositories written (ADMIN only, requires User Delegation)"
    override val operation = McpOperation.READ
    override val inputSchema = mapOf("type" to "object", "properties" to emptyMap<String, Any>(), "required" to emptyList<String>())

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        requireDelegation(context)?.let { return it }
        requireAnyRole(context, "ADMIN", code = "ADMIN_REQUIRED", message = "ADMIN role required to list collectors")?.let { return it }
        return try {
            McpToolResult.success(mapOf("collectors" to service.collectors()))
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to list the collectors")
        }
    }
}
