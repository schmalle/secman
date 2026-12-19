package com.secman.cli.commands

import com.secman.cli.service.CliHttpClient
import jakarta.inject.Inject
import jakarta.inject.Singleton
import picocli.CommandLine.*

/**
 * Shows the GitHub import history (`GET /api/github/import/runs`, ADMIN/VULN/SECCHAMPION): the
 * newest runs, or one run in full with `--id`. Read-only. Exit codes: 0 success, 1 failure or a run
 * that did not end SUCCESS (with `--id`), 2 usage error.
 */
@Singleton
@Command(
    name = "github-import-runs",
    description = ["Show GitHub import runs: status, trigger, counts and errors"],
    mixinStandardHelpOptions = true
)
// Lists runs or shows one; every request is a read of /api/github/import/runs.
class GithubImportRunsCommand : Runnable {

    @Option(names = ["--id"], description = ["Show one run in full"])
    var runId: Long? = null

    @Option(names = ["--limit"], description = ["Number of runs to list (1-100, default 20)"])
    var limit: Int = 20

    @Option(names = ["--format"], description = ["Output format: table (default) or json"])
    var format: String = "table"

    @Option(names = ["--username"], description = ["Backend username (or set SECMAN_ADMIN_NAME env var)"])
    var username: String? = null

    @Option(names = ["--password"], description = ["Backend password (or set SECMAN_ADMIN_PASS env var)"])
    var password: String? = null

    @Option(names = ["--backend-url"], description = ["Backend API URL (or set SECMAN_HOST / SECMAN_BACKEND_URL env var)"])
    var backendUrl: String? = null

    @Option(names = ["--verbose", "-v"], description = ["Print every error and stack traces on failure"])
    var verbose: Boolean = false

    @Inject
    lateinit var cliHttpClient: CliHttpClient

    override fun run() {
        val code = try {
            showRuns()
        } catch (e: Exception) {
            System.err.println("Error: ${e.message}")
            if (verbose) e.printStackTrace()
            1
        }
        if (code != 0) System.exit(code)
    }

    /** Returns the process exit code. */
    internal fun showRuns(): Int {
        val outputFormat = format.trim().lowercase()
        if (outputFormat != "table" && outputFormat != "json") return usageError("--format must be table or json")
        if (limit !in 1..100) return usageError("--limit must be between 1 and 100")

        val url = effectiveBackendUrl()
        val token = cliHttpClient.authenticate(effectiveUsername(), effectivePassword(), url)
            ?: throw RuntimeException("Authentication failed. Check credentials.")
        val selected = runId
        return if (selected != null) showOne(url, token, selected, outputFormat) else showList(url, token, outputFormat)
    }

    private fun showOne(url: String, token: String, runId: Long, outputFormat: String): Int {
        val (status, run) = cliHttpClient.getMapWithStatus("$url/api/github/import/runs/$runId", token)
        if (status == 404) {
            System.err.println("Error: import run $runId not found")
            return 1
        }
        if (status !in 200..299 || run == null) throw RuntimeException(run?.get("error")?.toString() ?: "Backend returned HTTP $status")
        if (outputFormat == "json") {
            println(cliHttpClient.getObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(run))
            return if (run["status"]?.toString() == "SUCCESS") 0 else 1
        }
        return GithubImportRunPrinter.printRun(run, verbose)
    }

    private fun showList(url: String, token: String, outputFormat: String): Int {
        val (status, body) = cliHttpClient.getMapWithStatus("$url/api/github/import/runs?page=0&size=$limit", token)
        if (status !in 200..299 || body == null) throw RuntimeException(body?.get("error")?.toString() ?: "Backend returned HTTP $status")
        @Suppress("UNCHECKED_CAST")
        val runs = (body["content"] as? List<Map<*, *>>) ?: emptyList()
        if (outputFormat == "json") {
            println(cliHttpClient.getObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(runs))
        } else {
            GithubImportRunPrinter.printTable(runs)
        }
        return 0
    }

    private fun usageError(message: String): Int {
        System.err.println("Error: $message")
        return 2
    }

    private fun effectiveUsername(): String = username ?: System.getenv("SECMAN_ADMIN_NAME")
        ?: throw IllegalArgumentException("Backend username required. Use --username flag or set SECMAN_ADMIN_NAME environment variable")

    private fun effectivePassword(): String = password ?: System.getenv("SECMAN_ADMIN_PASS")
        ?: throw IllegalArgumentException("Backend password required. Use --password flag or set SECMAN_ADMIN_PASS environment variable")

    private fun effectiveBackendUrl(): String {
        val url = backendUrl ?: System.getenv("SECMAN_HOST") ?: System.getenv("SECMAN_BACKEND_URL") ?: "http://localhost:8080"
        return if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
    }
}
