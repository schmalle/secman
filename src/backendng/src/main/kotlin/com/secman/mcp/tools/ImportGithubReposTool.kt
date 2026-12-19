package com.secman.mcp.tools

import com.secman.domain.GithubImportTrigger
import com.secman.domain.McpOperation
import com.secman.dto.GithubImportRunDto
import com.secman.dto.mcp.McpExecutionContext
import com.secman.service.GithubImportCoordinator
import com.secman.service.GithubImportCoordinator.Start
import jakarta.inject.Inject
import jakarta.inject.Singleton
import kotlinx.coroutines.delay

/**
 * MCP tool that starts the GitHub import (all enabled connections) as a background run and returns
 * the run. With `wait: true` it polls until the run ends or `timeoutSeconds` (cap 900) passes. Mirrors
 * `POST /api/github/import/jobs` and the CLI command `import-github-repos`.
 *
 * Requires ADMIN or VULN role via User Delegation, matching the REST controller. A second trigger
 * while one runs answers `IMPORT_RUNNING` with the running run id.
 */
@Singleton
class ImportGithubReposTool(
    @Inject private val coordinator: GithubImportCoordinator
) : McpTool {

    override val name = "import_github_repos"
    override val description = "Start the GitHub import (repositories and open Dependabot alerts of every enabled connection) as a background run and return the run. Optional wait=true polls until it ends or timeoutSeconds (max 900). Answers IMPORT_RUNNING with the running run id when an import is already in progress (ADMIN or VULN only, requires User Delegation)"
    override val operation = McpOperation.WRITE

    override val inputSchema = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "wait" to mapOf("type" to "boolean", "description" to "Wait for the run to end (default false)"),
            "timeoutSeconds" to mapOf("type" to "number", "description" to "Longest wait in seconds, 1-$MAX_WAIT_SECONDS (default $DEFAULT_WAIT_SECONDS)")
        ),
        "required" to emptyList<String>()
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        requireDelegation(context)?.let { return it }

        requireAnyRole(
            context, "VULN",
            code = "ADMIN_REQUIRED",
            message = "ADMIN or VULN role required to import GitHub repositories"
        )?.let { return it }

        val wait = arguments["wait"] as? Boolean ?: false
        val timeout = ((arguments["timeoutSeconds"] as? Number)?.toLong() ?: DEFAULT_WAIT_SECONDS).coerceIn(1, MAX_WAIT_SECONDS)

        return try {
            when (val started = coordinator.startAsync(GithubImportTrigger.MCP, context.delegatedUserEmail)) {
                is Start.Busy -> McpToolResult.error(
                    "IMPORT_RUNNING",
                    "A GitHub import is already running" + (started.runningRunId?.let { " (run $it)" } ?: ""),
                    started.runningRunId?.let { mapOf("runningRunId" to it) } ?: emptyMap()
                )
                is Start.Started -> report(started.runId, wait, timeout)
            }
        } catch (e: IllegalStateException) {
            McpToolResult.error("NO_GITHUB_CONFIG", e.message ?: "No enabled GitHub App connection")
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to start the GitHub import")
        }
    }

    private suspend fun report(runId: Long, wait: Boolean, timeoutSeconds: Long): McpToolResult {
        var run = coordinator.getRun(runId)
        if (wait) {
            val deadline = System.currentTimeMillis() + timeoutSeconds * 1000
            while (run?.status == "RUNNING" && System.currentTimeMillis() < deadline) {
                delay(POLL_MILLIS)
                run = coordinator.getRun(runId)
            }
        }
        val timedOut = wait && run?.status == "RUNNING"
        return McpToolResult.success(
            mapOf(
                "success" to true,
                "runId" to runId,
                "run" to (run ?: mapOf("id" to runId, "status" to "RUNNING")),
                "timedOut" to timedOut,
                "message" to describe(runId, run, wait, timedOut)
            )
        )
    }

    private fun describe(runId: Long, run: GithubImportRunDto?, wait: Boolean, timedOut: Boolean): String = when {
        run == null || run.status == "RUNNING" ->
            if (timedOut) "Import run $runId is still running; read it with get_github_import_run" else "Import run $runId started"
        else -> "Import run $runId ${run.status.lowercase()}: ${run.reposSeen} repositories, " +
            "${run.reposFailed} failed, ${run.alertsOpen} open alerts" + if (run.rateLimited) ", rate limited" else ""
    }

    private companion object {
        const val DEFAULT_WAIT_SECONDS = 300L
        const val MAX_WAIT_SECONDS = 900L
        const val POLL_MILLIS = 2000L
    }
}
