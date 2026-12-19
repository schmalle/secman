package com.secman.cli.commands

import com.secman.cli.service.CliHttpClient
import picocli.CommandLine.*
import jakarta.inject.Inject
import jakarta.inject.Singleton

/**
 * CLI command to import GitHub repositories into secman.
 *
 * The GitHub calls happen server-side using the GitHub App credentials of every enabled
 * connection configured under Admin → GitHub App: the backend lists each connection's
 * installations and repositories, counts each repo's open Dependabot alerts (all four severities),
 * upserts the repository inventory and writes one finding snapshot per repo
 * — the history behind `alert-github-repo-owners`.
 *
 * The import runs as a background job (`POST /api/github/import/jobs`) and the command polls its run
 * until it ends, so no proxy idle timeout applies; `--wait` is the default so scripts that expect a
 * finished import keep working, `--no-wait` only starts it. Against a backend without the jobs
 * endpoint it falls back to the synchronous `POST /api/github/import`.
 *
 * Exit codes: 0 success, 1 failure, partial run, timeout or an import already running, 2 usage error.
 */
@Singleton
@Command(
    name = "import-github-repos",
    description = ["Import GitHub repositories (and their open Dependabot alert counts) via the configured GitHub App"],
    mixinStandardHelpOptions = true
)
class ImportGithubReposCommand : Runnable {

    @Option(names = ["--verbose", "-v"], description = ["Detailed logging (list per-repo errors and disabled repos)"])
    var verbose: Boolean = false

    @Option(
        names = ["--wait"], negatable = true, defaultValue = "true", fallbackValue = "true",
        description = ["Wait for the import to finish and report it (default); --no-wait only starts it and prints the run id"]
    )
    var wait: Boolean = true

    @Option(names = ["--timeout"], description = ["Longest wait for the run, e.g. 90s, 30m or 2h (default 30m); the import keeps running in the backend"])
    var timeout: String = "30m"

    @Option(names = ["--username"], description = ["Backend username (or set SECMAN_ADMIN_NAME env var)"])
    var username: String? = null

    @Option(names = ["--password"], description = ["Backend password (or set SECMAN_ADMIN_PASS env var)"])
    var password: String? = null

    @Option(names = ["--backend-url"], description = ["Backend API URL (or set SECMAN_HOST / SECMAN_BACKEND_URL env var)"])
    var backendUrl: String? = null

    @Spec
    lateinit var spec: Model.CommandSpec

    @Inject
    lateinit var cliHttpClient: CliHttpClient

    /** Pause between two polls of the run; replaced in tests. */
    internal var pause: (Long) -> Unit = { Thread.sleep(it) }

    /** Milliseconds clock for the timeout; replaced in tests. */
    internal var now: () -> Long = { System.currentTimeMillis() }

    override fun run() {
        val code = try {
            importAndReport()
        } catch (e: Exception) {
            System.err.println("Error: ${e.message}")
            if (verbose) e.printStackTrace()
            EXIT_FAILURE
        }
        if (code != 0) System.exit(code)
    }

    /** Runs the whole command and returns the process exit code. */
    internal fun importAndReport(): Int {
        val timeoutMillis = parseDuration(timeout)
            ?: return usageError("--timeout must look like 90s, 30m or 2h")
        println("=".repeat(60))
        println("SecMan GitHub Repository Import")
        println("=".repeat(60))
        println()

        val url = getEffectiveBackendUrl()
        val token = cliHttpClient.authenticate(getEffectiveUsername(), getEffectivePassword(), url)
            ?: throw RuntimeException("Authentication failed. Check credentials.")

        val (status, body) = cliHttpClient.postMapWithStatus("$url/api/github/import/jobs?source=cli", emptyMap<String, Any>(), token)
        return when {
            status == 202 || status == 200 -> followRun(url, token, body, timeoutMillis)
            status == 409 -> {
                System.err.println("An import is already running" + ((body?.get("runningRunId"))?.let { " (run $it)" } ?: "") +
                    "; follow it with: github-import-runs --id <run>")
                EXIT_FAILURE
            }
            status == 404 || status == 405 -> importSynchronously(url, token)
            else -> throw RuntimeException(body?.get("error")?.toString() ?: "Backend returned HTTP $status")
        }
    }

    private fun followRun(url: String, token: String, started: Map<*, *>?, timeoutMillis: Long): Int {
        val runId = (started?.get("runId") as? Number)?.toLong() ?: throw RuntimeException("Backend did not return a run id")
        if (!wait) {
            println("Started GitHub import run $runId (follow it with: github-import-runs --id $runId)")
            return 0
        }
        println("Import run $runId started; waiting up to $timeout")
        val finished = awaitRun(url, token, runId, timeoutMillis)
        if (finished == null) {
            System.err.println("Run $runId is still running after $timeout; it continues in the backend (github-import-runs --id $runId)")
            return EXIT_FAILURE
        }
        return GithubImportRunPrinter.printRun(finished, verbose)
    }

