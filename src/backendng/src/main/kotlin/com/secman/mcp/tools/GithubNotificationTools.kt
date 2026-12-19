package com.secman.mcp.tools

import com.secman.domain.McpOperation
import com.secman.dto.mcp.McpExecutionContext
import com.secman.service.GithubNotificationService
import com.secman.service.GithubRepoAlertExceptionService
import com.secman.service.NotificationRequest
import jakarta.inject.Singleton
import java.time.Instant
import java.time.format.DateTimeParseException

/*
 * MCP mirror of the manual GitHub notification endpoints (design 7.2, R16/R17, R26 to R28). Roles equal the
 * REST roles and every tool needs User Delegation. API-key permissions: preview and reads VULNERABILITIES_READ,
 * the send NOTIFICATIONS_SEND, exception writes INTEGRATIONS_WRITE (McpToolPermissions).
 */

private fun readerGuard(context: McpExecutionContext, action: String): McpToolResult.Error? =
    requireDelegation(context) ?: requireAnyRole(
        context, "VULN", "SECCHAMPION", code = "ADMIN_REQUIRED",
        message = "ADMIN, VULN, or SECCHAMPION role required to $action"
    )

private fun senderGuard(context: McpExecutionContext): McpToolResult.Error? =
    requireDelegation(context) ?: requireAnyRole(
        context, "SECCHAMPION", code = "ADMIN_REQUIRED",
        message = "ADMIN or SECCHAMPION role required to send GitHub notifications"
    )

private fun exceptionWriterGuard(context: McpExecutionContext, action: String): McpToolResult.Error? =
    requireDelegation(context) ?: requireAnyRole(context, "VULN", code = "ADMIN_REQUIRED", message = "ADMIN or VULN role required to $action")

private fun actor(context: McpExecutionContext): String = context.delegatedUserEmail ?: "mcp"

private fun objectSchema(properties: Map<String, Any>, required: List<String> = emptyList()) =
    mapOf("type" to "object", "properties" to properties, "required" to required)

private val NOTIFY_PROPERTIES: Map<String, Any> = mapOf(
    "policy" to mapOf("type" to "string", "enum" to listOf("digest", "non-decrease", "new-critical"), "description" to "Which notification: digest (open alerts), non-decrease (30-day rule) or new-critical"),
    "minSeverity" to mapOf("type" to "string", "enum" to listOf("critical", "high", "medium"), "description" to "Lowest severity of a digest (default high); low is never notified"),
    "allowedDomains" to mapOf("type" to "array", "items" to mapOf("type" to "string"), "description" to "Exact recipient domains (subdomains are not implied); omit for no restriction, an empty list allows nothing. Also limited by the server ceiling"),
    "onlyRepositoryId" to mapOf("type" to "number", "description" to "Restrict the run to one repository (secman id)")
)

private fun notificationRequest(arguments: Map<String, Any>, includeSend: Boolean): NotificationRequest {
    val domains = (arguments["allowedDomains"] as? List<*>)?.map { it?.toString() ?: "" }
    return NotificationRequest(
        policy = arguments["policy"]?.toString() ?: "",
        minSeverity = arguments["minSeverity"]?.toString(),
        allowedDomains = domains,
        onlyRepositoryId = (arguments["onlyRepositoryId"] as? Number)?.toLong(),
        retryFailed = includeSend && arguments["retryFailed"] as? Boolean ?: false,
        force = includeSend && arguments["force"] as? Boolean ?: false
    )
}

