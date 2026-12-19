package com.secman.service

import com.secman.domain.GithubRepoAlertException
import com.secman.repository.GithubRepoAlertExceptionRepository
import com.secman.repository.GithubRepositoryRepository
import com.secman.util.EmailAddressValidator
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import io.micronaut.serde.annotation.Serdeable
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.time.Instant

/** An alert exception with the repository name resolved. */
@Serdeable
data class GithubAlertExceptionView(
    val id: Long,
    val repositoryId: Long,
    val repository: String?,
    val reason: String,
    val expirationDate: Instant?,
    val active: Boolean,
    val createdBy: String,
    val createdAt: Instant
)

/**
 * Alert exceptions for the MCP tools (the REST endpoints R16 and R17 keep their own handlers with the same
 * rules): a repository with an active exception receives no digest, non-decrease or new-critical mail.
 */
@Singleton
open class GithubRepoAlertExceptionService(
    private val exceptions: GithubRepoAlertExceptionRepository,
    private val repositories: GithubRepositoryRepository
) {
    private val log = LoggerFactory.getLogger(GithubRepoAlertExceptionService::class.java)

    /** One page of exceptions, newest first, optionally of one repository; repository names come from one batch read. */
    open fun list(repositoryId: Long?, page: Int, size: Int): List<GithubAlertExceptionView> {
        require(page >= 0 && size in 1..200) { "Invalid page or size" }
        val rows = if (repositoryId != null) exceptions.findByGithubRepositoryId(repositoryId).sortedByDescending { it.id }
        else exceptions.findAll(Pageable.from(page, size, Sort.of(Sort.Order.desc("id")))).content
        val names = repositories.findByIdIn(rows.map { it.githubRepositoryId }.distinct()).associate { it.id!! to it.fullName }
        val now = Instant.now()
        return rows.map { view(it, names[it.githubRepositoryId], now) }
    }

    /** Creates an exception; null when the repository does not exist, [IllegalArgumentException] for bad input. */
    open fun create(repositoryId: Long, reason: String, expirationDate: Instant?, actor: String): GithubAlertExceptionView? {
        val repo = repositories.findById(repositoryId).orElse(null) ?: return null
        require(reason.isNotBlank() && reason.length <= 1024) { "reason is required (at most 1024 characters)" }
        require(expirationDate == null || expirationDate.isAfter(Instant.now())) { "expirationDate must be in the future" }
        val saved = exceptions.save(
            GithubRepoAlertException(githubRepositoryId = repo.id!!, reason = reason.trim(), expirationDate = expirationDate, createdBy = actor, createdAt = Instant.now())
        )
        log.info("AUDIT operation=GITHUB_ALERT_EXCEPTION_CREATE actor={} repository={} outcome=SUCCESS", EmailAddressValidator.sanitizeForEcho(actor), repo.fullName)
        return view(saved, repo.fullName, Instant.now())
    }

    /** Deletes an exception; false when it does not exist. */
    open fun delete(id: Long, actor: String): Boolean {
        val row = exceptions.findById(id).orElse(null) ?: return false
        exceptions.delete(row)
        log.info("AUDIT operation=GITHUB_ALERT_EXCEPTION_DELETE actor={} exceptionId={} outcome=SUCCESS", EmailAddressValidator.sanitizeForEcho(actor), id)
        return true
    }

    private fun view(row: GithubRepoAlertException, name: String?, now: Instant) = GithubAlertExceptionView(
        row.id!!, row.githubRepositoryId, name, row.reason, row.expirationDate, row.isActive(now), row.createdBy, row.createdAt
    )
}
