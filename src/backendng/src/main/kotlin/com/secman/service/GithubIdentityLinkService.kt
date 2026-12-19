package com.secman.service

import com.secman.domain.GithubIdentityLink
import com.secman.domain.GithubIdentitySource
import com.secman.repository.GithubIdentityLinkRepository
import com.secman.repository.UserRepository
import com.secman.util.EmailAddressValidator
import io.micronaut.context.annotation.Value
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import io.micronaut.serde.annotation.Serdeable
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.slf4j.LoggerFactory
import java.net.URI
import java.time.Instant

/** An identity link as REST, MCP and the UI read it. */
@Serdeable
data class GithubIdentityLinkDto(
    val linkId: Long,
    val instance: String,
    val login: String,
    val githubUserId: Long?,
    val email: String,
    val userId: Long?,
    val source: String,
    val createdBy: String?,
    val updatedAt: Instant
)

/** One row of a CSV or MCP import. */
@Serdeable
data class GithubIdentityRow(val instance: String? = null, val login: String? = null, val email: String? = null)

/** Outcome of an import: rows created, updated, rejected, and the first rejection reasons. */
@Serdeable
data class GithubIdentityImportResult(val created: Int, val updated: Int, val skipped: Int, val errors: List<String>)

/**
 * GitHub login to verified e-mail links (design section 5.4). Only verified sources are stored: the
 * GitHub sign-in of a SecMan user (OAUTH), an admin entry (MANUAL), SCIM and signature-verified commits.
 * Every address must pass `secman.github.owner-discovery.trusted-email-domains` when it is set.
 */
