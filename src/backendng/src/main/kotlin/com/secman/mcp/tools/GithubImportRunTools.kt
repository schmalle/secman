package com.secman.mcp.tools

import com.secman.domain.McpOperation
import com.secman.dto.mcp.McpExecutionContext
import com.secman.service.GithubImportCoordinator
import jakarta.inject.Singleton

/**
 * Read tools for the GitHub import history. Roles match `GET /api/github/import/runs`:
 * ADMIN, VULN or SECCHAMPION via User Delegation.
 */
private const val RUNS_READ_MESSAGE = "ADMIN, VULN, or SECCHAMPION role required to read GitHub import runs"

private fun runsGuard(context: McpExecutionContext): McpToolResult.Error? =
    requireDelegation(context)
        ?: requireAnyRole(context, "VULN", "SECCHAMPION", code = "ADMIN_REQUIRED", message = RUNS_READ_MESSAGE)

/** One import run: the given one, or the latest when `runId` is omitted. */
@Singleton
class GetGithubImportRunTool(private val coordinator: GithubImportCoordinator) : McpTool {
    override val name = "get_github_import_run"
    override val description = "Get one GitHub import run (status, trigger, counts, rate-limit flag, errors); the latest run when runId is omitted (ADMIN, VULN or SECCHAMPION, requires User Delegation)"
    override val operation = McpOperation.READ
    override val inputSchema = mapOf(
        "type" to "object",
        "properties" to mapOf("runId" to mapOf("type" to "number", "description" to "Import run id (default: the latest run)")),
        "required" to emptyList<String>()
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        runsGuard(context)?.let { return it }
        val runId = (arguments["runId"] as? Number)?.toLong()
        return try {
            val run = if (runId != null) coordinator.getRun(runId) else coordinator.latestRun()
            run?.let { McpToolResult.success(it) } ?: McpToolResult.error("NOT_FOUND", "Import run not found")
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to read the GitHub import run")
        }
    }
}

/** Paged run history, newest first. */
@Singleton
class ListGithubImportRunsTool(private val coordinator: GithubImportCoordinator) : McpTool {
    override val name = "list_github_import_runs"
    override val description = "List GitHub import runs, newest first (ADMIN, VULN or SECCHAMPION, requires User Delegation)"
    override val operation = McpOperation.READ
    override val inputSchema = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "page" to mapOf("type" to "number", "description" to "Zero-based page (default 0)"),
            "size" to mapOf("type" to "number", "description" to "Page size, 1-${GithubImportCoordinator.MAX_PAGE_SIZE} (default 20)")
        ),
        "required" to emptyList<String>()
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        runsGuard(context)?.let { return it }
        val page = (arguments["page"] as? Number)?.toInt()?.coerceAtLeast(0) ?: 0
        val size = (arguments["size"] as? Number)?.toInt() ?: 20
        return try {
            val result = coordinator.listRuns(page, size)
            McpToolResult.success(
                mapOf(
                    "runs" to result.content,
                    "page" to result.pageNumber,
                    "size" to result.size,
                    "totalElements" to result.totalSize,
                    "totalPages" to result.totalPages
                )
            )
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to list GitHub import runs")
        }
    }
}
