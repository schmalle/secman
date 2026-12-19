package com.secman.mcp.tools

import com.secman.domain.McpOperation
import com.secman.dto.mcp.McpExecutionContext
import com.secman.service.GithubConnectionService
import com.secman.service.GithubWebhookService
import jakarta.inject.Singleton

/**
 * MCP reads for the GitHub webhook queue (ADMIN only, like the two `GET /api/github/webhooks` routes). Neither tool
 * returns a secret or a payload: the webhook secret is reported as a "configured" boolean and a delivery
 * is routing facts only. The secret is set through the admin UI or REST, never over MCP (OWASP A02).
 */
private const val ADMIN_MESSAGE = "ADMIN role required to read GitHub webhook deliveries"

private fun webhookGuard(context: McpExecutionContext): McpToolResult.Error? =
    requireDelegation(context) ?: requireAnyRole(context, code = "ADMIN_REQUIRED", message = ADMIN_MESSAGE)

/** Paged deliveries, newest first. */
@Singleton
class ListGithubWebhookDeliveriesTool(private val webhooks: GithubWebhookService) : McpTool {
    override val name = "list_github_webhook_deliveries"
    override val description = "List received GitHub webhook deliveries, newest first (event, action, status QUEUED/PROCESSING/DONE/IGNORED/FAILED, repository, short detail; no payload, no secret) (ADMIN only, requires User Delegation)"
    override val operation = McpOperation.READ
    override val inputSchema = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "page" to mapOf("type" to "number", "description" to "Zero-based page (default 0)"),
            "size" to mapOf("type" to "number", "description" to "Page size, 1-${GithubWebhookService.MAX_PAGE_SIZE} (default 20)")
        ),
        "required" to emptyList<String>()
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        webhookGuard(context)?.let { return it }
        val page = (arguments["page"] as? Number)?.toInt()?.coerceAtLeast(0) ?: 0
        val size = (arguments["size"] as? Number)?.toInt() ?: 20
        return try {
            val result = webhooks.list(page, size)
            McpToolResult.success(
                mapOf(
                    "deliveries" to result.content,
                    "page" to result.pageNumber,
                    "size" to result.size,
                    "totalElements" to result.totalSize,
                    "totalPages" to result.totalPages
                )
            )
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to list GitHub webhook deliveries")
        }
    }
}

/** Whether webhooks are on, and per connection the endpoint path, whether a secret is set and the last delivery. */
@Singleton
class GetGithubWebhookStatusTool(private val webhooks: GithubWebhookService) : McpTool {
    override val name = "get_github_webhook_status"
    override val description = "Get the GitHub webhook status: whether the endpoint is enabled, the queue length, and per connection the endpoint path, whether a webhook secret is configured (boolean only) and the last delivery time and status (ADMIN only, requires User Delegation)"
    override val operation = McpOperation.READ
    override val inputSchema = mapOf(
        "type" to "object",
        "properties" to mapOf("connectionId" to mapOf("type" to "number", "description" to "Limit the report to one connection id (default: all)")),
        "required" to emptyList<String>()
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        webhookGuard(context)?.let { return it }
        val connectionId = (arguments["connectionId"] as? Number)?.toLong()
        return try {
            McpToolResult.success(webhooks.status(connectionId))
        } catch (e: GithubConnectionService.ConnectionNotFoundException) {
            McpToolResult.error("NOT_FOUND", "GitHub connection not found")
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to read the GitHub webhook status")
        }
    }
}
