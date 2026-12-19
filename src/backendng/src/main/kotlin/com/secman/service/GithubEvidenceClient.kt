package com.secman.service

import com.fasterxml.jackson.databind.JsonNode
import com.secman.service.GithubAppClientService.EvidenceResponse
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Base64

/** Where an evidence call goes and with which credentials. */
class EvidenceContext(val token: String, val apiBaseUrl: String, val notes: EvidenceNotes = EvidenceNotes())

/**
 * Evidence sources that could not be read, by name (`codeowners`, `teams`, ...). A missing permission
 * (403/404) is "no evidence", an unreadable answer (5xx, malformed) is an error; neither fails the
 * repository and neither keeps a response body.
 */
class EvidenceNotes {
    val missingPermission = linkedSetOf<String>()
    val errors = linkedSetOf<String>()
}

/**
 * The GitHub reads behind the owner resolution (design section 2): custom property values, CODEOWNERS,
 * direct admin collaborators, teams and their maintainers, recent commits and SCIM users. Every call
 * goes through [GithubAppClientService.readEvidence] (classifier, rate-limit handling, same-origin
 * `Link` pinning); owner and repository names are validated before they become path segments. No
 * method opens a transaction.
 */
@Singleton
open class GithubEvidenceClient(
    private val github: GithubAppClientService,
    private val settings: GithubOwnerDiscoverySettings
) {
    private val log = LoggerFactory.getLogger(GithubEvidenceClient::class.java)

    /** `GET /repos/{o}/{r}/properties/values`: Metadata read. 404 = no property defined, 403 = forbidden. */
    open fun customProperties(ctx: EvidenceContext, owner: String, repo: String): PropertyEvidence {
        val response = github.readEvidence(ctx.token, repoUrl(ctx, owner, repo, "/properties/values"), ctx.apiBaseUrl)
        return when {
            response.responseClass == GithubResponseClass.OK && response.body?.isArray == true -> PropertyEvidence(propertyValues(response.body))
            response.status == 404 -> PropertyEvidence()
            response.status == 403 -> { ctx.notes.missingPermission.add("custom-properties"); PropertyEvidence(forbidden = true) }
            else -> { ctx.notes.errors.add("custom-properties"); PropertyEvidence() }
        }
    }

    private fun propertyValues(body: JsonNode): Map<String, String?> = body.associate { item ->
        val value = item.path("value")
        item.path("property_name").asText("") to when {
            value.isNull || value.isMissingNode -> null
            value.isArray -> value.joinToString(",") { it.asText() }
            else -> value.asText()
        }
    }.filterKeys { it.isNotEmpty() }

    /** First existing CODEOWNERS file of the contract's location precedence, decoded; null when none or too large. */
    open fun codeowners(ctx: EvidenceContext, owner: String, repo: String, ref: String?): CodeownersFile? {
        for (path in OwnerContract.CODEOWNERS_PATHS) {
            val query = if (ref.isNullOrBlank()) "" else "?ref=${GithubNames.encodeSegment(ref)}"
            val url = repoUrl(ctx, owner, repo, "/contents/" + path.split('/').joinToString("/") { GithubNames.encodeSegment(it) } + query)
            val response = github.readEvidence(ctx.token, url, ctx.apiBaseUrl)
            when {
                response.responseClass == GithubResponseClass.OK -> return decodeFile(ctx, path, response.body)
                response.status == 404 -> continue
                response.status == 403 -> { ctx.notes.missingPermission.add("codeowners"); return null }
                else -> { ctx.notes.errors.add("codeowners"); return null }
            }
        }
        return null
    }

    private fun decodeFile(ctx: EvidenceContext, path: String, body: JsonNode?): CodeownersFile? {
        val node = body ?: return null
        if (node.path("type").asText() != "file" || node.path("encoding").asText() != "base64") return null
        if (node.path("size").asInt(0) > settings.maxCodeownersBytes) {
            ctx.notes.errors.add("codeowners-too-large")
            return null
        }
        return try {
            CodeownersFile(path, String(Base64.getMimeDecoder().decode(node.path("content").asText("")), StandardCharsets.UTF_8))
        } catch (e: IllegalArgumentException) {
            ctx.notes.errors.add("codeowners")
            null
        }
    }

    /** Direct collaborators with admin permission (Metadata read). */
    open fun adminCollaborators(ctx: EvidenceContext, owner: String, repo: String): List<GhUser> {
        val url = repoUrl(ctx, owner, repo, "/collaborators?permission=admin&affiliation=direct&per_page=100")
        return pages(ctx, "collaborators", url, MAX_LIST_PAGES).flatMap { it.mapNotNull(::user) }.distinctBy { it.login.lowercase() }
    }

    /** Teams with access to the repository and their permission (Administration read); slug is `org/team`. */
    open fun teamsWithAccess(ctx: EvidenceContext, owner: String, repo: String): List<TeamPermission> {
        val url = repoUrl(ctx, owner, repo, "/teams?per_page=100")
        return pages(ctx, "teams", url, MAX_LIST_PAGES).flatMap { page ->
            page.mapNotNull { team ->
                val slug = team.path("slug").asText("")
                if (slug.isEmpty() || !TEAM_SLUG.matches(slug)) null
                else TeamPermission("${owner.lowercase()}/${slug.lowercase()}", team.path("permission").asText("").lowercase())
            }
        }
    }

    /** Maintainers of one team (Members read on the organisation). */
    open fun teamMaintainers(ctx: EvidenceContext, org: String, slug: String): List<GhUser> {
        GithubNames.requireOwner(org)
        require(TEAM_SLUG.matches(slug)) { "Invalid GitHub team name" }
        val url = "${ctx.apiBaseUrl}/orgs/${GithubNames.encodeSegment(org)}/teams/${GithubNames.encodeSegment(slug)}/members?role=maintainer&per_page=100"
        return pages(ctx, "team-members", url, MAX_LIST_PAGES).flatMap { it.mapNotNull(::user) }.distinctBy { it.login.lowercase() }
    }

    /** Default-branch commits since [since], at most [maxPages] pages of 100 (Contents read). */
    open fun commits(ctx: EvidenceContext, owner: String, repo: String, branch: String?, since: Instant, maxPages: Int): List<CommitEvidence> {
        val sha = if (branch.isNullOrBlank()) "" else "sha=${GithubNames.encodeSegment(branch)}&"
        val url = repoUrl(ctx, owner, repo, "/commits?${sha}since=${URLEncoder.encode(since.toString(), StandardCharsets.UTF_8)}&per_page=100")
        return pages(ctx, "commits", url, maxPages).flatMap { it.mapNotNull(::commit) }
    }

    /** SCIM users of an Enterprise Cloud organisation; the login is the SCIM `userName` (pilot rule). */
    open fun scimUsers(ctx: EvidenceContext, org: String): List<IdentityLinkRef> {
        GithubNames.requireOwner(org)
        val users = ArrayList<IdentityLinkRef>()
        var start = 1
        repeat(MAX_SCIM_PAGES) {
            val url = "${ctx.apiBaseUrl}/scim/v2/organizations/${GithubNames.encodeSegment(org)}/Users?count=$SCIM_PAGE&startIndex=$start"
            val body = bodyOf(ctx, "scim", github.readEvidence(ctx.token, url, ctx.apiBaseUrl)) ?: return users
            val resources = body.path("Resources")
            resources.forEach { r -> scimLink(r)?.let(users::add) }
            start += SCIM_PAGE
            if (!resources.isArray || resources.size() < SCIM_PAGE || start > body.path("totalResults").asInt(0)) return users
        }
        return users
    }

    private fun scimLink(resource: JsonNode): IdentityLinkRef? {
        val login = resource.path("userName").asText("").lowercase()
        val emails = resource.path("emails")
        val email = (emails.firstOrNull { it.path("primary").asBoolean(false) } ?: emails.firstOrNull())?.path("value")?.asText()
        return if (login.isNotEmpty() && GithubNames.isValidOwner(login) && email != null) IdentityLinkRef(login, email, "SCIM") else null
    }

    // ---- plumbing --------------------------------------------------------------------------------

    private fun repoUrl(ctx: EvidenceContext, owner: String, repo: String, suffix: String): String {
        GithubNames.requireOwner(owner)
        GithubNames.requireRepo(repo)
        return "${ctx.apiBaseUrl}/repos/${GithubNames.encodeSegment(owner)}/${GithubNames.encodeSegment(repo)}$suffix"
    }

    /** Array pages following same-origin `Link` headers; a degraded source ends the listing with what it has. */
    private fun pages(ctx: EvidenceContext, source: String, firstUrl: String, maxPages: Int): List<JsonNode> {
        val out = ArrayList<JsonNode>()
        var url: String? = firstUrl
        var count = 0
        while (url != null && count < maxPages) {
            val response = github.readEvidence(ctx.token, url, ctx.apiBaseUrl)
            val body = bodyOf(ctx, source, response)
            if (body == null || !body.isArray) break
            out.add(body)
            url = response.nextLink
            count++
        }
        return out
    }

    /** Body of an OK answer; 403/404 note a missing permission, anything else an error. */
    private fun bodyOf(ctx: EvidenceContext, source: String, response: EvidenceResponse): JsonNode? =
        when {
            response.responseClass == GithubResponseClass.OK -> response.body
            response.status == 403 || response.status == 404 -> { ctx.notes.missingPermission.add(source); null }
            else -> { ctx.notes.errors.add(source); log.warn("GitHub evidence source {} unavailable (HTTP {})", source, response.status); null }
        }

    private fun user(node: JsonNode): GhUser? {
        val login = node.path("login").asText("")
        return if (login.isEmpty()) null else GhUser(login, node.path("id").takeIf { it.isNumber }?.asLong())
    }

    private fun commit(node: JsonNode): CommitEvidence? {
        val committerLogin = node.path("committer").path("login").asText("")
        val inner = node.path("commit")
        val date = runCatching { Instant.parse(inner.path("committer").path("date").asText("")) }.getOrNull()
        if (committerLogin.isEmpty() || date == null) return null
        return CommitEvidence(
            sha = node.path("sha").asText(""), date = date,
            authorLogin = node.path("author").path("login").asText(""), authorType = node.path("author").path("type").asText(""),
            committerLogin = committerLogin, committerId = node.path("committer").path("id").takeIf { it.isNumber }?.asLong(),
            committerEmail = inner.path("committer").path("email").asText(""),
            verified = inner.path("verification").path("verified").asBoolean(false),
            verificationReason = inner.path("verification").path("reason").asText("")
        )
    }

    private companion object {
        val TEAM_SLUG = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*$")
        const val MAX_LIST_PAGES = 3
        const val MAX_SCIM_PAGES = 10
        const val SCIM_PAGE = 100
    }
}