@Singleton
open class GithubIdentityLinkService(
    private val links: GithubIdentityLinkRepository,
    private val users: UserRepository,
    private val settings: GithubOwnerDiscoverySettings,
    @Value("\${secman.github.allowed-api-hosts:api.github.com}") private val allowedApiHosts: String,
    @Value("\${secman.github.private-api-hosts:}") private val privateApiHosts: String
) {
    private val log = LoggerFactory.getLogger(GithubIdentityLinkService::class.java)

    /** The input is not acceptable; the message is safe to show to the caller. */
    class InvalidIdentityException(message: String) : IllegalArgumentException(message)

    /** The identity link does not exist. */
    class NotFoundException(id: Long) : NoSuchElementException("Identity link $id not found")

    /** One page of links, optionally filtered by login or e-mail text; the sort is fixed. */
    @Transactional
    open fun list(search: String?, pageable: Pageable): Page<GithubIdentityLinkDto> {
        val paging = Pageable.from(pageable.number.coerceAtLeast(0), pageable.size.coerceIn(1, MAX_PAGE), SORT)
        val term = search?.trim()?.takeIf { it.isNotEmpty() }
        val page = if (term == null) links.findAll(paging)
        else links.findByGithubLoginContainsIgnoreCaseOrEmailContainsIgnoreCase(term, term, paging)
        return page.map(::toDto)
    }

    /** Creates or updates the MANUAL link of (instance, login). */
    @Transactional
    open fun createManual(instance: String, login: String, email: String, actor: String): GithubIdentityLinkDto {
        val (host, name, address) = validate(instance, login, email)
        val row = links.findByGithubInstanceAndGithubLoginAndSource(host, name, GithubIdentitySource.MANUAL)
            ?: GithubIdentityLink(githubInstance = host, githubLogin = name, source = GithubIdentitySource.MANUAL)
        row.email = address
        row.userId = users.findByEmailIgnoreCase(address).map { it.id }.orElse(null)
        row.createdBy = actor
        row.updatedAt = Instant.now()
        val saved = if (row.id == null) links.save(row) else links.update(row)
        log.info("AUDIT: operation=GITHUB_IDENTITY_LINK_SET, actor={}, instance={}, login={}, domain={}, outcome=SUCCESS", actor, host, name, OwnerEmails.domainOf(address))
        return toDto(saved)
    }

    /** Validates every row (at most [MAX_IMPORT_ROWS]) and stores the valid ones; the errors name the row number. */
    open fun importRows(rows: List<GithubIdentityRow>, actor: String, maxRows: Int = MAX_IMPORT_ROWS): GithubIdentityImportResult {
        if (rows.size > maxRows) throw InvalidIdentityException("At most $maxRows rows per import")
        var created = 0
        var updated = 0
        val errors = mutableListOf<String>()
        rows.forEachIndexed { index, row ->
            try {
                val existed = existsManual(row)
                createManual(row.instance.orEmpty(), row.login.orEmpty(), row.email.orEmpty(), actor)
                if (existed) updated++ else created++
            } catch (e: InvalidIdentityException) {
                errors.add("Row ${index + 1}: ${e.message}")
            }
        }
        log.info("AUDIT: operation=GITHUB_IDENTITY_LINK_IMPORT, actor={}, rows={}, created={}, updated={}, rejected={}, outcome=SUCCESS", actor, rows.size, created, updated, errors.size)
        return GithubIdentityImportResult(created, updated, errors.size, errors.take(MAX_REPORTED_ERRORS))
    }

    private fun existsManual(row: GithubIdentityRow): Boolean = try {
        val (host, name, _) = validate(row.instance.orEmpty(), row.login.orEmpty(), row.email.orEmpty())
        links.findByGithubInstanceAndGithubLoginAndSource(host, name, GithubIdentitySource.MANUAL) != null
    } catch (e: InvalidIdentityException) {
        false
    }

    /** Deletes a link and audits who did it; [NotFoundException] when it does not exist. */
    @Transactional
    open fun delete(id: Long, actor: String) {
        val row = links.findById(id).orElseThrow { NotFoundException(id) }
        links.delete(row)
        log.info("AUDIT: operation=GITHUB_IDENTITY_LINK_DELETE, actor={}, instance={}, login={}, source={}, outcome=SUCCESS", actor, row.githubInstance, row.githubLogin, row.source)
    }

    /** The links of the given logins on one instance, for the resolver (one query). */
    @Transactional
    open fun forLogins(instance: String, logins: Collection<String>): List<GithubIdentityLink> =
        if (logins.isEmpty()) emptyList() else links.findByGithubInstanceAndGithubLoginIn(instance, logins.map { it.lowercase() }.distinct())

    /**
     * Stores or refreshes SCIM or signed-commit links in one batch: [entries] are (login, e-mail, GitHub id).
     * Addresses that are invalid or outside the trusted domains are ignored, never stored.
     */
    @Transactional
    open fun upsertDerived(instance: String, source: GithubIdentitySource, entries: List<Triple<String, String, Long?>>): Int {
        val usable = entries.mapNotNull { (login, email, id) ->
            val address = OwnerEmails.normalize(email)
            if (address == null || !trusted(address) || !GithubNames.isValidOwner(login)) null else Triple(login.lowercase(), address, id)
        }.distinctBy { it.first }
        if (usable.isEmpty()) return 0
        val existing = links.findByGithubInstanceAndGithubLoginIn(instance, usable.map { it.first })
            .filter { it.source == source }.associateBy { it.githubLogin }
        val now = Instant.now()
        val changed = usable.mapNotNull { (login, email, id) ->
            val row = existing[login]
            when {
                row == null -> GithubIdentityLink(githubInstance = instance, githubLogin = login, githubUserId = id, email = email, source = source, updatedAt = now)
                row.email != email || (id != null && row.githubUserId != id) -> row.also { it.email = email; it.githubUserId = id ?: it.githubUserId; it.updatedAt = now }
                else -> null
            }
        }
        val (fresh, old) = changed.partition { it.id == null }
        if (fresh.isNotEmpty()) links.saveAll(fresh)
        if (old.isNotEmpty()) links.updateAll(old)
        return changed.size
    }

    /**
     * Called after a GitHub sign-in: remembers who the GitHub account belongs to. Failures are logged and
     * never reach the login. [userInfoUrl] must be the user endpoint of a configured GitHub API host.
     */
    @Transactional
    open fun recordOAuthLogin(userInfoUrl: String?, githubId: String, login: String?, secmanUserId: Long?, secmanEmail: String?) {
        try {
            val host = instanceOf(userInfoUrl) ?: return
            val id = githubId.toLongOrNull()
            val name = login?.lowercase()?.takeIf { GithubNames.isValidOwner(it) }
            val email = OwnerEmails.normalize(secmanEmail)?.takeIf { trusted(it) && EmailAddressValidator.isValidRecipient(it) }
            if (id == null || name == null || email == null) {
                log.info("GitHub identity link skipped for a sign-in on {} (missing id, login or trusted address)", host)
                return
            }
            val row = links.findByGithubInstanceAndGithubUserIdAndSource(host, id, GithubIdentitySource.OAUTH)
                ?: links.findByGithubInstanceAndGithubLoginAndSource(host, name, GithubIdentitySource.OAUTH)
                ?: GithubIdentityLink(githubInstance = host, source = GithubIdentitySource.OAUTH)
            row.githubLogin = name
            row.githubUserId = id
            row.email = email
            row.userId = secmanUserId
            row.updatedAt = Instant.now()
            if (row.id == null) links.save(row) else links.update(row)
            log.info("AUDIT: operation=GITHUB_IDENTITY_LINK_OAUTH, actor={}, instance={}, login={}, outcome=SUCCESS", secmanUserId, host, name)
        } catch (e: Exception) {
            log.warn("Could not record the GitHub identity link of a sign-in: {}", e.javaClass.simpleName)
        }
    }

    /** Web host of the GitHub deployment behind a user-info URL, or null when it is not a configured GitHub API user endpoint. */
    open fun instanceOf(userInfoUrl: String?): String? {
        val uri = try { URI(userInfoUrl.orEmpty().trim()) } catch (e: Exception) { return null }
        val host = uri.host?.lowercase() ?: return null
        val known = (allowedApiHosts.split(',') + privateApiHosts.split(',')).map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val isUserEndpoint = uri.scheme.equals("https", ignoreCase = true) && uri.path?.trimEnd('/')?.endsWith("/user") == true
        return if (isUserEndpoint && host in known) GithubInstances.hostFor(userInfoUrl!!.trim()) else null
    }

    private fun trusted(email: String): Boolean = OwnerEmails.inDomains(email, settings.trustedEmailDomains().ifEmpty { null })

    private fun validate(instance: String, login: String, email: String): Triple<String, String, String> {
        val host = instance.trim().lowercase()
        if (!HOST.matches(host)) throw InvalidIdentityException("instance must be a GitHub web host such as github.com")
        val name = login.trim().lowercase()
        if (!GithubNames.isValidOwner(name)) throw InvalidIdentityException("login is not a valid GitHub login")
        val address = OwnerEmails.normalize(email)
        if (address == null || !EmailAddressValidator.isValidRecipient(address)) throw InvalidIdentityException("email is not a valid address")
        if (!trusted(address)) throw InvalidIdentityException("email domain is not in the trusted domains")
        return Triple(host, name, address)
    }

    private fun toDto(row: GithubIdentityLink) = GithubIdentityLinkDto(
        row.id!!, row.githubInstance, row.githubLogin, row.githubUserId, row.email, row.userId, row.source.name, row.createdBy, row.updatedAt
    )

    companion object {
        const val MAX_IMPORT_ROWS = 1000
        const val MAX_CSV_ROWS = 5000
        private const val MAX_REPORTED_ERRORS = 50
        private const val MAX_PAGE = 200
        private val HOST = Regex("^[a-z0-9]([a-z0-9.-]*[a-z0-9])?(:[0-9]{1,5})?$")
        private val SORT = Sort.of(Sort.Order.asc("githubLogin"), Sort.Order.asc("id"))
    }
}