/** What a send would mail, with the oversight mail and the domains the filter rejected; writes nothing. */
@Singleton
class PreviewGithubRepoNotificationsTool(private val notifications: GithubNotificationService) : McpTool {
    override val name = "preview_github_repo_notifications"
    override val description = "Preview the owner and oversight mails a GitHub notification would send (policy digest, non-decrease or new-critical); identical selection to the send, nothing is written (ADMIN, VULN or SECCHAMPION, requires User Delegation)"
    override val operation = McpOperation.READ
    override val inputSchema = objectSchema(NOTIFY_PROPERTIES, listOf("policy"))

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        readerGuard(context, "preview GitHub notifications")?.let { return it }
        return try {
            McpToolResult.success(notifications.preview(notificationRequest(arguments, includeSend = false), actor(context)))
        } catch (e: IllegalArgumentException) {
            McpToolResult.error("VALIDATION_ERROR", e.message ?: "Invalid request")
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to preview the notification")
        }
    }
}

/** Sends the notification and its oversight mail through the outbox; needs `confirm: true`. */
@Singleton
class SendGithubRepoNotificationsTool(private val notifications: GithubNotificationService) : McpTool {
    override val name = "send_github_repo_notifications"
    override val description = "Send GitHub repository owner notifications (policy digest, non-decrease or new-critical) plus the oversight mail to every enabled ADMIN and SECCHAMPION; an identical second send in the same period sends nothing; retryFailed resends failed mails of the current period. Preview first. Requires confirm: true (ADMIN or SECCHAMPION, requires User Delegation)"
    override val operation = McpOperation.WRITE
    override val inputSchema = objectSchema(
        NOTIFY_PROPERTIES + mapOf(
            "retryFailed" to mapOf("type" to "boolean", "description" to "Resend the failed mails of the current period instead of planning new ones (at most 5 attempts each)"),
            "force" to mapOf("type" to "boolean", "description" to "non-decrease only: mail every owner with open high/critical alerts regardless of the trend"),
            "confirm" to mapOf("type" to "boolean", "description" to "Must be true; sending mails is not undoable")
        ),
        listOf("policy", "confirm")
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        senderGuard(context)?.let { return it }
        if (arguments["confirm"] != true) {
            return McpToolResult.error("CONFIRMATION_REQUIRED", "Set confirm: true to send; use preview_github_repo_notifications first")
        }
        return try {
            McpToolResult.success(notifications.send(notificationRequest(arguments, includeSend = true), actor(context)))
        } catch (e: IllegalArgumentException) {
            McpToolResult.error("VALIDATION_ERROR", e.message ?: "Invalid request")
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to send the notification")
        }
    }
}

/** The outbox log, newest first. */
@Singleton
class ListGithubRepoNotificationsTool(private val notifications: GithubNotificationService) : McpTool {
    override val name = "list_github_repo_notifications"
    override val description = "List the outbox of GitHub owner notifications (status, attempts, recipient, policy, period), newest first (ADMIN, VULN or SECCHAMPION, requires User Delegation)"
    override val operation = McpOperation.READ
    override val inputSchema = objectSchema(
        mapOf(
            "policy" to mapOf("type" to "string", "description" to "digest, non-decrease or new-critical"),
            "status" to mapOf("type" to "string", "description" to "PENDING, SENT, FAILED or REJECTED_DOMAIN"),
            "page" to mapOf("type" to "number", "description" to "Page number from 0 (default 0)"),
            "size" to mapOf("type" to "number", "description" to "Page size 1-200 (default 50)")
        )
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        readerGuard(context, "read the GitHub notification log")?.let { return it }
        return try {
            val page = notifications.list(
                arguments["policy"]?.toString(), arguments["status"]?.toString(),
                (arguments["page"] as? Number)?.toInt() ?: 0, (arguments["size"] as? Number)?.toInt() ?: 50
            )
            McpToolResult.success(page)
        } catch (e: IllegalArgumentException) {
            McpToolResult.error("VALIDATION_ERROR", e.message ?: "Invalid request")
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to list the notification log")
        }
    }
}

