package com.secman.service

import com.secman.domain.AlertsStatus
import com.secman.domain.GithubContactStatus
import com.secman.domain.GithubRepoContact
import com.secman.domain.GithubRepository
import com.secman.repository.GithubRepoContactRepository
import com.secman.repository.GithubRepoAlertExceptionRepository
import com.secman.repository.GithubRepoDependabotAlertRepository
import com.secman.repository.GithubRepositoryRepository
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import io.micronaut.serde.annotation.Serdeable
import io.micronaut.transaction.annotation.Transactional
import jakarta.inject.Singleton
import java.time.Instant

/** The alert exception currently in force for a repository. */
@Serdeable
data class GithubActiveExceptionDto(
    /** Exception id. */
    val id: Long,
    val reason: String,
    val expirationDate: Instant?,
    val createdBy: String,
    val createdAt: Instant
)

/** The best candidate an admin has not decided on yet (shown on unowned repositories). */
@Serdeable
data class GithubSuggestionDto(
    val contactId: Long,
    val email: String,
    val login: String,
    val source: String,
    val confidence: String,
    val evidence: String?
)

/** A repository as the UI, REST and MCP read it. */
@Serdeable
data class GithubRepositoryDto(
    /** secman repository id (not GitHub's numeric id, which is [githubRepoId]). */
    val id: Long,
    val githubRepoId: Long,
    val githubInstance: String,
    val name: String,
    val owner: String,
    val fullName: String,
    val htmlUrl: String?,
    /** The manual override; the effective recipients are in [recipients]. */
    val ownerEmail: String?,
    /** Effective recipients with the source and confidence behind each. */
    val recipients: List<RecipientDetail>,
    val unowned: Boolean,
    /** A configured owner custom property exists but holds no valid address. */
    val ownerPropertyInvalid: Boolean,
    val ownerDiscoveredAt: Instant?,
    val bestSuggestion: GithubSuggestionDto?,
    val criticalCount: Int,
    val highCount: Int,
    val mediumCount: Int,
    val lowCount: Int,
    val alertsStatus: String,
    val lastAlertsOkAt: Instant?,
    val lastImportError: String?,
    val lastImportAt: Instant?,
    val lastHighCriticalFindingAt: Instant?,
    val lastSeenAt: Instant?,
    val removedAt: Instant?,
    val archived: Boolean,
    val visibility: String?,
    val defaultBranch: String?,
    val pushedAt: Instant?,
    val githubConnectionId: Long?,
    val installationId: String?,
    val activeException: GithubActiveExceptionDto?
)

/** One open Dependabot alert of a repository. */
@Serdeable
data class GithubRepoAlertDto(
    /** Alert row id. */
    val id: Long,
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
    val alertUpdatedAt: Instant?,
    val firstSeenAt: Instant?
)

/** Totals of one GitHub instance inside [GithubSummaryDto]. */
@Serdeable
data class GithubInstanceSummaryDto(
    val instance: String,
    val repositories: Long,
    val critical: Long,
    val high: Long,
    val medium: Long,
    val low: Long,
    val unowned: Long
)

/** Totals per instance and severity (`GET /api/github/summary`, MCP `get_github_summary`). */
@Serdeable
data class GithubSummaryDto(
    val repositories: Long,
    val critical: Long,
    val high: Long,
    val medium: Long,
    val low: Long,
    val unowned: Long,
    val repositoriesNotOk: Long,
    val instances: List<GithubInstanceSummaryDto>
)

/** Filters of the repository list; blank values mean "any". */
data class GithubRepositoryFilter(
    val instance: String? = null,
    val status: String? = null,
    val unowned: Boolean = false,
    val minSeverity: String? = null,
    val search: String? = null,
    val includeRemoved: Boolean = false
)

/**
 * Read side of the GitHub repository inventory, shared by the REST controller and the MCP tools so
 * both apply the same filters, paging caps and sort allowlist. Reads are paged at the query.
 */
