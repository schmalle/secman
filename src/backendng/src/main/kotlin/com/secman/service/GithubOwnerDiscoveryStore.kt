package com.secman.service

import com.secman.domain.GithubContactConfidence
import com.secman.domain.GithubContactSource
import com.secman.domain.GithubContactStatus
import com.secman.domain.GithubRepoContact
import com.secman.domain.GithubRepository
import com.secman.repository.ApplicationRegisterRepository
import com.secman.repository.GithubOwnerEmailMappingRepository
import com.secman.repository.GithubRepoContactRepository
import com.secman.repository.GithubRepositoryRepository
import com.secman.repository.UserRepository
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import java.time.Instant

/** The resolution of one repository, ready to be stored. */
class ResolvedRepo(
    val repo: GithubRepository,
    val resolution: OwnerResolution,
    val githubUserIds: Map<String, Long>
)

/**
 * The database side of owner discovery. Each method is one short transaction; the orchestration
 * never holds a transaction across GitHub HTTP calls. Reads are batched per page of repositories.
 */
@Singleton
open class GithubOwnerDiscoveryStore(
    private val repositories: GithubRepositoryRepository,
    private val contacts: GithubRepoContactRepository,
    private val register: ApplicationRegisterRepository,
    private val mappings: GithubOwnerEmailMappingRepository,
    private val users: UserRepository,
    private val recipients: GithubRepoRecipientService
) {
    /** Contacts of a page of repositories in one query. */
    @Transactional
    open fun contactsFor(ids: Collection<Long>): Map<Long, List<GithubRepoContact>> =
        if (ids.isEmpty()) emptyMap() else contacts.findByGithubRepositoryIdIn(ids).groupBy { it.githubRepositoryId }

    /** Application register rows that name a GitHub repository, by normalised URL; read in pages. */
    @Transactional
    open fun registerByUrl(): Map<String, List<AppRegisterRow>> {
        val index = HashMap<String, MutableList<AppRegisterRow>>()
        var page = 0
        do {
            val slice = register.findByGithubRepositoryUrlIsNotNull(Pageable.from(page, REGISTER_PAGE, Sort.of(Sort.Order.asc("id"))))
            slice.content.forEach {
                val url = it.githubRepositoryUrl.orEmpty()
                if (url.isNotBlank()) index.getOrPut(GithubOwnerResolver.normalizeUrl(url.trim())) { ArrayList() }
                    .add(AppRegisterRow(url, it.businessOwner, it.applicationManager))
            }
            page++
        } while (page < slice.totalPages && page < MAX_REGISTER_PAGES)
        return index
    }

    /** Organisation mappings by lower-case owner (one row per owner, a small table). */
    @Transactional
    open fun orgMappings(): Map<String, String> {
        val byOwner = HashMap<String, String>()
        var page = 0
        do {
            val slice = mappings.findAll(Pageable.from(page, MAPPING_PAGE, Sort.of(Sort.Order.asc("id"))))
            slice.content.forEach { byOwner[it.owner.lowercase()] = it.email }
            page++
        } while (page < slice.totalPages)
        return byOwner
    }

    /** Users whose username equals one of [names] (case-insensitive in the caller), for register owners that are not addresses. */
    @Transactional
    open fun usersByName(names: Collection<String>): List<SecmanUserRef> =
        if (names.isEmpty()) emptyList() else users.findByUsernameIn(names).map { SecmanUserRef(it.username, it.email) }

    /** Stores the resolutions of one batch and marks the repositories as discovered at [runStart]. */
    @Transactional
    open fun persist(batch: List<ResolvedRepo>, runStart: Instant): Int {
        if (batch.isEmpty()) return 0
        val existing = contacts.findByGithubRepositoryIdIn(batch.map { it.repo.id!! }).groupBy { it.githubRepositoryId }
        val fresh = ArrayList<GithubRepoContact>()
        val changed = ArrayList<GithubRepoContact>()
        for (item in batch) {
            val rows = existing[item.repo.id!!].orEmpty().associateBy { Triple(it.source.name, it.email, it.githubLogin) }
            for (rc in item.resolution.contacts.filter { it.evidenceKey != OwnerContract.EVIDENCE_MANUAL && it.evidenceKey != OwnerContract.EVIDENCE_CONFIRMED }) {
                val row = rows[Triple(rc.source, rc.email, rc.login)]
                when {
                    row == null -> fresh.add(newContact(item, rc, runStart))
                    row.status == GithubContactStatus.SUGGESTED -> changed.add(refresh(row, rc, item, runStart))
                }
            }
            applyToRepo(item, runStart)
        }
        if (fresh.isNotEmpty()) contacts.saveAll(fresh)
        if (changed.isNotEmpty()) contacts.updateAll(changed)
        repositories.updateAll(batch.map { it.repo })
        return fresh.size + changed.size
    }

    private fun applyToRepo(item: ResolvedRepo, runStart: Instant) {
        item.repo.ownerDiscoveredAt = runStart
        item.repo.ownerPropertyInvalid = item.resolution.propertyInvalid
        recipients.applyTo(item.repo, item.resolution.recipients)
    }

    private fun newContact(item: ResolvedRepo, rc: ResolvedContact, now: Instant) = GithubRepoContact(
        githubRepositoryId = item.repo.id!!, email = rc.email, githubLogin = rc.login,
        githubUserId = item.githubUserIds[rc.login], source = GithubContactSource.valueOf(rc.source),
        confidence = GithubContactConfidence.valueOf(rc.confidence), evidenceKey = rc.evidenceKey,
        evidence = evidenceText(rc), firstSeenAt = now, lastSeenAt = now
    )

    private fun refresh(row: GithubRepoContact, rc: ResolvedContact, item: ResolvedRepo, now: Instant): GithubRepoContact {
        row.confidence = GithubContactConfidence.valueOf(rc.confidence)
        row.evidenceKey = rc.evidenceKey
        row.evidence = evidenceText(rc)
        row.githubUserId = item.githubUserIds[rc.login] ?: row.githubUserId
        row.lastSeenAt = now
        return row
    }

    /** Deletes suggestions not seen since [cutoff]; confirmed and rejected rows are decisions and stay. */
    @Transactional
    open fun purgeStale(cutoff: Instant): Int = contacts.deleteByStatusAndLastSeenBefore(GithubContactStatus.SUGGESTED, cutoff)

    companion object {
        private const val REGISTER_PAGE = 500
        private const val MAPPING_PAGE = 500
        private const val MAX_REGISTER_PAGES = 100

        /** Short human text for an evidence key (the contract's `evidenceKeys`). */
        fun evidenceText(rc: ResolvedContact): String {
            val base = when {
                rc.evidenceKey.startsWith(OwnerContract.EVIDENCE_PROPERTY_PREFIX) -> "Custom property " + rc.evidenceKey.removePrefix(OwnerContract.EVIDENCE_PROPERTY_PREFIX)
                else -> EVIDENCE_TEXT[rc.evidenceKey] ?: rc.evidenceKey
            }
            return if (rc.login.isEmpty()) base else "$base (@${rc.login})"
        }

        private val EVIDENCE_TEXT = mapOf(
            "app_register.business_owner" to "Application register: business owner",
            "app_register.application_manager" to "Application register: application manager",
            "codeowners.catch_all" to "CODEOWNERS catch-all rule",
            "codeowners.most_frequent" to "CODEOWNERS most frequent owner",
            "codeowners.team_maintainer" to "Maintainer of a team named in CODEOWNERS",
            "repo_admin.direct" to "Direct admin collaborator",
            "repo_admin.team" to "Maintainer of a team with admin or maintain access",
            "commit_activity.signed" to "Recent committer with a verified identity",
            "org_mapping" to "Owner e-mail mapping for the organisation"
        )
    }
}
