package com.secman.cli.commands

import com.secman.cli.service.CliHttpClient
import jakarta.inject.Inject
import jakarta.inject.Singleton
import picocli.CommandLine.Command
import picocli.CommandLine.Option

/**
 * Emails owners about systems that are not or only partly post-quantum ready.
 *
 * The backend decides who is due and sends; `--dry-run` only prints what it would do.
 */
@Singleton
@Command(
    name = "send-pqc-notifications",
    description = ["Email owners about systems that are not post-quantum ready"],
    mixinStandardHelpOptions = true
)
class SendPqcNotificationsCommand : Runnable {

    @Option(names = ["--dry-run"], description = ["Print the recipients without sending any email"])
    var dryRun: Boolean = false

    @Option(names = ["--only-email"], description = ["Send only to this recipient address"], paramLabel = "<address>")
    var onlyEmail: String? = null

    @Option(names = ["--force"], description = ["Ignore earlier mail and the reminder interval"])
    var force: Boolean = false

    @Option(names = ["--verbose", "-v"], description = ["Per-recipient delivery status"])
    var verbose: Boolean = false

    @Option(names = ["--username"], description = ["Backend username (or set SECMAN_ADMIN_NAME env var)"])
    var username: String? = null

    @Option(names = ["--password"], description = ["Backend password (or set SECMAN_ADMIN_PASS env var)"])
    var password: String? = null

    @Option(names = ["--backend-url"], description = ["Backend API URL (or set SECMAN_HOST / SECMAN_BACKEND_URL env var)"])
    var backendUrl: String? = null

    @Inject
    lateinit var cliHttpClient: CliHttpClient

    override fun run() {
        try {
            if (dryRun) println("DRY-RUN MODE: No emails will be sent")
            val request = requestBody()
            val url = effectiveBackendUrl()
            val token = cliHttpClient.authenticate(
                required(username, "SECMAN_ADMIN_NAME", "--username"),
                required(password, "SECMAN_ADMIN_PASS", "--password"), url
            ) ?: throw RuntimeException("Authentication failed. Check credentials.")
            val result = cliHttpClient.postMap(
                "$url/api/pqc/notifications/send", request, token
            ) ?: throw RuntimeException("PQC notification run failed - no response from server")
            report(result)
            if (result["status"] != "SUCCESS") System.exit(1)
        } catch (e: Exception) {
            System.err.println("Error: ${e.message}")
            if (verbose) e.printStackTrace()
            System.exit(1)
        }
    }

    /** A blank address would be dropped on the way and mail every owner, so it is refused here. */
    internal fun requestBody(): Map<String, Any?> {
        require(onlyEmail?.isBlank() != true) { "--only-email must not be blank" }
        return mapOf("dryRun" to dryRun, "onlyEmail" to onlyEmail, "force" to force)
    }

    private fun report(result: Map<*, *>) {
        println("Assets considered:   ${result["assetsConsidered"]}")
        println("Recipients resolved: ${result["recipientsResolved"]}")
        if (verbose || dryRun) {
            (result["recipients"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().forEach {
                val marker = when {
                    dryRun -> " "
                    it["sent"] == true -> "OK"
                    else -> "FAILED"
                }
                println("   [$marker] ${it["email"]} - ${it["assetCount"]} system(s)")
            }
        }
        val unmapped = (result["unmappedAssets"] as? List<*>).orEmpty()
        if (unmapped.isNotEmpty()) {
            println("Systems without a recipient:")
            unmapped.forEach { println("   - $it") }
        }
        println("Emails sent: ${result["emailsSent"]}   Failures: ${result["emailsFailed"]}")
    }

    private fun required(value: String?, variable: String, flag: String): String =
        value ?: System.getenv(variable)
            ?: throw IllegalArgumentException("Use $flag or set the $variable environment variable")

    private fun effectiveBackendUrl(): String {
        val url = backendUrl ?: System.getenv("SECMAN_HOST") ?: System.getenv("SECMAN_BACKEND_URL") ?: "http://localhost:8080"
        return if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
    }
}
