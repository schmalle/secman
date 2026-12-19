package com.secman.mcp.tools

import com.secman.domain.McpOperation
import com.secman.dto.mcp.McpExecutionContext
import com.secman.service.GithubRepositoryFilter
import com.secman.service.GithubRepositoryQueryService
import io.micronaut.data.model.Pageable
import jakarta.inject.Singleton

/**
 * Read tools for the GitHub repository inventory. Roles match `GET /api/github/repositories`:
 * ADMIN, VULN or SECCHAMPION via User Delegation.
 */
private const val READ_MESSAGE = "ADMIN, VULN, or SECCHAMPION role required to read GitHub repositories"

private fun readGuard(context: McpExecutionContext): McpToolResult.Error? =
    requireDelegation(context)
        ?: requireAnyRole(context, "VULN", "SECCHAMPION", code = "ADMIN_REQUIRED", message = READ_MESSAGE)

/** Paged, filtered inventory of imported repositories; same filters and caps as the REST list. */
@Singleton
class ListGithubRepositoriesTool(private val queries: GithubRepositoryQueryService) : McpTool {
    override val name = "list_github_repositories"
    override val description = "List imported GitHub repositories with open Dependabot alert counts (critical, high, medium, low), alerts status and instance. Filters: instance, status, unowned, minSeverity, q (ADMIN, VULN or SECCHAMPION, requires User Delegation)"
    override val operation = McpOperation.READ
    override val inputSchema = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "instance" to mapOf("type" to "string", "description" to "GitHub instance web host, e.g. github.com or ghe.corp.example"),
            "status" to mapOf("type" to "string", "description" to "Alerts status: OK, DISABLED, FORBIDDEN, ERROR or UNKNOWN"),
            "unowned" to mapOf("type" to "boolean", "description" to "Only repositories without a notification email"),
            "minSeverity" to mapOf("type" to "string", "description" to "critical, high, medium or low: repositories with at least one open alert of that severity or worse"),
            "q" to mapOf("type" to "string", "description" to "Search full name, owner and owner email"),
            "includeRemoved" to mapOf("type" to "boolean", "description" to "Include repositories no longer listed by GitHub (default false)"),
            "page" to mapOf("type" to "number", "description" to "Zero-based page (default 0)"),
            "size" to mapOf("type" to "number", "description" to "Page size, 1-200 (default 50)")
        ),
        "required" to emptyList<String>()
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        readGuard(context)?.let { return it }
        val page = (arguments["page"] as? Number)?.toInt()?.coerceAtLeast(0) ?: 0
        val size = (arguments["size"] as? Number)?.toInt() ?: GithubRepositoryQueryService.DEFAULT_PAGE_SIZE
        val filter = GithubRepositoryFilter(
            instance = arguments["instance"] as? String,
            status = arguments["status"] as? String,
            unowned = arguments["unowned"] as? Boolean ?: false,
            minSeverity = arguments["minSeverity"] as? String,
            search = arguments["q"] as? String,
            includeRemoved = arguments["includeRemoved"] as? Boolean ?: false
        )
        return try {
            val result = queries.search(filter, Pageable.from(page, size.coerceIn(1, GithubRepositoryQueryService.MAX_PAGE_SIZE)))
            McpToolResult.success(
                mapOf(
                    "repositories" to result.content,
                    "page" to result.pageNumber,
                    "size" to result.size,
                    "totalElements" to result.totalSize,
                    "totalPages" to result.totalPages
                )
            )
        } catch (e: GithubRepositoryQueryService.InvalidFilterException) {
            McpToolResult.error("VALIDATION_ERROR", e.message ?: "Invalid filter")
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to list GitHub repositories")
        }
    }
}

/** One repository with counts, alerts status and connection. */
@Singleton
class GetGithubRepositoryTool(private val queries: GithubRepositoryQueryService) : McpTool {
    override val name = "get_github_repository"
    override val description = "Get one imported GitHub repository (counts, alerts status, owner email, connection, last import) (ADMIN, VULN or SECCHAMPION, requires User Delegation)"
    override val operation = McpOperation.READ
    override val inputSchema = mapOf(
        "type" to "object",
        "properties" to mapOf("id" to mapOf("type" to "number", "description" to "Repository id (secman id, not GitHub's)")),
        "required" to listOf("id")
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        readGuard(context)?.let { return it }
        val id = (arguments["id"] as? Number)?.toLong()
            ?: return McpToolResult.error("VALIDATION_ERROR", "id is required and must be a number")
        return try {
            queries.get(id)?.let { McpToolResult.success(it) } ?: McpToolResult.error("NOT_FOUND", "Repository not found")
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to read the GitHub repository")
        }
    }
}

/** Open Dependabot alerts of one repository, optionally one severity. */
@Singleton
class ListGithubRepoAlertsTool(private val queries: GithubRepositoryQueryService) : McpTool {
    override val name = "list_github_repo_alerts"
    override val description = "List the open Dependabot alerts of one imported GitHub repository, optionally one severity (ADMIN, VULN or SECCHAMPION, requires User Delegation)"
    override val operation = McpOperation.READ
    override val inputSchema = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "repositoryId" to mapOf("type" to "number", "description" to "Repository id (secman id)"),
            "severity" to mapOf("type" to "string", "description" to "critical, high, medium or low")
        ),
        "required" to listOf("repositoryId")
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        readGuard(context)?.let { return it }
        val id = (arguments["repositoryId"] as? Number)?.toLong()
            ?: return McpToolResult.error("VALIDATION_ERROR", "repositoryId is required and must be a number")
        return try {
            val alerts = queries.alertsOf(id, arguments["severity"] as? String)
                ?: return McpToolResult.error("NOT_FOUND", "Repository not found")
            McpToolResult.success(mapOf("alerts" to alerts, "count" to alerts.size))
        } catch (e: GithubRepositoryQueryService.InvalidFilterException) {
            McpToolResult.error("VALIDATION_ERROR", e.message ?: "Invalid filter")
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to list the repository alerts")
        }
    }
}

/** Dashboard totals per GitHub instance and severity. */
@Singleton
class GetGithubSummaryTool(private val queries: GithubRepositoryQueryService) : McpTool {
    override val name = "get_github_summary"
    override val description = "Totals of open Dependabot alerts per GitHub instance and severity, plus unowned and not-OK repository counts (ADMIN, VULN or SECCHAMPION, requires User Delegation)"
    override val operation = McpOperation.READ
    override val inputSchema = mapOf("type" to "object", "properties" to emptyMap<String, Any>(), "required" to emptyList<String>())

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        readGuard(context)?.let { return it }
        return try {
            McpToolResult.success(queries.summary())
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to compute the GitHub summary")
        }
    }
}