/** Alert exceptions: repositories that receive no notification while one is active. */
@Singleton
class ListGithubRepoAlertExceptionsTool(private val exceptions: GithubRepoAlertExceptionService) : McpTool {
    override val name = "list_github_repo_alert_exceptions"
    override val description = "List the alert exceptions of GitHub repositories; a repository with an active exception receives no notification (ADMIN, VULN or SECCHAMPION, requires User Delegation)"
    override val operation = McpOperation.READ
    override val inputSchema = objectSchema(
        mapOf(
            "repositoryId" to mapOf("type" to "number", "description" to "Only the exceptions of this repository (secman id)"),
            "page" to mapOf("type" to "number", "description" to "Page number from 0 (default 0)"),
            "size" to mapOf("type" to "number", "description" to "Page size 1-200 (default 50)")
        )
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        readerGuard(context, "read GitHub alert exceptions")?.let { return it }
        return try {
            val rows = exceptions.list((arguments["repositoryId"] as? Number)?.toLong(), (arguments["page"] as? Number)?.toInt() ?: 0, (arguments["size"] as? Number)?.toInt() ?: 50)
            McpToolResult.success(mapOf("exceptions" to rows, "count" to rows.size))
        } catch (e: IllegalArgumentException) {
            McpToolResult.error("VALIDATION_ERROR", e.message ?: "Invalid request")
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to list the alert exceptions")
        }
    }
}

/** Creates an alert exception (ADMIN or VULN). */
@Singleton
class CreateGithubRepoAlertExceptionTool(private val exceptions: GithubRepoAlertExceptionService) : McpTool {
    override val name = "create_github_repo_alert_exception"
    override val description = "Exempt a GitHub repository from owner notifications, optionally until expirationDate (ADMIN or VULN, requires User Delegation)"
    override val operation = McpOperation.WRITE
    override val inputSchema = objectSchema(
        mapOf(
            "repositoryId" to mapOf("type" to "number", "description" to "Repository id (secman id)"),
            "reason" to mapOf("type" to "string", "description" to "Why the repository is exempt (at most 1024 characters)"),
            "expirationDate" to mapOf("type" to "string", "description" to "ISO-8601 instant in the future; omit for no expiry")
        ),
        listOf("repositoryId", "reason")
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        exceptionWriterGuard(context, "create GitHub alert exceptions")?.let { return it }
        val id = (arguments["repositoryId"] as? Number)?.toLong() ?: return McpToolResult.error("VALIDATION_ERROR", "repositoryId is required and must be a number")
        val expiry = try {
            arguments["expirationDate"]?.toString()?.let(Instant::parse)
        } catch (e: DateTimeParseException) {
            return McpToolResult.error("VALIDATION_ERROR", "expirationDate must be an ISO-8601 instant, e.g. 2027-01-31T00:00:00Z")
        }
        return try {
            exceptions.create(id, arguments["reason"]?.toString() ?: "", expiry, actor(context))?.let { McpToolResult.success(it) }
                ?: McpToolResult.error("NOT_FOUND", "Repository not found")
        } catch (e: IllegalArgumentException) {
            McpToolResult.error("VALIDATION_ERROR", e.message ?: "Invalid request")
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to create the alert exception")
        }
    }
}

/** Removes an alert exception (ADMIN or VULN). */
@Singleton
class DeleteGithubRepoAlertExceptionTool(private val exceptions: GithubRepoAlertExceptionService) : McpTool {
    override val name = "delete_github_repo_alert_exception"
    override val description = "Remove a GitHub alert exception so the repository is notified again (ADMIN or VULN, requires User Delegation)"
    override val operation = McpOperation.DELETE
    override val inputSchema = objectSchema(mapOf("id" to mapOf("type" to "number", "description" to "Exception id from list_github_repo_alert_exceptions")), listOf("id"))

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        exceptionWriterGuard(context, "delete GitHub alert exceptions")?.let { return it }
        val id = (arguments["id"] as? Number)?.toLong() ?: return McpToolResult.error("VALIDATION_ERROR", "id is required and must be a number")
        return try {
            if (exceptions.delete(id, actor(context))) McpToolResult.success(mapOf("deleted" to true, "id" to id))
            else McpToolResult.error("NOT_FOUND", "Exception not found")
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to delete the alert exception")
        }
    }
}
