package com.secman.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.GithubAppConfig
import com.secman.util.PemUtils
import io.micronaut.serde.annotation.Serdeable
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.http.HttpClient as JdkHttpClient
import java.net.http.HttpRequest as JdkHttpRequest
import java.net.http.HttpResponse.BodyHandlers
import java.nio.charset.StandardCharsets
import java.security.Signature
import java.time.Duration
import java.time.Instant
import java.util.Base64

/**
 * Talks to the GitHub REST API as a GitHub App: signs the RS256 App JWT
 * (plain JDK crypto, same approach as [JwksValidationService] on the verify
 * side), exchanges it for an installation token, lists the installation's
 * repositories and counts their open Dependabot alerts.
 *
 * Required App permissions: Metadata (read) and Dependabot alerts (read); see [GithubPermissions].
 */
@Singleton
open class GithubAppClientService(
    private val objectMapper: ObjectMapper
) {
    private val log = LoggerFactory.getLogger(GithubAppClientService::class.java)

    private val httpClient: JdkHttpClient = JdkHttpClient.newBuilder()
        .version(JdkHttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(15))
        .build()

    /** Installation tokens, cached per (connection id, installation id) until shortly before they expire. */
    private val tokenCache = java.util.concurrent.ConcurrentHashMap<Pair<Long, String>, Pair<String, Instant>>()

    open val apiBaseUrl: String = "https://api.github.com"

    /** `x-ratelimit-remaining` of the newest answer that carried it; null until one did. */
    @Volatile
    private var lastRateLimitRemaining: Int? = null

    /**
     * Remaining calls of the budget the latest request drew on (the installation token's), or null when
     * unknown. The importer compares it with `rate-limit-reserve` and stops an installation below it.
     */
    open fun rateLimitRemaining(): Int? = lastRateLimitRemaining

    /** Forgets the last observation so one installation's budget is never judged by another's. */
    open fun resetRateLimitObservation() {
        lastRateLimitRemaining = null
    }

    /** A GitHub call failed; [status] is the HTTP status, 0 for transport or local errors. */
    open class GithubApiException(message: String, val status: Int = 0, cause: Throwable? = null) :
        RuntimeException(message, cause)

    /** The API budget is exhausted (or GitHub asked us to back off for too long): the caller must stop the run. */
    class GithubRateLimitedException(message: String, status: Int = 0) : GithubApiException(message, status)

    /** Pause used for the single retry after a retry-after answer and after a 5xx; overridden in tests. */
    internal open fun pause(millis: Long) {
        Thread.sleep(millis)
    }

    @Serdeable
    data class GithubRepoDto(
        val repoId: Long,
        val name: String,
        val owner: String,
        val fullName: String,
        val htmlUrl: String?,
        val archived: Boolean,
        val visibility: String? = null,
        val defaultBranch: String? = null,
        val pushedAt: Instant? = null
    )

    /** One App installation as listed by `GET /app/installations`. */
    @Serdeable
    data class InstallationDto(
        /** GitHub's numeric installation id. */
        val installationId: Long,
        val accountLogin: String,
        /** `Organization` or `User` (GitHub's account type). */
        val accountType: String,
        val repositorySelection: String? = null,
        val suspended: Boolean = false,
        /** GitHub permission name -> access level (`read`, `write`, `admin`) granted to the installation. */
        val permissions: Map<String, String> = emptyMap()
    ) {
        val isOrganization: Boolean get() = accountType.equals("Organization", ignoreCase = true)
    }

    /** Alerts of one organisation grouped by the numeric id of their repository. */
    class OrgAlerts(val byRepositoryId: Map<Long, List<AlertDto>>)

    @Serdeable
    data class AlertDto(
        val alertNumber: Int,
        val packageName: String,
        val ecosystem: String,
        val manifestPath: String?,
        val severity: String,
        val ghsaId: String?,
        val cveId: String?,
        val summary: String?,
        val vulnerableVersionRange: String?,
        val firstPatchedVersion: String?,
        val htmlUrl: String?,
        val alertCreatedAt: Instant?,
        val alertUpdatedAt: Instant?
    )

    @Serdeable
    data class SeverityCounts(
        val critical: Int = 0,
        val high: Int = 0,
        val medium: Int = 0,
        val low: Int = 0,
        /** True when Dependabot alerts are disabled for the repo (kept for callers; same as outcome DISABLED). */
        val disabled: Boolean = false,
        val alerts: List<AlertDto> = emptyList(),
        /** Anything but OK means the counts are meaningless and must not be stored. */
        val outcome: GithubResponseClass = GithubResponseClass.OK,
        /** Short client-safe reason for a non-OK outcome. */
        val detail: String? = null
    ) {
        val effectiveOutcome: GithubResponseClass
            get() = if (disabled) GithubResponseClass.DISABLED else outcome

        companion object {
            /** OK counts of all four severities for a complete list of open alerts. */
            fun of(alerts: List<AlertDto>): SeverityCounts = SeverityCounts(
                critical = alerts.count { it.severity == "critical" },
                high = alerts.count { it.severity == "high" },
                medium = alerts.count { it.severity == "medium" },
                low = alerts.count { it.severity == "low" },
                alerts = alerts
            )
        }
    }

    // ------------------------------------------------------------------
    // App JWT + installation token
    // ------------------------------------------------------------------

    /** RS256-signed GitHub App JWT (iat 60s in the past, exp +9min per GitHub docs). */
    fun buildAppJwt(config: GithubAppConfig): String {
        val now = Instant.now().epochSecond
        val header = base64Url("""{"alg":"RS256","typ":"JWT"}""".toByteArray(StandardCharsets.UTF_8))
        val payload = base64Url(
            """{"iat":${now - 60},"exp":${now + 540},"iss":"${config.appId}"}"""
                .toByteArray(StandardCharsets.UTF_8)
        )
        val signingInput = "$header.$payload"
        val signature = try {
            val key = PemUtils.parseRsaPrivateKey(config.privateKeyPem)
            Signature.getInstance("SHA256withRSA").run {
                initSign(key)
                update(signingInput.toByteArray(StandardCharsets.UTF_8))
                sign()
            }
        } catch (e: IllegalArgumentException) {
            throw GithubApiException("GitHub App private key is invalid: ${e.message}", cause = e)
        }
        return "$signingInput.${base64Url(signature)}"
    }

    /**
     * Installation token for the connection's pinned installation (installation ID, then organization),
     * else for its first installation. Used by callers that only need any token of the instance.
     */
    open fun getInstallationToken(config: GithubAppConfig): String {
        val pinned = config.installationId?.takeIf { it.isNotBlank() }
        if (pinned != null) return getInstallationToken(config, pinned)
        val jwt = buildAppJwt(config)
        val apiBaseUrl = config.effectiveApiBaseUrl()
        val id = if (!config.organization.isNullOrBlank()) {
            resolveInstallationId(jwt, config.organization, apiBaseUrl)
        } else {
            val first = listInstallationsWithJwt(jwt, apiBaseUrl).firstOrNull { !it.suspended }
                ?: throw GithubApiException("The GitHub App has no active installations")
            first.installationId.toString()
        }
        return getInstallationToken(config, id)
    }

    /** Installation token for [installationId], cached per (connection, installation) until ~5 min before expiry. */
    open fun getInstallationToken(config: GithubAppConfig, installationId: String): String {
        val key = (config.id ?: -1L) to installationId
        tokenCache[key]?.let { (token, expiry) ->
            if (expiry.isAfter(Instant.now().plusSeconds(300))) return token
        }
        val apiBaseUrl = config.effectiveApiBaseUrl()
        val jwt = buildAppJwt(config)
        val response = send(request("POST", "/app/installations/${GithubNames.encodeSegment(installationId)}/access_tokens", jwt, apiBaseUrl))
        if (response.status !in 200..299) {
            throw GithubApiException(
                "Failed to create installation token (HTTP ${response.status}): ${truncate(response.body)}",
                response.status
            )
        }
        val node = objectMapper.readTree(response.body)
        val token = node.path("token").asText("")
        if (token.isBlank()) {
            throw GithubApiException("Installation token response contained no token")
        }
        val expiresAt = runCatching { Instant.parse(node.path("expires_at").asText()) }
            .getOrDefault(Instant.now().plusSeconds(3600))
        tokenCache[key] = token to expiresAt
        return token
    }

    /** Drops cached tokens of a connection (after its credentials changed or it was deleted). */
    open fun forgetConnection(connectionId: Long) {
        tokenCache.keys.removeIf { it.first == connectionId }
    }

    /** All installations of the App (paged `GET /app/installations`, App JWT). */
    open fun listInstallations(config: GithubAppConfig): List<InstallationDto> =
        listInstallationsWithJwt(buildAppJwt(config), config.effectiveApiBaseUrl())

    private fun listInstallationsWithJwt(appJwt: String, apiBaseUrl: String): List<InstallationDto> {
        val installations = mutableListOf<InstallationDto>()
        var page = 1
        while (true) {
            val response = send(request("GET", "/app/installations?per_page=100&page=$page", appJwt, apiBaseUrl))
            if (response.status !in 200..299) {
                throw GithubApiException(
                    "Failed to list App installations (HTTP ${response.status}): ${truncate(response.body)}",
                    response.status
                )
            }
            val batch = try {
                objectMapper.readTree(response.body)
            } catch (e: Exception) {
                throw GithubApiException("Malformed installations response", response.status, e)
            }
            if (!batch.isArray || batch.isEmpty) break
            batch.forEach { installations.add(parseInstallation(it)) }
            if (batch.size() < 100) break
            page++
        }
        return installations
    }

    /** Maps one `GET /app/installations` element to [InstallationDto], keeping only what the import and the permission report need. */
    internal fun parseInstallation(node: JsonNode): InstallationDto {
        val permissions = mutableMapOf<String, String>()
        node.path("permissions").properties().forEach { (k, v) -> permissions[k] = v.asText("") }
        return InstallationDto(
            installationId = node.path("id").asLong(),
            accountLogin = node.path("account").path("login").asText(""),
            accountType = node.path("account").path("type").asText("User"),
            repositorySelection = text(node.path("repository_selection")),
            suspended = !node.path("suspended_at").isMissingNode && !node.path("suspended_at").isNull,
            permissions = permissions
        )
    }

    /**
     * The installations a connection imports: its pinned installation ID or organization (as before),
     * narrowed by `allowedOrganizations`; suspended installations are skipped. A pin that matches
     * nothing is a configuration error, reported instead of silently importing nothing.
     */
    fun selectInstallations(config: GithubAppConfig, installations: List<InstallationDto>): List<InstallationDto> {
        var selected = installations.filter { !it.suspended }
        val pinnedId = config.installationId?.takeIf { it.isNotBlank() }
        val pinnedOrg = config.organization?.takeIf { it.isNotBlank() }
        if (pinnedId != null) {
            selected = selected.filter { it.installationId.toString() == pinnedId }
            if (selected.isEmpty()) throw GithubApiException("Installation $pinnedId was not found for this GitHub App")
        } else if (pinnedOrg != null) {
            selected = selected.filter { it.accountLogin.equals(pinnedOrg, ignoreCase = true) }
            if (selected.isEmpty()) {
                throw GithubApiException(
                    "No installation found for organization '$pinnedOrg' " +
                        "(installed on: ${installations.joinToString { it.accountLogin }})"
                )
            }
        }
        val allowed = config.allowedOrganizationSet()
        if (allowed.isNotEmpty()) {
            selected = selected.filter { it.accountLogin.lowercase() in allowed }
        }
        return selected
    }

    /** Lists App installations and picks the one matching [organization] (or the single one). */
    internal fun resolveInstallationId(appJwt: String, organization: String?, apiBaseUrl: String = this.apiBaseUrl): String {
        val installations = listInstallationsWithJwt(appJwt, apiBaseUrl)
        if (installations.isEmpty()) {
            throw GithubApiException("The GitHub App has no installations")
        }
        val match = if (!organization.isNullOrBlank()) {
            installations.firstOrNull { it.accountLogin.equals(organization, ignoreCase = true) }
                ?: throw GithubApiException(
                    "No installation found for organization '$organization' " +
                        "(installed on: ${installations.joinToString { it.accountLogin }})"
                )
        } else {
            if (installations.size > 1) {
                throw GithubApiException(
                    "The App has ${installations.size} installations — set the installation ID or " +
                        "organization in the GitHub App configuration to disambiguate"
                )
            }
            installations.first()
        }
        return match.installationId.toString()
    }

    // ------------------------------------------------------------------
    // Repositories + Dependabot alert counts
    // ------------------------------------------------------------------

    open fun listInstallationRepositories(token: String, apiBaseUrl: String = this.apiBaseUrl): List<GithubRepoDto> {
        val repos = mutableListOf<GithubRepoDto>()
        var page = 1
        while (true) {
            val response = send(request("GET", "/installation/repositories?per_page=100&page=$page", token, apiBaseUrl))
            if (response.status !in 200..299) {
                throw GithubApiException(
                    "Failed to list installation repositories (HTTP ${response.status}): ${truncate(response.body)}",
                    response.status
                )
            }
            val batch = objectMapper.readTree(response.body).path("repositories")
            if (!batch.isArray || batch.isEmpty) break
            batch.forEach { repo -> repos.add(repoDtoOf(repo)) }
            if (batch.size() < 100) break
            page++
        }
        return repos
    }

    private fun repoDtoOf(repo: JsonNode): GithubRepoDto = GithubRepoDto(
        repoId = repo.path("id").asLong(),
        name = repo.path("name").asText(""),
        owner = repo.path("owner").path("login").asText(""),
        fullName = repo.path("full_name").asText(""),
        htmlUrl = repo.path("html_url").asText(null),
        archived = repo.path("archived").asBoolean(false),
        visibility = text(repo.path("visibility"))
            ?: if (repo.path("private").asBoolean(false)) "private" else "public",
        defaultBranch = text(repo.path("default_branch")),
        pushedAt = parseInstant(repo.path("pushed_at"))
    )

    /**
     * One repository by its numeric id (`GET /repositories/{id}`), as the installation token sees it.
     * Null on 404, which is also what GitHub answers for a repository the installation can no longer
     * reach, so "gone" and "no longer ours" look alike on purpose. Rate limits throw
     * [GithubRateLimitedException]; any other failure throws [GithubApiException].
     */
    open fun getRepositoryById(token: String, repoId: Long, apiBaseUrl: String = this.apiBaseUrl): GithubRepoDto? {
        require(repoId > 0) { "Repository id must be positive" }
        val response = send(request("GET", "/repositories/$repoId", token, apiBaseUrl), retryOnRateLimit = true, retryOnServerError = true)
        if (response.status == 404) return null
        when (classify(response)) {
            GithubResponseClass.OK -> Unit
            GithubResponseClass.RATE_LIMITED -> throw GithubRateLimitedException(
                "GitHub API rate limit reached while reading repository $repoId (HTTP ${response.status})", response.status
            )
            else -> throw GithubApiException("Failed to read repository $repoId (HTTP ${response.status})", response.status)
        }
        val node = try {
            objectMapper.readTree(response.body)
        } catch (e: Exception) {
            throw GithubApiException("Malformed repository response for $repoId", response.status, e)
        }
        if (!node.isObject || node.path("id").asLong() != repoId) {
            throw GithubApiException("Unexpected repository response for $repoId", response.status)
        }
        return repoDtoOf(node)
    }

    /**
     * Fetches the repo's open Dependabot alerts: counts by severity plus
     * full per-alert detail (package, CVE/GHSA, vulnerable range, etc.) -
     * one pass over the same paginated response.
     *
     * The answer is classified ([GithubResponseClassifier]): only OK carries counts. DISABLED
     * (404, alerts switched off) and FORBIDDEN (missing permission) come back as a result with
     * that outcome and no counts; RATE_LIMITED throws [GithubRateLimitedException] so the caller
     * stops the run; anything else throws [GithubApiException].
     *
     * Unlike the other list endpoints, GitHub rejects `page` on this one
     * ("Pagination using the `page` parameter is not supported") - it only
     * supports cursor pagination via the `Link: rel="next"` response header,
     * and that URL is followed only when it points at the same origin as [apiBaseUrl].
     */
    open fun countOpenDependabotAlerts(
        token: String,
        owner: String,
        repo: String,
        apiBaseUrl: String = this.apiBaseUrl
    ): SeverityCounts {
        if (!GithubNames.isValidOwner(owner) || !GithubNames.isValidRepo(repo)) {
            throw GithubApiException("Refusing to query alerts for an invalid repository name")
        }
        val alerts = mutableListOf<AlertDto>()
        var url: String? = "$apiBaseUrl/repos/${GithubNames.encodeSegment(owner)}/${GithubNames.encodeSegment(repo)}" +
            "/dependabot/alerts?state=open&per_page=100"
        while (url != null) {
            if (!GithubUrls.sameOrigin(apiBaseUrl, url)) {
                throw GithubApiException("Refusing to follow a pagination link to a different host")
            }
            val response = send(requestUrl("GET", url, token), retryOnRateLimit = true, retryOnServerError = true)
            when (classify(response)) {
                GithubResponseClass.OK -> Unit
                GithubResponseClass.DISABLED -> {
                    log.debug("Dependabot alerts disabled for {}/{} (HTTP {})", owner, repo, response.status)
                    return SeverityCounts(disabled = true, outcome = GithubResponseClass.DISABLED)
                }
                GithubResponseClass.FORBIDDEN -> {
                    log.debug("Dependabot alerts forbidden for {}/{} (HTTP 403)", owner, repo)
                    return SeverityCounts(
                        outcome = GithubResponseClass.FORBIDDEN,
                        detail = "forbidden: the App lacks the Dependabot alerts permission for this repository"
                    )
                }
                GithubResponseClass.RATE_LIMITED -> throw GithubRateLimitedException(
                    "GitHub API rate limit reached while reading $owner/$repo (HTTP ${response.status})", response.status
                )
                GithubResponseClass.ERROR -> throw GithubApiException(
                    "Failed to list Dependabot alerts for $owner/$repo (HTTP ${response.status}): ${truncate(response.body)}",
                    response.status
                )
            }
            val batch = try {
                objectMapper.readTree(response.body)
            } catch (e: Exception) {
                throw GithubApiException("Malformed Dependabot alerts response for $owner/$repo", response.status, e)
            }
            if (!batch.isArray) {
                throw GithubApiException("Unexpected Dependabot alerts response for $owner/$repo", response.status)
            }
            if (batch.isEmpty) break
            batch.forEach { alert -> alerts.add(parseAlert(alert, severityOf(alert))) }
            url = response.nextLink
        }
        return SeverityCounts.of(alerts)
    }

    /** Normalised severity of an alert node (`moderate` is GitHub's older name for `medium`). */
    private fun severityOf(alert: JsonNode): String {
        val severity = alert.path("security_advisory").path("severity").asText("").lowercase()
        return if (severity == "moderate") "medium" else severity
    }

    /**
     * Streams the open Dependabot alerts of a whole organisation (`GET /orgs/{org}/dependabot/alerts`),
     * following `Link: rel="next"` within the API origin, and groups them by repository id.
     * Returns null when the endpoint answers 403/404 (not available to this installation, or alerts
     * disabled org-wide): the caller falls back to per-repository reads. Rate limits throw
     * [GithubRateLimitedException]; other failures, or an organisation with more than
     * [MAX_ORG_ALERTS] open alerts, throw [GithubApiException] so the caller can fall back too.
     */
    open fun streamOrgAlerts(token: String, org: String, apiBaseUrl: String = this.apiBaseUrl): OrgAlerts? {
        GithubNames.requireOwner(org)
        val grouped = linkedMapOf<Long, MutableList<AlertDto>>()
        var total = 0
        var url: String? = "$apiBaseUrl/orgs/${GithubNames.encodeSegment(org)}/dependabot/alerts?state=open&per_page=100"
        while (url != null) {
            if (!GithubUrls.sameOrigin(apiBaseUrl, url)) {
                throw GithubApiException("Refusing to follow a pagination link to a different host")
            }
            val response = send(requestUrl("GET", url, token), retryOnRateLimit = true, retryOnServerError = true)
            when (classify(response)) {
                GithubResponseClass.OK -> Unit
                GithubResponseClass.DISABLED, GithubResponseClass.FORBIDDEN -> return null
                GithubResponseClass.RATE_LIMITED -> throw GithubRateLimitedException(
                    "GitHub API rate limit reached while reading alerts of organization $org (HTTP ${response.status})",
                    response.status
                )
                GithubResponseClass.ERROR -> throw GithubApiException(
                    "Failed to list Dependabot alerts of organization $org (HTTP ${response.status})", response.status
                )
            }
            val batch = try {
                objectMapper.readTree(response.body)
            } catch (e: Exception) {
                throw GithubApiException("Malformed Dependabot alerts response for organization $org", response.status, e)
            }
            if (!batch.isArray) {
                throw GithubApiException("Unexpected Dependabot alerts response for organization $org", response.status)
            }
            batch.forEach { alert ->
                val repoId = alert.path("repository").path("id").asLong(0)
                if (repoId > 0) {
                    grouped.getOrPut(repoId) { mutableListOf() }.add(parseAlert(alert, severityOf(alert)))
                    total++
                }
            }
            if (total > MAX_ORG_ALERTS) {
                throw GithubApiException("Organization $org has more than $MAX_ORG_ALERTS open alerts; reading per repository")
            }
            url = response.nextLink
        }
        return OrgAlerts(grouped)
    }

    /**
     * Whether Dependabot alerts are switched on for a repository (`GET /repos/{o}/{r}/vulnerability-alerts`,
     * needs the Administration permission): true on 204, false on 404, null when it cannot be told
     * (403 or any other answer). Rate limits throw [GithubRateLimitedException].
     */
    open fun isDependabotEnabled(token: String, owner: String, repo: String, apiBaseUrl: String = this.apiBaseUrl): Boolean? {
        GithubNames.requireOwner(owner)
        GithubNames.requireRepo(repo)
        val response = send(
            request(
                "GET", "/repos/${GithubNames.encodeSegment(owner)}/${GithubNames.encodeSegment(repo)}/vulnerability-alerts",
                token, apiBaseUrl
            ),
            retryOnRateLimit = true
        )
        return when (classify(response)) {
            GithubResponseClass.OK -> true
            GithubResponseClass.DISABLED -> false
            GithubResponseClass.RATE_LIMITED -> throw GithubRateLimitedException(
                "GitHub API rate limit reached while checking Dependabot status of $owner/$repo", response.status
            )
            else -> null
        }
    }

    private fun classify(response: GithubResponse): GithubResponseClass {
        val message = if (response.status in 200..299) null else
            runCatching { objectMapper.readTree(response.body).path("message").asText(null) }.getOrNull()
        return GithubResponseClassifier.classify(
            response.status, response.rateLimitRemaining, response.retryAfter, message
        )
    }

    /** Maps one GitHub Dependabot alert JSON node to [AlertDto]. Package-internal so it's unit-testable without HTTP mocking. */
    internal fun parseAlert(node: JsonNode, severity: String): AlertDto {
        val dependency = node.path("dependency")
        val pkg = dependency.path("package")
        val advisory = node.path("security_advisory")
        val vuln = node.path("security_vulnerability")
        return AlertDto(
            alertNumber = node.path("number").asInt(),
            packageName = text(pkg.path("name")) ?: "",
            ecosystem = text(pkg.path("ecosystem")) ?: "",
            manifestPath = text(dependency.path("manifest_path")),
            severity = severity,
            ghsaId = text(advisory.path("ghsa_id")),
            cveId = text(advisory.path("cve_id")),
            summary = text(advisory.path("summary")),
            vulnerableVersionRange = text(vuln.path("vulnerable_version_range")),
            firstPatchedVersion = text(vuln.path("first_patched_version").path("identifier")),
            htmlUrl = text(node.path("html_url")),
            alertCreatedAt = parseInstant(node.path("created_at")),
            alertUpdatedAt = parseInstant(node.path("updated_at"))
        )
    }

    /** Text value of a node, or null when missing/JSON null (avoids the literal "null" string). */
    private fun text(n: JsonNode): String? = if (n.isMissingNode || n.isNull) null else n.asText()

    /** Parses an ISO-8601 instant node, or null when missing/blank/unparsable. */
    private fun parseInstant(n: JsonNode): Instant? {
        val value = text(n) ?: return null
        return try { Instant.parse(value) } catch (e: Exception) { null }
    }

    /** Result of a connection test: every installation with granted and missing permissions. */
    @Serdeable
    data class InstallationReport(
        val installationId: Long,
        val accountLogin: String,
        val accountType: String,
        val repositorySelection: String?,
        /** True when the connection's pin and organisation filter would import this installation. */
        val imported: Boolean,
        val suspended: Boolean,
        val permissionsGranted: List<String>,
        /** Required permissions the installation lacks: Metadata and Dependabot alerts. */
        val permissionsMissing: List<String>,
        /** Optional permissions (Contents, Administration, Members) the installation lacks. */
        val optionalMissing: List<String>
    )

    /** Credential check for the admin UI: signs an App JWT, lists the installations and checks their permissions. */
    open fun testConnection(config: GithubAppConfig): List<InstallationReport> {
        val installations = listInstallations(config)
        val importedIds = runCatching { selectInstallations(config, installations).map { it.installationId }.toSet() }
            .getOrDefault(emptySet())
        return installations.map {
            InstallationReport(
                installationId = it.installationId,
                accountLogin = it.accountLogin,
                accountType = it.accountType,
                repositorySelection = it.repositorySelection,
                imported = it.installationId in importedIds,
                suspended = it.suspended,
                permissionsGranted = GithubPermissions.granted(it.permissions),
                permissionsMissing = GithubPermissions.missingRequired(it.permissions),
                optionalMissing = GithubPermissions.missingOptional(it.permissions, it.isOrganization)
            )
        }
    }

    // ------------------------------------------------------------------
    // Owner email discovery
    // ------------------------------------------------------------------

    /**
     * Best-effort lookup of an owner's (org or user login) public email via
     * `GET /users/{owner}`, which works for both account types. Returns null
     * when the account doesn't exist (404) or has no public email set —
     * most GitHub accounts fall in the latter category.
     */
    open fun fetchPublicEmail(token: String, owner: String, apiBaseUrl: String = this.apiBaseUrl): String? {
        GithubNames.requireOwner(owner)
        val response = send(request("GET", "/users/${GithubNames.encodeSegment(owner)}", token, apiBaseUrl))
        if (response.status == 404) {
            return null
        }
        if (response.status !in 200..299) {
            throw GithubApiException(
                "Failed to fetch GitHub profile for '$owner' (HTTP ${response.status}): ${truncate(response.body)}",
                response.status
            )
        }
        val node = objectMapper.readTree(response.body)
        return text(node.path("email"))?.takeIf { it.isNotBlank() }
    }

    /**
     * One classified GET for the owner-evidence collectors. [body] is the parsed JSON of an OK answer
     * only; [nextLink] is the `rel="next"` URL when it stays on the API origin. Nothing of an error
     * body is kept.
     */
    class EvidenceResponse(
        val responseClass: GithubResponseClass,
        val status: Int,
        val body: JsonNode?,
        val nextLink: String?
    )

    /**
     * Reads [url] (absolute, same origin as [apiBaseUrl]) with the installation [token]. A rate limit
     * throws [GithubRateLimitedException] after the one bounded retry; every other outcome is returned
     * so the caller can degrade that evidence source instead of failing the repository.
     */
    open fun readEvidence(token: String, url: String, apiBaseUrl: String = this.apiBaseUrl): EvidenceResponse {
        require(GithubUrls.sameOrigin(apiBaseUrl, url)) { "Evidence URL is not on the GitHub API origin" }
        val response = send(requestUrl("GET", url, token), retryOnRateLimit = true, retryOnServerError = true)
        val responseClass = classify(response)
        if (responseClass == GithubResponseClass.RATE_LIMITED) {
            throw GithubRateLimitedException("GitHub API rate limit reached while reading owner evidence", response.status)
        }
        val body = if (responseClass == GithubResponseClass.OK) runCatching { objectMapper.readTree(response.body) }.getOrNull() else null
        val effective = if (responseClass == GithubResponseClass.OK && body == null) GithubResponseClass.ERROR else responseClass
        val next = response.nextLink?.takeIf { GithubUrls.sameOrigin(apiBaseUrl, it) }
        return EvidenceResponse(effective, response.status, body, next)
    }

    // ------------------------------------------------------------------
    // HTTP plumbing
    // ------------------------------------------------------------------

    private fun request(method: String, path: String, bearer: String, apiBaseUrl: String = this.apiBaseUrl): JdkHttpRequest =
        requestUrl(method, "$apiBaseUrl$path", bearer)

    private fun requestUrl(method: String, url: String, bearer: String): JdkHttpRequest {
        return JdkHttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(Duration.ofSeconds(30))
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("Authorization", "Bearer $bearer")
            .method(method, JdkHttpRequest.BodyPublishers.noBody())
            .build()
    }

    /** Parsed HTTP answer with the headers the classifier and pagination need. */
    private data class GithubResponse(
        val status: Int,
        val body: String,
        val nextLink: String?,
        val rateLimitRemaining: String? = null,
        val retryAfter: String? = null
    )

    /**
     * One bounded retry: after a `retry-after` of at most 30 s (secondary rate limit), or after
     * a 5xx with a short backoff. A primary rate limit (no `retry-after`) is never retried here.
     * [GithubResponse.nextLink] is the `Link: rel="next"` URL, if any.
     */
    private fun send(
        request: JdkHttpRequest,
        retryOnRateLimit: Boolean = false,
        retryOnServerError: Boolean = false
    ): GithubResponse {
        var response = sendOnce(request)
        if (retryOnRateLimit && classify(response) == GithubResponseClass.RATE_LIMITED) {
            val waitSeconds = GithubResponseClassifier.retryAfterSeconds(response.retryAfter)
            if (waitSeconds != null) {
                log.warn("GitHub rate limit hit, retrying once after {}s", waitSeconds)
                pause(waitSeconds * 1000)
                response = sendOnce(request)
            }
        } else if (retryOnServerError && response.status >= 500) {
            log.warn("GitHub server error (HTTP {}), retrying once", response.status)
            pause(SERVER_ERROR_BACKOFF_MILLIS)
            response = sendOnce(request)
        }
        return response
    }

    private fun sendOnce(request: JdkHttpRequest): GithubResponse {
        val response = try {
            httpClient.send(request, BodyHandlers.ofString())
        } catch (e: Exception) {
            throw GithubApiException("GitHub API request failed: ${e.message}", cause = e)
        }
        val remaining = response.headers().firstValue("x-ratelimit-remaining").orElse(null)
        remaining?.trim()?.toIntOrNull()?.let { lastRateLimitRemaining = it }
        return GithubResponse(
            status = response.statusCode(),
            body = response.body(),
            nextLink = nextLinkOf(response),
            rateLimitRemaining = remaining,
            retryAfter = response.headers().firstValue("retry-after").orElse(null)
        )
    }

    /** Parses the `Link` response header's `rel="next"` URL (RFC 8288), e.g. `<url>; rel="next", <url>; rel="prev"`. */
    private fun nextLinkOf(response: java.net.http.HttpResponse<String>): String? {
        val link = response.headers().firstValue("Link").orElse(null) ?: return null
        return link.split(",").firstNotNullOfOrNull { part ->
            val segments = part.split(";").map { it.trim() }
            val url = segments.firstOrNull()?.removePrefix("<")?.removeSuffix(">")
            val isNext = segments.drop(1).any { it.replace(" ", "") == "rel=\"next\"" }
            url?.takeIf { isNext }
        }
    }

    private fun base64Url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun truncate(body: String): String = body.take(300)

    private companion object {
        const val SERVER_ERROR_BACKOFF_MILLIS = 1000L
        /** Cap on the alerts of one organisation held in memory before falling back to per-repository reads. */
        const val MAX_ORG_ALERTS = 200_000
    }
}