@Singleton
open class GithubRepositoryQueryService(
    private val repositories: GithubRepositoryRepository,
    private val exceptions: GithubRepoAlertExceptionRepository,
    private val alerts: GithubRepoDependabotAlertRepository,
    private val contacts: GithubRepoContactRepository,
    private val recipients: GithubRepoRecipientService
) {
    /** The filter value is not one of the allowed values. */
    class InvalidFilterException(message: String) : IllegalArgumentException(message)

    /** One page of repositories matching [filter]; throws [InvalidFilterException] for an unknown status or severity. */
    @Transactional(readOnly = true)
    open fun search(filter: GithubRepositoryFilter, pageable: Pageable): Page<GithubRepositoryDto> {
        val status = filter.status?.trim()?.uppercase().orEmpty()
        if (status.isNotEmpty() && status !in AlertsStatus.ALL) {
            throw InvalidFilterException("status must be one of ${AlertsStatus.ALL.sorted().joinToString()}")
        }
        val rank = severityRank(filter.minSeverity)
        val term = filter.search?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val page = repositories.search(
            instance = filter.instance?.trim()?.lowercase().orEmpty(),
            status = status,
            unownedOnly = filter.unowned,
            minSeverityRank = rank,
            search = term?.let { "%${escapeLike(it)}%" } ?: "",
            includeRemoved = filter.includeRemoved,
            pageable = safePageable(pageable)
        )
        val now = Instant.now()
        val ids = page.content.map { it.id!! }
        val byRepo = exceptions.findByGithubRepositoryIdIn(ids).groupBy { it.githubRepositoryId }
        val contactsByRepo = if (ids.isEmpty()) emptyMap() else contacts.findByGithubRepositoryIdIn(ids).groupBy { it.githubRepositoryId }
        return page.map { repo ->
            toDto(repo, byRepo[repo.id!!]?.filter { it.isActive(now) }?.maxByOrNull { it.createdAt }, contactsByRepo[repo.id!!].orEmpty())
        }
    }

    /** One repository with its active alert exception, or null. */
    @Transactional(readOnly = true)
    open fun get(id: Long): GithubRepositoryDto? {
        val repo = repositories.findById(id).orElse(null) ?: return null
        val active = exceptions.findByGithubRepositoryId(id).filter { it.isActive(Instant.now()) }.maxByOrNull { it.createdAt }
        return toDto(repo, active, contacts.findByGithubRepositoryId(id))
    }

    /** Open alerts of one repository, optionally one severity; null when the repository does not exist. */
    @Transactional(readOnly = true)
    open fun alertsOf(repositoryId: Long, severity: String? = null): List<GithubRepoAlertDto>? {
        if (repositories.findById(repositoryId).isEmpty) return null
        val level = severity?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (level != null && level !in SEVERITIES) {
            throw InvalidFilterException("severity must be one of ${SEVERITIES.joinToString()}")
        }
        val rows = if (level == null) alerts.findByGithubRepositoryId(repositoryId)
        else alerts.findByGithubRepositoryIdAndSeverityIgnoreCase(repositoryId, level)
        return rows.map {
            GithubRepoAlertDto(
                id = it.id!!, alertNumber = it.alertNumber, packageName = it.packageName, ecosystem = it.ecosystem,
                manifestPath = it.manifestPath, severity = it.severity, ghsaId = it.ghsaId, cveId = it.cveId,
                summary = it.summary, vulnerableVersionRange = it.vulnerableVersionRange,
                firstPatchedVersion = it.firstPatchedVersion, htmlUrl = it.htmlUrl,
                alertUpdatedAt = it.alertUpdatedAt, firstSeenAt = it.firstSeenAt
            )
        }
    }

    /** Totals per instance and severity, summed from one scalar query per metric and instance. */
    @Transactional(readOnly = true)
    open fun summary(): GithubSummaryDto {
        val perInstance = repositories.findActiveInstances().map {
            GithubInstanceSummaryDto(
                instance = it,
                repositories = repositories.countActiveByInstance(it),
                critical = repositories.sumCriticalByInstance(it),
                high = repositories.sumHighByInstance(it),
                medium = repositories.sumMediumByInstance(it),
                low = repositories.sumLowByInstance(it),
                unowned = repositories.countUnownedByInstance(it)
            )
        }
        return GithubSummaryDto(
            repositories = perInstance.sumOf { it.repositories },
            critical = perInstance.sumOf { it.critical },
            high = perInstance.sumOf { it.high },
            medium = perInstance.sumOf { it.medium },
            low = perInstance.sumOf { it.low },
            unowned = perInstance.sumOf { it.unowned },
            repositoriesNotOk = repositories.countNotOk(),
            instances = perInstance
        )
    }

    private fun bestSuggestion(repo: GithubRepository, rows: List<GithubRepoContact>, taken: Set<String>): GithubSuggestionDto? {
        val discovered = repo.ownerDiscoveredAt ?: return null
        return rows.filter { it.status == GithubContactStatus.SUGGESTED && it.email.isNotEmpty() && it.email !in taken && !it.lastSeenAt.isBefore(discovered) }
            .minWithOrNull(Comparator { a, b -> GithubOwnerResolver.CONTACT_ORDER.compare(rank(a), rank(b)) })
            ?.let { GithubSuggestionDto(it.id!!, it.email, it.githubLogin, it.source.name, it.confidence.name, it.evidence) }
    }

    private fun rank(c: GithubRepoContact) = ResolvedContact(c.source.name, c.confidence.name, c.email, c.githubLogin, c.evidenceKey)

    private fun toDto(repo: GithubRepository, exception: com.secman.domain.GithubRepoAlertException?, rows: List<GithubRepoContact>): GithubRepositoryDto {
        val details = recipients.detailsOf(repo, rows)
        return toDto(repo, exception, details, bestSuggestion(repo, rows, details.map { it.email }.toSet()))
    }

    private fun toDto(
        repo: GithubRepository, exception: com.secman.domain.GithubRepoAlertException?,
        details: List<RecipientDetail>, suggestion: GithubSuggestionDto?
    ) = GithubRepositoryDto(
        id = repo.id!!, githubRepoId = repo.githubRepoId, githubInstance = repo.githubInstance, name = repo.name,
        owner = repo.owner, fullName = repo.fullName, htmlUrl = repo.htmlUrl, ownerEmail = repo.ownerEmail,
        recipients = details, unowned = repo.unowned, ownerPropertyInvalid = repo.ownerPropertyInvalid,
        ownerDiscoveredAt = repo.ownerDiscoveredAt, bestSuggestion = suggestion,
        criticalCount = repo.criticalCount, highCount = repo.highCount, mediumCount = repo.mediumCount, lowCount = repo.lowCount,
        alertsStatus = repo.alertsStatus, lastAlertsOkAt = repo.lastAlertsOkAt, lastImportError = repo.lastImportError,
        lastImportAt = repo.lastImportAt, lastHighCriticalFindingAt = repo.lastHighCriticalFindingAt,
        lastSeenAt = repo.lastSeenAt, removedAt = repo.removedAt, archived = repo.archived, visibility = repo.visibility,
        defaultBranch = repo.defaultBranch, pushedAt = repo.pushedAt, githubConnectionId = repo.githubConnectionId,
        installationId = repo.installationId,
        activeException = exception?.let {
            GithubActiveExceptionDto(it.id!!, it.reason, it.expirationDate, it.createdBy, it.createdAt)
        }
    )

    /** Page size capped at 200 and the sort limited to a closed set of columns (default: most severe first). */
    internal fun safePageable(pageable: Pageable): Pageable {
        val size = pageable.size.let { if (it <= 0) DEFAULT_PAGE_SIZE else it.coerceAtMost(MAX_PAGE_SIZE) }
        val orders = pageable.sort.orderBy.filter { it.property in SORTABLE }
        val sort = if (orders.isEmpty()) DEFAULT_SORT else Sort.of(orders)
        return Pageable.from(pageable.number.coerceAtLeast(0), size, sort)
    }

    private fun escapeLike(term: String): String = term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    companion object {
        const val DEFAULT_PAGE_SIZE = 50
        const val MAX_PAGE_SIZE = 200
        val SEVERITIES = listOf("critical", "high", "medium", "low")
        val SORTABLE = setOf(
            "fullName", "owner", "githubInstance", "criticalCount", "highCount", "mediumCount", "lowCount",
            "alertsStatus", "lastImportAt", "lastSeenAt", "pushedAt"
        )
        val DEFAULT_SORT: Sort = Sort.of(
            Sort.Order.desc("criticalCount"), Sort.Order.desc("highCount"), Sort.Order.asc("fullName")
        )

        /** 0 for no filter, else 1 (low) .. 4 (critical); anything else is rejected. */
        fun severityRank(severity: String?): Int = when (severity?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }) {
            null -> 0
            "low" -> 1
            "medium" -> 2
            "high" -> 3
            "critical" -> 4
            else -> throw InvalidFilterException("minSeverity must be one of ${SEVERITIES.joinToString()}")
        }
    }
}
