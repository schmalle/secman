package com.secman.cli.commands

import com.secman.cli.service.CliHttpClient
import jakarta.inject.Inject
import jakarta.inject.Singleton
import picocli.CommandLine.Command
import picocli.CommandLine.Option

/**
 * Resolves the owners of GitHub repositories (`POST /api/github/owner-discovery/jobs`, ADMIN/VULN):
 * a bounded batch of due repositories, or one repository with `--repo`. `--dry-run` shows what would
 * be stored without writing. Exit codes: 0 success or dry run, 1 failure or partial, 2 usage error.
 */
@Singleton
@Command(
    name = "github-owner-discovery",
    description = ["Resolve who owns GitHub repositories (custom property, CODEOWNERS, admins, verified committers)"],
    mixinStandardHelpOptions = true
)
// Starts one discovery job and prints the totals and the first outcomes.
class GithubOwnerDiscoveryCommand : GithubOwnerCli(), Runnable {

    @Option(names = ["--dry-run"], description = ["Resolve and report without writing anything"])
    var dryRun: Boolean = false

    @Option(names = ["--repo"], description = ["Only this repository, owner/name"])
    var repo: String? = null

    @Option(names = ["--instance"], description = ["GitHub instance of --repo when the name exists on several"])
    var instance: String? = null

    @Option(names = ["--limit"], description = ["Repositories per call, 1-1000 (default 200); run again for the rest"])
    var limit: Int = 200

    @Inject
    lateinit var cliHttpClient: CliHttpClient

    override fun run() = exitWith { discover() }

    /** Returns the process exit code. */
    internal fun discover(): Int {
        if (limit !in 1..1000) return usageError("--limit must be between 1 and 1000")
        val (url, token) = login(cliHttpClient)
        val ids = repo?.let { listOf(GithubRepoLookup.idOf(cliHttpClient, url, token, it, instance)) }
        val body = mutableMapOf<String, Any>("dryRun" to dryRun, "limit" to limit)
        ids?.let { body["repositoryIds"] = it }
        val (status, result) = cliHttpClient.postMapWithStatus("$url/api/github/owner-discovery/jobs", body, token)
        if (status == 409) return failure("another owner discovery is already running")
        if (status !in 200..299 || result == null) return failure(result?.get("error")?.toString() ?: "backend returned HTTP $status")
        return print(result)
    }

    private fun print(result: Map<*, *>): Int {
        val state = result["status"]?.toString() ?: "UNKNOWN"
        println("Owner discovery $state${if (dryRun) " (nothing written)" else ""}")
        println("  evaluated ${result["reposEvaluated"]}, resolved ${result["reposResolved"]}, failed ${result["reposFailed"]}, unowned ${result["reposUnowned"]}")
        if (result["rateLimited"] == true) println("  stopped early: GitHub API budget reached; run again later")
        @Suppress("UNCHECKED_CAST")
        val outcomes = (result["outcomes"] as? List<Map<*, *>>) ?: emptyList()
        for (o in outcomes.take(if (verbose) outcomes.size else SUMMARY_ROWS)) {
            val recipients = (o["recipients"] as? List<*>)?.joinToString(", ").orEmpty().ifEmpty { "unowned" }
            val missing = (o["missingPermission"] as? List<*>)?.takeIf { it.isNotEmpty() }?.let { " (no access: ${it.joinToString()})" }.orEmpty()
            println("  ${o["repository"]}  ${o["status"]}  $recipients$missing${o["error"]?.let { " - $it" }.orEmpty()}")
        }
        if (outcomes.size > SUMMARY_ROWS && !verbose) println("  ... ${outcomes.size - SUMMARY_ROWS} more (use --verbose)")
        return if (state == "SUCCESS" || state == "DRY_RUN") 0 else 1
    }

    private fun usageError(message: String): Int {
        System.err.println("Error: $message")
        return 2
    }

    private fun failure(message: String): Int {
        System.err.println("Error: $message")
        return 1
    }

    private companion object {
        const val SUMMARY_ROWS = 25
    }
}
