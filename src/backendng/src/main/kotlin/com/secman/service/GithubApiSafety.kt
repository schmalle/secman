package com.secman.service

import io.micronaut.context.annotation.Value
import jakarta.inject.Singleton
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** How a GitHub API answer is treated by the importer (design §4.2, same table in secman_source). */
enum class GithubResponseClass { OK, DISABLED, FORBIDDEN, RATE_LIMITED, ERROR }

/** Maps status, rate-limit headers and error message of a GitHub response to a [GithubResponseClass]. */
object GithubResponseClassifier {
    /**
     * [rateLimitRemaining] and [retryAfter] are the raw `x-ratelimit-remaining` / `retry-after`
     * header values, [message] the `message` field of GitHub's JSON error body.
     */
    fun classify(status: Int, rateLimitRemaining: String?, retryAfter: String?, message: String?): GithubResponseClass =
        when {
            status in 200..299 -> GithubResponseClass.OK
            status == 429 -> GithubResponseClass.RATE_LIMITED
            status == 403 && (rateLimitRemaining?.trim() == "0" || !retryAfter.isNullOrBlank()) ->
                GithubResponseClass.RATE_LIMITED
            status == 404 -> GithubResponseClass.DISABLED
            status == 403 && message?.contains("alerts are disabled", ignoreCase = true) == true ->
                GithubResponseClass.DISABLED
            status == 403 -> GithubResponseClass.FORBIDDEN
            else -> GithubResponseClass.ERROR
        }

    /** Longest `retry-after` the importer honours once; a longer wait stops the run. */
    const val MAX_RETRY_AFTER_SECONDS = 30L

    /** The `retry-after` value in seconds when it is an integer in 0..[MAX_RETRY_AFTER_SECONDS], else null. */
    fun retryAfterSeconds(retryAfter: String?): Long? =
        retryAfter?.trim()?.toLongOrNull()?.takeIf { it in 0..MAX_RETRY_AFTER_SECONDS }

    /** Retry advice of the shared test vectors: `honour` (wait once), `stop` or `none`. */
    fun retryAdvice(cls: GithubResponseClass, retryAfter: String?): String = when {
        cls != GithubResponseClass.RATE_LIMITED -> "none"
        retryAfterSeconds(retryAfter) != null -> "honour"
        else -> "stop"
    }
}

/** Validation and encoding of the owner/repository names that become URL path segments. */
object GithubNames {
    private val OWNER = Regex("^[A-Za-z0-9][A-Za-z0-9_-]*$")
    private val REPO = Regex("^[A-Za-z0-9_.-]+$")

    fun isValidOwner(owner: String): Boolean = OWNER.matches(owner)

    fun isValidRepo(repo: String): Boolean = REPO.matches(repo) && repo != "." && repo != ".."

    /** Returns [owner] or throws, for call sites that build a path from it. */
    fun requireOwner(owner: String): String {
        require(isValidOwner(owner)) { "Invalid GitHub owner name" }
        return owner
    }

    /** Returns [repo] or throws, for call sites that build a path from it. */
    fun requireRepo(repo: String): String {
        require(isValidRepo(repo)) { "Invalid GitHub repository name" }
        return repo
    }

    /** Percent-encodes one path segment (spaces as %20, not +). */
    fun encodeSegment(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")
}

/** URL checks for links that arrive in GitHub responses. */
object GithubUrls {
    /**
     * True when [candidate] is absolute, carries no user info and has the same scheme, host and
     * effective port as [base]. Relative URLs and `user@` forms are never followed.
     */
    fun sameOrigin(base: String, candidate: String): Boolean = try {
        val b = URI(base)
        val c = URI(candidate)
        c.rawUserInfo == null &&
            b.scheme != null && c.scheme != null &&
            b.scheme.equals(c.scheme, ignoreCase = true) &&
            b.host != null && b.host.equals(c.host, ignoreCase = true) &&
            effectivePort(b) == effectivePort(c)
    } catch (e: Exception) {
        false
    }

