package com.secman.cli.commands

import com.secman.cli.service.CliHttpClient
import picocli.CommandLine.Option
import picocli.CommandLine.ScopeType
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Credentials and backend address shared by the owner-resolution commands (`github-owner-discovery`,
 * `github-repo-contacts`, `manage-github-identities`). The options are inherited by their subcommands.
 */
abstract class GithubOwnerCli {

    @Option(names = ["--username"], description = ["Backend username (or set SECMAN_ADMIN_NAME env var)"], scope = ScopeType.INHERIT)
    var username: String? = null

    @Option(names = ["--password"], description = ["Backend password (or set SECMAN_ADMIN_PASS env var)"], scope = ScopeType.INHERIT)
    var password: String? = null

    @Option(names = ["--backend-url"], description = ["Backend API URL (or set SECMAN_HOST / SECMAN_BACKEND_URL env var)"], scope = ScopeType.INHERIT)
    var backendUrl: String? = null

    @Option(names = ["--verbose", "-v"], description = ["Print every detail and stack traces on failure"], scope = ScopeType.INHERIT)
    var verbose: Boolean = false

    /** The backend address from --backend-url or the environment, with a scheme and without a trailing slash. */
    internal fun effectiveBackendUrl(): String {
        val url = backendUrl ?: System.getenv("SECMAN_HOST") ?: System.getenv("SECMAN_BACKEND_URL") ?: "http://localhost:8080"
        val withScheme = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
        return withScheme.trimEnd('/')
    }

    /** Logs in and returns the backend URL with the token; throws when the credentials are missing or wrong. */
    internal fun login(client: CliHttpClient): Pair<String, String> {
        val user = username ?: System.getenv("SECMAN_ADMIN_NAME")
            ?: throw IllegalArgumentException("Backend username required. Use --username flag or set SECMAN_ADMIN_NAME environment variable")
        val pass = password ?: System.getenv("SECMAN_ADMIN_PASS")
            ?: throw IllegalArgumentException("Backend password required. Use --password flag or set SECMAN_ADMIN_PASS environment variable")
        val url = effectiveBackendUrl()
        val token = client.authenticate(user, pass, url) ?: throw RuntimeException("Authentication failed. Check credentials.")
        return url to token
    }

    /** Runs [action] and turns its result into the process exit code; an exception prints one line and exits 1. */
    internal fun exitWith(action: () -> Int) {
        val code = try {
            action()
        } catch (e: Exception) {
            System.err.println("Error: ${e.message}")
            if (verbose) e.printStackTrace()
            1
        }
        if (code != 0) System.exit(code)
    }
}

/** Looks a repository up by `owner/name` through the inventory search. */
internal object GithubRepoLookup {
    /** The repository id, or an [IllegalArgumentException] naming the problem (not found, several instances). */
    fun idOf(client: CliHttpClient, url: String, token: String, fullName: String, instance: String? = null): Long {
        require(fullName.count { it == '/' } == 1 && fullName.all { it.isLetterOrDigit() || it in "/_.-" }) { "--repo must be owner/name" }
        val query = URLEncoder.encode(fullName, StandardCharsets.UTF_8)
        val (status, body) = client.getMapWithStatus("$url/api/github/repositories?q=$query&size=50", token)
        if (status !in 200..299 || body == null) throw RuntimeException(body?.get("error")?.toString() ?: "Backend returned HTTP $status")
        @Suppress("UNCHECKED_CAST")
        val matches = ((body["content"] as? List<Map<*, *>>) ?: emptyList())
            .filter { it["fullName"]?.toString().equals(fullName, ignoreCase = true) }
            .filter { instance == null || it["githubInstance"]?.toString().equals(instance, ignoreCase = true) }
        require(matches.isNotEmpty()) { "Repository $fullName not found" }
        require(matches.size == 1) { "Repository $fullName exists on several instances (${matches.joinToString { it["githubInstance"].toString() }}); add --instance" }
        return (matches.single()["id"] as Number).toLong()
    }
}
