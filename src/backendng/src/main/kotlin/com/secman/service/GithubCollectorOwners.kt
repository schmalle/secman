package com.secman.service

import com.secman.domain.GithubIdentitySource
import com.secman.domain.GithubRepository
import jakarta.inject.Singleton
import java.time.Instant

/** A repository written by the collector together with the evidence it came with. */
class CollectedOwnerItem(val repositoryId: Long, val evidence: CollectedEvidence)

/**
 * Feeds the collector's raw evidence through the same pure resolver as server-side discovery
 * ([GithubOwnerResolver]) with SecMan's own rules, identity links, application register, organisation mappings
 * and manual or rejected contacts. Nothing resolved by the client is read. Signed committers are verified
 * commits, so they can create SIGNED_COMMIT identity links, but only for addresses in the trusted domains
 * ([GithubIdentityLinkService.upsertDerived] enforces that) and the resolver filters recipients again.
 *
 * Teams with admin permission are not in the payload (contract v1), so `teamsWithPermission` is empty here.
 */
@Singleton
open class GithubCollectorOwners(
    private val identities: GithubIdentityLinkService,
    private val ownerStore: GithubOwnerDiscoveryStore,
    private val store: GithubCollectorStore,
    private val settings: GithubOwnerDiscoverySettings
) {
    /** Resolves and stores the contacts and recipients of [items]; returns how many contacts were written. */
    open fun resolve(instance: String, collectedAt: Instant, items: List<CollectedOwnerItem>): Int {
        if (items.isEmpty()) return 0
        val evidenceById = items.associate { it.repositoryId to it.evidence }
        val repos = store.repositoriesByIds(evidenceById.keys).filter { it.removedAt == null }
        val evidence = repos.map { toRepoEvidence(it, evidenceById.getValue(it.id!!), collectedAt) }
        if (evidence.isEmpty()) return 0
        storeSignedLinks(instance, evidence)
        val links = identities.forLogins(instance, evidence.flatMap { it.logins() }.toSet()).map { IdentityLinkRef(it.githubLogin, it.email, it.source.name) }
        val contacts = ownerStore.contactsFor(evidence.map { it.repo.id!! })
        val register = ownerStore.registerByUrl()
        val registerRows = evidence.associate { it.repo.id!! to register[GithubOwnerResolver.normalizeUrl(it.repo.htmlUrl.orEmpty())].orEmpty() }
        val users = ownerStore.usersByName(registerRows.values.flatten().flatMap { listOf(it.businessOwner, it.applicationManager) }
            .filter { OwnerEmails.normalize(it) == null && it.isNotBlank() }.map { it.trim() }.distinct())
        val mappings = ownerStore.orgMappings()
        val resolved = evidence.map { ev ->
            val inputs = GithubOwnerInputs.of(ev, contacts[ev.repo.id!!].orEmpty(), registerRows[ev.repo.id!!].orEmpty(), users, links, mappings)
            val ref = OwnerRepoRef(instance, ev.repo.owner, ev.repo.name, ev.repo.defaultBranch, ev.repo.htmlUrl.orEmpty())
            ResolvedRepo(ev.repo, GithubOwnerResolver.resolve(ref, inputs, settings.resolverConfig(), RecipientCall(), collectedAt), GithubOwnerInputs.githubIds(ev))
        }
        return ownerStore.persist(resolved, collectedAt)
    }

    private fun storeSignedLinks(instance: String, evidence: List<RepoEvidence>) {
        val ids = evidence.flatMap { it.commits }.filter { it.committerId != null }.associate { it.committerLogin.lowercase() to it.committerId }
        val entries = GithubOwnerResolver.signedCommitLinks(evidence.flatMap { it.commits }).map { (login, email) -> Triple(login, email, ids[login]) }
        if (entries.isNotEmpty()) identities.upsertDerived(instance, GithubIdentitySource.SIGNED_COMMIT, entries)
    }

    companion object {
        /** Commits one committer contributes to the activity score; the payload carries a count and the last date, not each commit. */
        const val MAX_SYNTHETIC_COMMITS = 100

        /** The resolver's evidence for one repository; each signed committer becomes that many verified commits dated at their last commit. */
        fun toRepoEvidence(repo: GithubRepository, e: CollectedEvidence, collectedAt: Instant): RepoEvidence {
            val commits = e.committers.flatMap { c ->
                List(c.commits.coerceAtMost(MAX_SYNTHETIC_COMMITS)) {
                    CommitEvidence("collector-${c.login}-$it", minOf(c.lastAt, collectedAt), c.login, "User", c.login, c.id, c.email, true, "valid")
                }
            }
            return RepoEvidence(repo, e.properties, e.codeowners, e.admins, emptyList(), e.teams, commits, EvidenceNotes())
        }
    }
}