    private fun effectivePort(uri: URI): Int = when {
        uri.port != -1 -> uri.port
        uri.scheme.equals("https", ignoreCase = true) -> 443
        uri.scheme.equals("http", ignoreCase = true) -> 80
        else -> -1
    }
}

/** The GitHub App permissions SecMan uses, by GitHub's permission names. */
object GithubPermissions {
    /** Needed for the import: repository listing (Metadata) and alert reads (Dependabot alerts). */
    val REQUIRED = listOf("metadata", "vulnerability_alerts")

    /** Improve owner resolution and the alerts-enabled check; their absence is only reported. */
    val OPTIONAL_REPOSITORY = listOf("contents", "administration")

    /** Organisation permission, meaningful on organisation installations only. */
    val OPTIONAL_ORGANIZATION = listOf("members")

    private val READ_LEVELS = setOf("read", "write", "admin")

    fun hasRead(permissions: Map<String, String>, name: String): Boolean = permissions[name] in READ_LEVELS

    /** `name:level` for every known permission the installation holds. */
    fun granted(permissions: Map<String, String>): List<String> =
        (REQUIRED + OPTIONAL_REPOSITORY + OPTIONAL_ORGANIZATION)
            .filter { hasRead(permissions, it) }.map { "$it:${permissions[it]}" }

    fun missingRequired(permissions: Map<String, String>): List<String> = REQUIRED.filterNot { hasRead(permissions, it) }

    fun missingOptional(permissions: Map<String, String>, organization: Boolean): List<String> =
        (OPTIONAL_REPOSITORY + if (organization) OPTIONAL_ORGANIZATION else emptyList()).filterNot { hasRead(permissions, it) }
}

/** Derives the web host (instance identity) of a GitHub deployment from its REST API base URL. */
object GithubInstances {
    /**
     * `api.github.com` -> `github.com`, `api.<tenant>.ghe.com` -> `<tenant>.ghe.com`, any other host
     * (GHES) unchanged; a non-default port is kept, `:443` dropped. Lower-case.
     */
    fun hostFor(apiBaseUrl: String): String {
        val uri = URI(apiBaseUrl.trim())
        val host = requireNotNull(uri.host) { "API base URL has no host" }.lowercase()
        val webHost = when {
            host == "api.github.com" -> "github.com"
            host.startsWith("api.") && host.endsWith(".ghe.com") -> host.removePrefix("api.")
            else -> host
        }
        return webHost + if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
    }
}

/**
 * Operator-controlled boundary for GitHub API endpoints (A10). A connection's API base URL must be
 * https, its host must be in `secman.github.allowed-api-hosts`, and it must resolve to public
 * addresses unless the host is also listed in `secman.github.private-api-hosts` (GHES on a private
 * network). GHE.com tenants (`api.<tenant>.ghe.com`) are ordinary hosts in the allowlist.
 */
@Singleton
open class GithubApiHostPolicy(
    @Value("\${secman.github.allowed-api-hosts:api.github.com}") private val allowedHosts: String,
    @Value("\${secman.github.private-api-hosts:}") private val privateHosts: String
) {
    /** Replaceable in tests so no DNS is needed. */
    internal var resolver: (String) -> Array<InetAddress> = InetAddress::getAllByName

    /** Throws [IllegalArgumentException] with a client-safe message when [apiBaseUrl] is not acceptable. */
    open fun validate(apiBaseUrl: String): URI {
        val uri = try {
            URI(apiBaseUrl.trim())
        } catch (e: Exception) {
            throw IllegalArgumentException("API base URL is not a valid URL")
        }
        require(uri.query == null) { "API base URL must not contain a query" }
        return try {
            OutboundUrlPolicy.validate(uri, hosts(allowedHosts), hosts(privateHosts), resolver)
        } catch (e: java.io.IOException) {
            throw IllegalArgumentException("API host could not be resolved")
        }
    }

    /** Same check for server-side runs: a rejected URL is a configuration state, reported as [IllegalStateException]. */
    open fun requireAllowed(apiBaseUrl: String) {
        try {
            validate(apiBaseUrl)
        } catch (e: IllegalArgumentException) {
            throw IllegalStateException("GitHub API base URL rejected: ${e.message}")
        }
    }

    private fun hosts(csv: String): Set<String> =
        csv.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
}
