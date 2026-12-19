package com.secman.cli.commands

import com.secman.cli.service.CliHttpClient
import jakarta.inject.Inject
import jakarta.inject.Singleton
import picocli.CommandLine.*
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * CLI command that lists the imported GitHub repositories with their open Dependabot alert counts
 * (`GET /api/github/repositories`, ADMIN/VULN/SECCHAMPION). Read-only: nothing is imported or sent.
 */
@Singleton
@Command(
    name = "list-github-repos",
    description = ["List imported GitHub repositories with open Dependabot alert counts per severity"],
    mixinStandardHelpOptions = true
)
// Reads the inventory page by page and prints it; filters travel as query parameters.
class ListGithubReposCommand : Runnable {

    @Option(names = ["--instance"], description = ["Only one GitHub instance, e.g. github.com or ghe.corp.example"])
    var instance: String? = null

    @Option(names = ["--unowned"], description = ["Only repositories without a notification email"])
    var unowned: Boolean = false

    @Option(names = ["--min-severity"], description = ["Only repositories with an open alert of at least this severity: critical, high, medium or low"])
    var minSeverity: String? = null

    @Option(names = ["--format"], description = ["Output format: table (default) or json"])
    var format: String = "table"

    @Option(names = ["--username"], description = ["Backend username (or set SECMAN_ADMIN_NAME env var)"])
    var username: String? = null

    @Option(names = ["--password"], description = ["Backend password (or set SECMAN_ADMIN_PASS env var)"])
    var password: String? = null

    @Option(names = ["--backend-url"], description = ["Backend API URL (or set SECMAN_HOST / SECMAN_BACKEND_URL env var)"])
    var backendUrl: String? = null

    @Option(names = ["--verbose", "-v"], description = ["Print stack traces on failure"])
    var verbose: Boolean = false

    @Inject
    lateinit var cliHttpClient: CliHttpClient

    override fun run() {
        val code = try {
            listAndPrint()
        } catch (e: Exception) {
            System.err.println("Error: ${e.message}")
            if (verbose) e.printStackTrace()
            EXIT_FAILURE
        }
        if (code != 0) System.exit(code)
    }

    /** Returns the process exit code: 0 success, 1 failure, 2 usage error. */
    internal fun listAndPrint(): Int {
        val severity = minSeverity?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (severity != null && severity !in SEVERITIES) {
            System.err.println("Error: --min-severity must be one of ${SEVERITIES.joinToString()}")
            return EXIT_USAGE
        }
        val outputFormat = format.trim().lowercase()
        if (outputFormat != "table" && outputFormat != "json") {
            System.err.println("Error: --format must be table or json")
            return EXIT_USAGE
        }

        val url = effectiveBackendUrl()
        val token = cliHttpClient.authenticate(effectiveUsername(), effectivePassword(), url)
            ?: throw RuntimeException("Authentication failed. Check credentials.")
        val rows = fetchAll(url, token, severity)

        if (outputFormat == "json") {
            println(cliHttpClient.getObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(rows))
        } else {
            printTable(rows)
        }
        return 0
    }

    private fun fetchAll(baseUrl: String, token: String, severity: String?): List<Map<*, *>> {
        val rows = mutableListOf<Map<*, *>>()
        var page = 0
        while (page < MAX_PAGES) {
            val (status, body) = cliHttpClient.getMapWithStatus(pageUrl(baseUrl, page, severity), token)
            if (status !in 200..299 || body == null) {
                throw RuntimeException(body?.get("error")?.toString() ?: "Backend returned HTTP $status")
            }
            @Suppress("UNCHECKED_CAST")
            rows.addAll((body["content"] as? List<Map<*, *>>) ?: emptyList())
            val totalPages = (body["totalPages"] as? Number)?.toInt() ?: 0
            page++
            if (page >= totalPages) break
        }
        return rows
    }

    /** Request URL of one result page; every filter value is URL-encoded or restricted to a fixed word. */
    internal fun pageUrl(baseUrl: String, page: Int, severity: String?): String {
        val params = mutableListOf("page=$page", "size=$PAGE_SIZE")
        instance?.trim()?.takeIf { it.isNotEmpty() }?.let { params.add("instance=${encode(it)}") }
        if (unowned) params.add("unowned=true")
        severity?.let { params.add("minSeverity=$it") }
        return "$baseUrl/api/github/repositories?${params.joinToString("&")}"
    }

    private fun printTable(rows: List<Map<*, *>>) {
        val header = listOf("INSTANCE", "REPOSITORY", "CRIT", "HIGH", "MED", "LOW", "STATUS", "OWNER EMAIL")
        val lines = rows.map { r ->
            listOf(
                r["githubInstance"].str(), r["fullName"].str(), r["criticalCount"].str("0"), r["highCount"].str("0"),
                r["mediumCount"].str("0"), r["lowCount"].str("0"), r["alertsStatus"].str(), r["ownerEmail"].str("-")
            )
        }
        val widths = header.indices.map { i -> (lines.map { it[i].length } + header[i].length).max() }
        fun format(cells: List<String>) = cells.indices.joinToString("  ") { cells[it].padEnd(widths[it]) }.trimEnd()
        println(format(header))
        lines.forEach { println(format(it)) }
        println()
        println("${rows.size} repositories")
    }

    private fun Any?.str(default: String = ""): String = (this?.toString() ?: default).replace(Regex("[\\r\\n\\t]+"), " ")

    private fun encode(value: String) = URLEncoder.encode(value, StandardCharsets.UTF_8)

    private fun effectiveUsername(): String = username ?: System.getenv("SECMAN_ADMIN_NAME")
        ?: throw IllegalArgumentException("Backend username required. Use --username flag or set SECMAN_ADMIN_NAME environment variable")

    private fun effectivePassword(): String = password ?: System.getenv("SECMAN_ADMIN_PASS")
        ?: throw IllegalArgumentException("Backend password required. Use --password flag or set SECMAN_ADMIN_PASS environment variable")

    private fun effectiveBackendUrl(): String {
        val url = backendUrl ?: System.getenv("SECMAN_HOST") ?: System.getenv("SECMAN_BACKEND_URL") ?: "http://localhost:8080"
        return (if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url").trimEnd('/')
    }

    private companion object {
        const val EXIT_FAILURE = 1
        const val EXIT_USAGE = 2
        const val PAGE_SIZE = 200
        const val MAX_PAGES = 100
        val SEVERITIES = listOf("critical", "high", "medium", "low")
    }
}
