package com.secman.controller

import com.secman.domain.GithubImportTrigger
import com.secman.service.GithubImportCoordinator
import com.secman.service.GithubImportCoordinator.Start
import com.secman.service.GithubImportCoordinator.SyncOutcome
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.QueryValue
import io.micronaut.core.annotation.Nullable
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.rules.SecurityRule
import io.micronaut.serde.annotation.Serdeable
import org.slf4j.LoggerFactory

/**
 * GitHub import triggers and run history. Every trigger shares one cross-instance lease: while an
 * import runs, a second trigger gets 409 with the id of the running run.
 *
 * - `POST /api/github/import` synchronous, kept for older CLIs (ADMIN/VULN); same response as before.
 * - `POST /api/github/import/jobs` starts the import in the background: 202 `{runId}` (ADMIN/VULN).
 * - `GET /api/github/import/runs[/{id}]` run history (ADMIN/VULN/SECCHAMPION).
 */
@Controller("/api/github/import")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
open class GithubImportController(
    private val coordinator: GithubImportCoordinator
) {
    private val log = LoggerFactory.getLogger(GithubImportController::class.java)

    /** Client-safe error body; details stay in the server log. */
    @Serdeable
    data class ErrorResponse(val error: String)

    /** Body of the 202: the run to poll. */
    @Serdeable
    data class StartedResponse(val runId: Long, val status: String = "RUNNING")

    /** Body of the 409: the run that holds the import lease. */
    @Serdeable
    data class BusyResponse(val error: String, val runningRunId: Long?)

    /** Runs the import to the end inside the request, for CLIs older than the jobs endpoint. */
    @Post
    @Secured("ADMIN", "VULN")
    open fun importRepositories(authentication: Authentication): HttpResponse<*> {
        log.info("GitHub repo import triggered by {}", authentication.name)
        return try {
            when (val outcome = coordinator.runSync(GithubImportTrigger.CLI, authentication.name)) {
                is SyncOutcome.Completed -> HttpResponse.ok(outcome.result)
                is SyncOutcome.Busy -> busy(outcome.runningRunId)
            }
        } catch (e: IllegalStateException) {
            HttpResponse.badRequest(ErrorResponse(e.message ?: "No enabled GitHub App connection"))
        } catch (e: Exception) {
            log.error("GitHub repo import failed", e)
            HttpResponse.serverError(ErrorResponse("Import failed"))
        }
    }

    /**
     * Starts the import and answers at once; poll `GET /runs/{id}` for the outcome. `source=cli`
     * records the run as started by the CLI, anything else as started from the UI.
     */
    @Post("/jobs")
    @Secured("ADMIN", "VULN")
    open fun startImportJob(authentication: Authentication, @Nullable @QueryValue source: String?): HttpResponse<*> {
        val trigger = if (source.equals("cli", ignoreCase = true)) GithubImportTrigger.CLI else GithubImportTrigger.UI
        return try {
            when (val outcome = coordinator.startAsync(trigger, authentication.name)) {
                is Start.Started -> HttpResponse.status<StartedResponse>(HttpStatus.ACCEPTED).body(StartedResponse(outcome.runId))
                is Start.Busy -> busy(outcome.runningRunId)
            }
        } catch (e: IllegalStateException) {
            HttpResponse.badRequest(ErrorResponse(e.message ?: "No enabled GitHub App connection"))
        } catch (e: Exception) {
            log.error("Failed to start GitHub import job: actor={}", authentication.name, e)
            HttpResponse.serverError(ErrorResponse("Could not start the import"))
        }
    }

    @Get("/runs")
    @Secured("ADMIN", "VULN", "SECCHAMPION")
    open fun listRuns(
        @QueryValue(defaultValue = "0") page: Int,
        @QueryValue(defaultValue = "20") size: Int
    ): HttpResponse<*> {
        val result = coordinator.listRuns(page, size)
        return HttpResponse.ok(
            mapOf(
                "content" to result.content,
                "totalElements" to result.totalSize,
                "totalPages" to result.totalPages,
                "size" to result.size,
                "number" to result.pageNumber
            )
        )
    }

    @Get("/runs/{id}")
    @Secured("ADMIN", "VULN", "SECCHAMPION")
    open fun getRun(id: Long): HttpResponse<*> =
        coordinator.getRun(id)?.let { HttpResponse.ok(it) } ?: HttpResponse.notFound(ErrorResponse("Import run not found"))

    private fun busy(runningRunId: Long?): HttpResponse<*> =
        HttpResponse.status<BusyResponse>(HttpStatus.CONFLICT)
            .body(BusyResponse("A GitHub import is already running", runningRunId))
}
