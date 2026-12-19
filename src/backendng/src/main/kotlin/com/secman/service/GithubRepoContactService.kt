package com.secman.service

import com.secman.domain.GithubContactStatus
import com.secman.domain.GithubRepoContact
import com.secman.repository.GithubRepoContactRepository
import com.secman.repository.GithubRepositoryRepository
import io.micronaut.serde.annotation.Serdeable
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.slf4j.LoggerFactory
import java.time.Instant

/** A candidate owner as REST, MCP and the UI read it. */
@Serdeable
data class GithubRepoContactDto(
    val contactId: Long,
    val repositoryId: Long,
    val email: String,
    val login: String,
    val source: String,
    val confidence: String,
    val evidenceKey: String,
    val evidence: String?,
    val status: String,
    val decidedBy: String?,
    val decidedAt: Instant?,
    val firstSeenAt: Instant,
    val lastSeenAt: Instant,
    /** Seen in the latest discovery of the repository (or confirmed); only current contacts can become recipients. */
    val current: Boolean
)

/** Review of the owner candidates of a repository: list, confirm, reject. Every decision is audited. */
@Singleton
open class GithubRepoContactService(
    private val repositories: GithubRepositoryRepository,
    private val contacts: GithubRepoContactRepository,
    private val recipients: GithubRepoRecipientService
) {
    private val log = LoggerFactory.getLogger(GithubRepoContactService::class.java)

    /** Contacts of a repository best first; null when the repository does not exist. */
    @Transactional
    open fun list(repositoryId: Long): List<GithubRepoContactDto>? {
        val repo = repositories.findById(repositoryId).orElse(null) ?: return null
        return contacts.findByGithubRepositoryId(repositoryId)
            .map { it to toRanked(it) }
            .sortedWith(
                compareBy<Pair<GithubRepoContact, ResolvedContact>> { it.first.status == GithubContactStatus.REJECTED }
                    .then { a, b -> GithubOwnerResolver.CONTACT_ORDER.compare(a.second, b.second) }
            )
            .map { (row, _) -> toDto(row, repo.ownerDiscoveredAt) }
    }

    /** Confirms a contact (AUTHORITATIVE, kept) or rejects it (kept as a rejection); null when it does not belong to the repository. */
    @Transactional
    open fun decide(repositoryId: Long, contactId: Long, confirm: Boolean, actor: String): GithubRepoContactDto? {
        val repo = repositories.findById(repositoryId).orElse(null)
        val row = contacts.findByIdAndGithubRepositoryId(contactId, repositoryId)
        if (repo == null || row == null) {
            log.warn("AUDIT: operation=GITHUB_CONTACT_DECISION, actor={}, repository={}, contact={}, outcome=NOT_FOUND", actor, repositoryId, contactId)
            return null
        }
        row.status = if (confirm) GithubContactStatus.CONFIRMED else GithubContactStatus.REJECTED
        row.decidedBy = actor
        row.decidedAt = Instant.now()
        val saved = contacts.update(row)
        recipients.recompute(repositoryId)
        log.info(
            "AUDIT: operation=GITHUB_CONTACT_DECISION, actor={}, repository={}, contact={}, source={}, decision={}, domain={}, outcome=SUCCESS",
            actor, repo.fullName.replace(Regex("[\\p{Cntrl}]"), " "), contactId, row.source, row.status, row.email.substringAfterLast('@', "")
        )
        return toDto(saved, repo.ownerDiscoveredAt)
    }

    private fun toRanked(row: GithubRepoContact) =
        ResolvedContact(row.source.name, row.confidence.name, row.email, row.githubLogin, row.evidenceKey)

    private fun toDto(row: GithubRepoContact, discoveredAt: Instant?) = GithubRepoContactDto(
        contactId = row.id!!, repositoryId = row.githubRepositoryId, email = row.email, login = row.githubLogin,
        source = row.source.name, confidence = row.confidence.name, evidenceKey = row.evidenceKey, evidence = row.evidence,
        status = row.status.name, decidedBy = row.decidedBy, decidedAt = row.decidedAt,
        firstSeenAt = row.firstSeenAt, lastSeenAt = row.lastSeenAt,
        current = row.status == GithubContactStatus.CONFIRMED || (discoveredAt != null && !row.lastSeenAt.isBefore(discoveredAt))
    )
}
