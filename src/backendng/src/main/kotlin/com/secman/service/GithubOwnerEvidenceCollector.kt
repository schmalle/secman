package com.secman.service

import com.secman.domain.GithubRepository
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.temporal.ChronoUnit

/** Everything the collectors read for one repository, before identities are looked up. */
class RepoEvidence(
    val repo: GithubRepository,
    val properties: PropertyEvidence,
    val codeowners: CodeownersFile?,
    val admins: List<GhUser>,
    val teamsWithPermission: List<TeamPermission>,
    val teams: Map<String, List<GhUser>>,
    val commits: List<CommitEvidence>,
    val notes: EvidenceNotes
) {
    /** Every login that may need an identity lookup. */
    fun logins(): Set<String> {
        val fromCodeowners = codeowners?.let { CodeownersParser.loginTokens(CodeownersParser.parse(it.text)) }.orEmpty()
        return (admins.map { it.login } + teams.values.flatten().map { it.login } + commits.map { it.committerLogin } + fromCodeowners)
            .map { it.lowercase() }.filter { it.isNotEmpty() }.toSet()
    }
}

/** Caches that live for one discovery run: team maintainers and SCIM users are read once, not per repository. */
class EvidenceRunCache {
    val teamMembers = HashMap<String, List<GhUser>>()
    val scimByOrg = HashMap<String, List<IdentityLinkRef>>()
}

/**
 * Collects the evidence of one repository with the installation token. Each source degrades on its own:
 * a missing permission gives "no evidence" for that source (noted, never the response body), an unreadable
 * answer is noted as an error and the caller decides whether to keep the result. A rate limit propagates.
 */
@Singleton
open class GithubOwnerEvidenceCollector(
    private val client: GithubEvidenceClient,
    private val settings: GithubOwnerDiscoverySettings
) {
    private val log = LoggerFactory.getLogger(GithubOwnerEvidenceCollector::class.java)

    /** Reads every evidence source of one repository; a rate limit propagates, other failures are noted in the result. */
    open fun collect(ctx: EvidenceContext, repo: GithubRepository, cache: EvidenceRunCache, now: Instant): RepoEvidence {
        val owner = repo.owner
        val name = repo.name
        val properties = client.customProperties(ctx, owner, name)
        val codeowners = client.codeowners(ctx, owner, name, repo.defaultBranch)
        val admins = client.adminCollaborators(ctx, owner, name)
        val teamPermissions = client.teamsWithAccess(ctx, owner, name)
        val teams = teamMembers(ctx, wantedTeams(teamPermissions, codeowners), cache)
        val commits = commitsIfActive(ctx, repo, now)
        return RepoEvidence(repo, properties, codeowners, admins, teamPermissions, teams, commits, ctx.notes)
    }

    /** Teams to expand: those with admin or maintain access and those named in CODEOWNERS. */
    private fun wantedTeams(permissions: List<TeamPermission>, codeowners: CodeownersFile?): Set<String> {
        val withAccess = permissions.filter { it.permission == "admin" || it.permission == "maintain" }.map { it.slug }
        val named = codeowners?.let { CodeownersParser.teamTokens(CodeownersParser.parse(it.text)) }.orEmpty()
        return (withAccess + named).map { it.lowercase() }.filter { it.count { c -> c == '/' } == 1 }.toSet().take(MAX_TEAMS).toSet()
    }

    private fun teamMembers(ctx: EvidenceContext, slugs: Set<String>, cache: EvidenceRunCache): Map<String, List<GhUser>> =
        slugs.associateWith { slug ->
            cache.teamMembers.getOrPut("${ctx.apiBaseUrl}|$slug") {
                val (org, team) = slug.split('/')
                if (!GithubNames.isValidOwner(org)) emptyList() else client.teamMaintainers(ctx, org, team)
            }
        }

    /** A repository not pushed within the lookback has no commits to read. */
    private fun commitsIfActive(ctx: EvidenceContext, repo: GithubRepository, now: Instant): List<CommitEvidence> {
        val since = now.minus(settings.commitLookbackDays.toLong(), ChronoUnit.DAYS)
        val pushed = repo.pushedAt
        if (pushed != null && pushed.isBefore(since)) return emptyList()
        return client.commits(ctx, repo.owner, repo.name, repo.defaultBranch, since, settings.maxCommitPages)
    }

    /** SCIM users of an organisation, read once per run; empty when the endpoint is not available. */
    open fun scimUsers(ctx: EvidenceContext, org: String, cache: EvidenceRunCache): List<IdentityLinkRef> =
        cache.scimByOrg.getOrPut("${ctx.apiBaseUrl}|${org.lowercase()}") {
            val probe = EvidenceContext(ctx.token, ctx.apiBaseUrl)
            val users = client.scimUsers(probe, org)
            if (probe.notes.missingPermission.isNotEmpty() || probe.notes.errors.isNotEmpty()) {
                log.info("SCIM users of organisation {} are not available; identities come from the other sources", org.replace(Regex("[\\p{Cntrl}]"), " "))
            }
            users
        }

    private companion object {
        const val MAX_TEAMS = 20
    }
}