    /** Polls the run until it ends; null on timeout. Tolerates a few failed polls in a row. */
    private fun awaitRun(url: String, token: String, runId: Long, timeoutMillis: Long): Map<*, *>? {
        val deadline = now() + timeoutMillis
        var failures = 0
        while (true) {
            val (status, run) = cliHttpClient.getMapWithStatus("$url/api/github/import/runs/$runId", token)
            if (status in 200..299 && run != null) {
                failures = 0
                if (run["status"]?.toString() != "RUNNING") return run
            } else if (status == 404) {
                throw RuntimeException("Run $runId is no longer known to the backend")
            } else if (++failures >= MAX_POLL_FAILURES) {
                throw RuntimeException("Polling run $runId failed ($failures times, last HTTP $status)")
            }
            if (now() >= deadline) return null
            pause(POLL_MILLIS)
        }
    }

    /** Older backends: one long request, same output as before. */
    private fun importSynchronously(url: String, token: String): Int {
        println("Backend has no import jobs endpoint; running the synchronous import")
        val (status, result) = cliHttpClient.postMapWithStatus("$url/api/github/import", emptyMap<String, Any>(), token)
        if (status == 409) {
            System.err.println("An import is already running" + ((result?.get("runningRunId"))?.let { " (run $it)" } ?: ""))
            return EXIT_FAILURE
        }
        if (status !in 200..299 || result == null) {
            throw RuntimeException(result?.get("error")?.toString() ?: "Backend returned HTTP $status")
        }
        return printLegacyResult(result)
    }

    /** Output of the synchronous endpoint, unchanged from before the jobs endpoint existed. */
    private fun printLegacyResult(result: Map<*, *>): Int {
        @Suppress("UNCHECKED_CAST")
        val alertsDisabled = (result["reposWithAlertsDisabled"] as? List<String>) ?: emptyList()
        @Suppress("UNCHECKED_CAST")
        val errors = (result["errors"] as? List<String>) ?: emptyList()
        printLegacyTotals(result, alertsDisabled.size, errors.size)

        if (verbose) {
            (result["connections"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.forEach {
                println("   ${it["displayName"]} (${it["instanceHost"]}): ${it["installations"]} installation(s), " +
                    "${it["reposDiscovered"]} repositories, ${it["errors"]} errors")
            }
        }
        if (verbose && alertsDisabled.isNotEmpty()) {
            println()
            println("Repositories with Dependabot alerts disabled or inaccessible:")
            alertsDisabled.forEach { println("   - $it") }
        }
        if (errors.isNotEmpty()) {
            println()
            println("Errors:")
            errors.forEach { println("   - $it") }
        }

        println()
        return if (errors.isEmpty() && result["rateLimited"] != true) {
            println("GitHub repository import completed successfully")
            0
        } else {
            println("GitHub repository import completed with errors")
            EXIT_FAILURE
        }
    }

    private fun printLegacyTotals(result: Map<*, *>, disabled: Int, errors: Int) {
        fun count(key: String) = (result[key] as? Number)?.toInt() ?: 0
        println("Repositories discovered:  ${count("reposDiscovered")}")
        println("New:                      ${count("reposNew")}")
        println("Updated:                  ${count("reposUpdated")}")
        println("Open critical alerts:     ${count("totalCritical")}")
        println("Open high alerts:         ${count("totalHigh")}")
        println("Open medium alerts:       ${count("totalMedium")}")
        println("Open low alerts:          ${count("totalLow")}")
        println("No longer listed:         ${count("reposRemoved")}")
        println("Alerts disabled/hidden:   $disabled")
        println("Errors:                   $errors")
    }

    private fun usageError(message: String): Int {
        System.err.println("Error: $message")
        return EXIT_USAGE
    }

    private fun getEffectiveUsername(): String {
        return username ?: System.getenv("SECMAN_ADMIN_NAME")
            ?: throw IllegalArgumentException("Backend username required. Use --username flag or set SECMAN_ADMIN_NAME environment variable")
    }

    private fun getEffectivePassword(): String {
        return password ?: System.getenv("SECMAN_ADMIN_PASS")
            ?: throw IllegalArgumentException("Backend password required. Use --password flag or set SECMAN_ADMIN_PASS environment variable")
    }

    private fun getEffectiveBackendUrl(): String {
        val url = backendUrl ?: System.getenv("SECMAN_HOST") ?: System.getenv("SECMAN_BACKEND_URL") ?: "http://localhost:8080"
        return if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
    }

    internal companion object {
        const val EXIT_FAILURE = 1
        const val EXIT_USAGE = 2
        private const val POLL_MILLIS = 5_000L
        private const val MAX_POLL_FAILURES = 5

        /** "90", "90s", "30m" or "2h" as milliseconds; null when it is not a positive duration. */
        fun parseDuration(text: String): Long? {
            val match = Regex("^(\\d{1,6})\\s*([smh]?)$").matchEntire(text.trim().lowercase()) ?: return null
            val amount = match.groupValues[1].toLong()
            if (amount <= 0) return null
            val unit = when (match.groupValues[2]) { "m" -> 60_000L; "h" -> 3_600_000L; else -> 1_000L }
            return amount * unit
        }
    }
}
