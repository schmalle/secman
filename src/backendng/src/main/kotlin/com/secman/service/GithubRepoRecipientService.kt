package com.secman.service

import com.secman.domain.GithubContactConfidence
import com.secman.domain.GithubContactStatus
import com.secman.domain.GithubRepoContact
import com.secman.domain.GithubRepository
import com.secman.repository.GithubRepoContactRepository
import com.secman.repository.GithubRepositoryRepository
import com.secman.util.EmailAddressValidator
import io.micronaut.serde.annotation.Serdeable
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.slf4j.LoggerFactory
import java.time.Instant

/** The effective recipients of one repository and what a per-call domain filter removed. */
data class RecipientView(val recipients: List<String>, val unowned: Boolean, val rejectedByDomain: List<String>)

/** One recipient with the source and confidence that put it there (for the UI chips). */
@Serdeable
data class RecipientDetail(val email: String, val source: String, val confidence: String)

/**
 * Who gets mail for a repository: the manual `owner_email`, confirmed contacts, a decisive custom
 * property, else the best inferred contacts (design 5.5). The result is kept on the repository row
 * (`recipients`, `unowned`) so listings filter in the database; [recompute] rebuilds it from the stored
 * contacts after an admin decision. Used by the repository views and by the 30-day alert.
 */
@Singleton
open class GithubRepoRecipientService(
    private val repositories: GithubRepositoryRepository,
    private val contacts: GithubRepoContactRepository,
    private val settings: GithubOwnerDiscoverySettings
) {
    private val log = LoggerFactory.getLogger(GithubRepoRecipientService::class.java)

    /** Recipients stored on [repo], narrowed by the optional per-call domain lists. */
    open fun viewOf(repo: GithubRepository, call: RecipientCall = RecipientCall()): RecipientView {
        val stored = storedRecipients(repo)
        val kept = stored.filter { OwnerEmails.inDomains(it, call.allowedDomains) && OwnerEmails.inDomains(it, call.serverCeilingDomains) }
        val removed = (stored - kept.toSet()).map(OwnerEmails::domainOf).toSortedSet().toList()
        return RecipientView(kept, kept.isEmpty(), removed)
    }

    /** The comma separated column as a list. */
    fun storedRecipients(repo: GithubRepository): List<String> =
        repo.recipients.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }

    /** Source and confidence of each stored recipient, from [rows] (the repository's contacts, one batch read). */
    fun detailsOf(repo: GithubRepository, rows: List<GithubRepoContact>): List<RecipientDetail> {
        val ordered = currentContacts(repo, rows)
        val manual = OwnerEmails.normalize(repo.ownerEmail)
        return storedRecipients(repo).map { email ->
            if (email == manual) return@map RecipientDetail(email, "MANUAL", "AUTHORITATIVE")
            val hit = ordered.firstOrNull { it.email == email }
            if (hit != null) RecipientDetail(email, hit.source, hit.confidence) else RecipientDetail(email, "ORG_MAPPING", "MEDIUM")
        }
    }

    /**
     * Recomputes and stores the recipients of one repository from its stored contacts. False when the
     * repository does not exist, or when nothing was ever resolved for it (no discovery, no contacts, no
     * manual owner) and [force] is false: the recipients carried over by the migration then stay.
     */
    @Transactional
    open fun recompute(repositoryId: Long, force: Boolean = false): Boolean {
        val repo = repositories.findById(repositoryId).orElse(null) ?: return false
        val rows = contacts.findByGithubRepositoryId(repositoryId)
        if (!force && repo.ownerDiscoveredAt == null && rows.isEmpty() && OwnerEmails.normalize(repo.ownerEmail) == null) return false
        val selection = select(repo, rows)
        applyTo(repo, selection.recipients)
        repositories.update(repo)
        log.debug("Recipients of repository {} recomputed: {} recipient(s)", repositoryId, selection.recipients.size)
        return true
    }

    /**
     * Sets or clears the manual owner (`owner_email`, AUTHORITATIVE) and recomputes the recipients.
     * Null when the repository does not exist; [IllegalArgumentException] for an invalid address.
     */
    @Transactional
    open fun setManualOwner(repositoryId: Long, email: String?, actor: String): GithubRepository? {
        val repo = repositories.findById(repositoryId).orElse(null) ?: return null
        val clean = email?.trim()?.takeIf { it.isNotBlank() }
        require(clean == null || EmailAddressValidator.isValidRecipient(clean)) { "Invalid email address" }
        repo.ownerEmail = clean?.lowercase()
        val saved = repositories.update(repo)
        recompute(repositoryId, force = true)
        log.info(
            "AUDIT: operation=GITHUB_OWNER_EMAIL_SET, actor={}, repository={}, domain={}, outcome=SUCCESS",
            actor.replace(Regex("[\\p{Cntrl}]"), " "), saved.fullName, saved.ownerEmail?.substringAfterLast('@') ?: "(none)"
        )
        return saved
    }

    /** Selection over manual, confirmed and current suggested contacts; nothing else counts. */
    fun select(repo: GithubRepository, rows: List<GithubRepoContact>): GithubOwnerResolver.Selection =
        GithubOwnerResolver.selectRecipients(currentContacts(repo, rows), settings.resolverConfig().maxRecipients, RecipientCall())

    /** Writes [recipients] onto [repo] (not saved). */
    fun applyTo(repo: GithubRepository, recipients: List<String>) {
        repo.recipients = recipients.joinToString(",").takeIf { it.isNotEmpty() }
        repo.unowned = recipients.isEmpty()
        repo.recipientsResolvedAt = Instant.now()
    }

    /** Manual owner, confirmed contacts and suggestions seen in the last discovery, ordered by the contract. */
    fun currentContacts(repo: GithubRepository, rows: List<GithubRepoContact>): List<ResolvedContact> {
        val discovered = repo.ownerDiscoveredAt
        val manual = OwnerEmails.normalize(repo.ownerEmail)?.let {
            ResolvedContact("MANUAL", "AUTHORITATIVE", it, "", OwnerContract.EVIDENCE_MANUAL)
        }
        val stored = rows.filter { it.email.isNotEmpty() && it.status != GithubContactStatus.REJECTED }
            .filter { it.status == GithubContactStatus.CONFIRMED || (discovered != null && !it.lastSeenAt.isBefore(discovered)) }
            .map {
                if (it.status == GithubContactStatus.CONFIRMED) {
                    ResolvedContact(it.source.name, GithubContactConfidence.AUTHORITATIVE.name, it.email, it.githubLogin, OwnerContract.EVIDENCE_CONFIRMED)
                } else ResolvedContact(it.source.name, it.confidence.name, it.email, it.githubLogin, it.evidenceKey)
            }
        return (listOfNotNull(manual) + stored).sortedWith(GithubOwnerResolver.CONTACT_ORDER)
    }
}
