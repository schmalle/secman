package com.secman.cli.commands

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.cli.service.CliHttpClient
import jakarta.inject.Inject
import jakarta.inject.Singleton
import picocli.CommandLine.Command
import picocli.CommandLine.Option

/**
 * The manual notification command (`POST /api/github/notifications/{preview,send}`): mails the owners of
 * repositories under a policy (digest, non-decrease, new-critical) and the oversight mail to every enabled
 * ADMIN and SECCHAMPION. There is no schedule; nothing is mailed unless this command (or the MCP tool or
 * the UI button) runs. `--dry-run` previews the identical selection and writes nothing.
 *
 * Exit codes: 0 success or dry run, 1 failure, partial failure or an oversight mail nobody can receive,
 * 2 usage error.
 */
@Singleton
@Command(
    name = "notify-github-repo-owners",
    description = ["Mail GitHub repository owners about Dependabot alerts (digest, non-decrease, new-critical) plus the oversight mail"],
    mixinStandardHelpOptions = true
)
// One command, three policies; the options mirror the REST body.
class NotifyGithubRepoOwnersCommand : GithubOwnerCli(), Runnable {

    @Option(names = ["--policy"], description = ["digest, non-decrease or new-critical"], required = true)
    var policy: String = ""

    @Option(names = ["--dry-run"], description = ["Show the owner and oversight mails without sending anything"])
    var dryRun: Boolean = false

    @Option(names = ["--allowed-domains"], split = ",", description = ["Only mail addresses in these exact domains (subdomains are not implied); an empty value allows nothing"])
    var allowedDomains: List<String>? = null

    @Option(names = ["--min-severity"], description = ["Lowest severity of a digest: critical, high (default) or medium; low is never notified"])
    var minSeverity: String? = null

    @Option(names = ["--retry-failed"], description = ["Resend the failed mails of the current period instead of planning new ones (at most 5 attempts)"])
    var retryFailed: Boolean = false

    @Option(names = ["--repo"], description = ["Only this repository, owner/name"])
    var repo: String? = null

    @Option(names = ["--instance"], description = ["GitHub instance of --repo when the name exists on several"])
    var instance: String? = null

    @Option(names = ["--force"], description = ["non-decrease only: mail every owner with open high/critical alerts regardless of the trend"])
    var force: Boolean = false

    @Option(names = ["--format"], description = ["table (default) or json"])
    var format: String = "table"

    @Inject
    lateinit var cliHttpClient: CliHttpClient

    override fun run() = exitWith { notifyOwners() }

    /** Returns the process exit code. */
    internal fun notifyOwners(): Int {
        if (policy.trim().lowercase() !in POLICIES) return usageError("--policy must be digest, non-decrease or new-critical")
        if (format !in listOf("table", "json")) return usageError("--format must be table or json")
        if (dryRun && retryFailed) return usageError("--retry-failed cannot be combined with --dry-run")
        val (url, token) = login(cliHttpClient)
        val body = mutableMapOf<String, Any>("policy" to policy.trim().lowercase(), "retryFailed" to retryFailed, "force" to force)
        minSeverity?.let { body["minSeverity"] = it }
        allowedDomains?.let { domains -> body["allowedDomains"] = domains.map { it.trim() }.filter { it.isNotEmpty() } }
        repo?.let { body["onlyRepositoryId"] = GithubRepoLookup.idOf(cliHttpClient, url, token, it, instance) }
        val path = if (dryRun) "preview" else "send"
        val (status, result) = cliHttpClient.postMapWithStatus("$url/api/github/notifications/$path", body, token)
        if (status == 403) return failure("your role may not ${if (dryRun) "preview" else "send"} GitHub notifications (ADMIN or SECCHAMPION to send)")
        if (status !in 200..299 || result == null) return failure(result?.get("error")?.toString() ?: "backend returned HTTP $status")
        if (format == "json") println(ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(result)) else print(result)
        return exitCode(result)
    }

    private fun exitCode(result: Map<*, *>): Int {
        val state = result["status"]?.toString() ?: "UNKNOWN"
        val undeliverable = result["oversightUndeliverable"] == true
        if (undeliverable) System.err.println("Warning: the oversight mail has no deliverable ADMIN/SECCHAMPION address (check --allowed-domains and the server ceiling)")
        return if ((state == "SUCCESS" || state == "DRY_RUN") && !undeliverable) 0 else 1
    }

    private fun print(result: Map<*, *>) {
        val state = result["status"]
        println("GitHub notification ${result["policy"]} $state (period ${result["period"]}, minimum severity ${result["minSeverity"]})")
        println("  repositories selected ${result["reposSelected"]}, owner mails ${result["ownerMails"]}, oversight mails ${result["oversightMails"]}")
        if (!dryRun) {
            println("  sent ${result["sent"]}, failed ${result["failed"]}, already sent ${result["alreadySent"]}, skipped failed ${result["skippedFailed"]}, retried ${result["retried"]}")
        }
        printList("Unowned repositories (no recipient)", result["unownedRepos"])
        printList("Repositories whose recipients were all rejected by the domain filter", result["rejectedByDomain"])
        printList("Excepted repositories (skipped)", result["exceptedRepos"])
        @Suppress("UNCHECKED_CAST")
        val oversight = (result["oversight"] as? Map<String, List<*>>) ?: emptyMap()
        oversight.forEach { (title, lines) -> printList("Oversight: $title", lines) }
        @Suppress("UNCHECKED_CAST")
        val mails = (result["mails"] as? List<Map<*, *>>) ?: emptyList()
        if (dryRun || verbose) {
            mails.take(if (verbose) mails.size else SUMMARY_ROWS).forEach {
                println("  ${it["status"]}  ${it["kind"]}  ${it["recipient"]}  ${(it["repositories"] as? List<*>)?.joinToString(", ").orEmpty()}")
            }
            if (!verbose && mails.size > SUMMARY_ROWS) println("  ... ${mails.size - SUMMARY_ROWS} more (use --verbose)")
        }
    }

    private fun printList(title: String, value: Any?) {
        val items = (value as? List<*>)?.takeIf { it.isNotEmpty() } ?: return
        println("  $title:")
        items.take(if (verbose) items.size else SUMMARY_ROWS).forEach { println("    - $it") }
        if (!verbose && items.size > SUMMARY_ROWS) println("    ... ${items.size - SUMMARY_ROWS} more (use --verbose)")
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
        val POLICIES = setOf("digest", "non-decrease", "new-critical")
    }
}
