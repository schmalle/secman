package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.GithubCollectorReport
import com.secman.dto.DependabotCollectorDto
import com.secman.domain.GithubImportRun
import com.secman.domain.GithubImportStatus
import com.secman.domain.GithubImportTrigger
import com.secman.domain.GithubRepository
import com.secman.domain.IntegrationScanner
import com.secman.repository.GithubCollectorReportRepository
import com.secman.repository.GithubImportRunRepository
import com.secman.repository.GithubRepositoryRepository
import jakarta.inject.Singleton
import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import jakarta.transaction.Transactional
import java.time.Instant
import java.time.temporal.ChronoUnit

/** What one repository of a page turned into. */
enum class CollectedStatus { ACCEPTED, DUPLICATE }

/** The outcome of one repository write and the id of its row (null for a replayed page). */
class CollectedStored(val status: CollectedStatus, val repositoryId: Long?)

/** The page-level facts every per-repository write needs. */
class CollectorPage(val scannerId: Long, val instance: String, val collectedAt: Instant, val runId: Long)

/** Totals added to the run by one page. */
class RunDelta(val seen: Int, val ok: Int, val failed: Int, val removed: Int, val alertsOpen: Int, val errors: List<String>)

/**
 * The database side of the collector endpoint. Every method is one short transaction and none of them performs
 * outbound I/O (the collector already read GitHub), so there is nothing to hold a connection across.
 */
@Singleton
open class GithubCollectorStore(
    private val entityManager: EntityManager,
    private val runs: GithubImportRunRepository,
    private val reports: GithubCollectorReportRepository,
    private val repositories: GithubRepositoryRepository,
    private val importer: GithubRepoImportService,
    private val mapper: ObjectMapper
) {
    @Transactional
    open fun scanner(id: Long): IntegrationScanner? = entityManager.find(IntegrationScanner::class.java, id)

    @Transactional
    open fun findRun(scannerId: Long, collectedAt: Instant): GithubImportRun? =
        runs.findByCollectorScannerIdAndCollectedAt(scannerId, collectedAt).orElse(null)

    /** Creates the run of (scanner, collectedAt); the unique key makes a concurrent second creator fail, which the caller turns into [findRun]. */
    @Transactional
    open fun createRun(scannerId: Long, collectedAt: Instant, actor: String): GithubImportRun {
        val now = Instant.now()
        return runs.save(GithubImportRun(
            trigger = GithubImportTrigger.COLLECTOR, actor = actor.take(255), startedAt = now, finishedAt = now,
            status = GithubImportStatus.SUCCESS, collectorScannerId = scannerId, collectedAt = collectedAt
        ))
    }

    /** True when this repository was already reported at this `collectedAt`. */
    @Transactional
    open fun isReported(page: CollectorPage, githubRepoId: Long): Boolean =
        reports.existsByScannerIdAndInstanceAndCollectedAtAndGithubRepoId(page.scannerId, page.instance, page.collectedAt, githubRepoId)

    /**
     * Writes one repository and its report row in one transaction. A replay finds the report row and writes
     * nothing; a stored repository newer than `collectedAt` is left alone and also counts as a duplicate.
     */
    @Transactional
    open fun storeRepo(page: CollectorPage, repo: ValidatedCollectedRepo): CollectedStored {
        if (isReported(page, repo.githubRepoId)) return CollectedStored(CollectedStatus.DUPLICATE, null)
        val result = importer.persistCollected(
            GithubCollectorMapping.repoDto(repo), GithubCollectorMapping.counts(repo), page.collectedAt,
            page.instance, page.scannerId, repo.alertsStatus
        )
        reports.save(GithubCollectorReport(
            scannerId = page.scannerId, instance = page.instance, collectedAt = page.collectedAt,
            githubRepoId = repo.githubRepoId, ownerLogin = repo.owner, runId = page.runId
        ))
        val stale = result.outcome == GithubRepoImportService.CollectedOutcome.STALE
        return CollectedStored(if (stale) CollectedStatus.DUPLICATE else CollectedStatus.ACCEPTED, result.repositoryId)
    }

    @Transactional
    open fun repositoriesByIds(ids: Collection<Long>): List<GithubRepository> =
        ids.chunked(CHUNK).flatMap { repositories.findByIdIn(it) }

    /** Adds one page's totals to the run row (locked, so concurrent pages do not lose updates) and sets its status. */
    @Transactional
    open fun addToRun(runId: Long, delta: RunDelta): GithubImportRun {
        val run = entityManager.find(GithubImportRun::class.java, runId, LockModeType.PESSIMISTIC_WRITE)
        run.reposSeen += delta.seen
        run.reposOk += delta.ok
        run.reposFailed += delta.failed
        run.reposRemoved += delta.removed
        run.alertsOpen += delta.alertsOpen
        run.finishedAt = Instant.now()
        run.status = when {
            run.reposFailed > 0 && run.reposOk == 0 -> GithubImportStatus.FAILURE
            run.reposFailed > 0 -> GithubImportStatus.PARTIAL
            else -> GithubImportStatus.SUCCESS
        }
        if (delta.errors.isNotEmpty()) run.errors = mergeErrors(run.errors, delta.errors)
        return runs.update(run)
    }

    /**
     * Marks the collector's repositories that this run did not report as removed: same scanner, source COLLECTOR,
     * an owner login the run reported for, not reported at [collectedAt]. APP and WEBHOOK rows never match.
     */
    @Transactional
    open fun removeUnreported(scannerId: Long, instance: String, collectedAt: Instant): Int {
        val owners = reports.findOwnerLogins(scannerId, instance, collectedAt)
        if (owners.isEmpty()) return 0
        val now = Instant.now()
        return owners.chunked(CHUNK).sumOf { repositories.markCollectorUnreportedRemoved(scannerId, instance, it, collectedAt, now) }
    }

    /** R32: every DEPENDABOT_COLLECTOR scanner with its newest run and active repository count, in three queries. */
    @Transactional
    open fun collectors(): List<DependabotCollectorDto> {
        val scanners = entityManager.createQuery("FROM IntegrationScanner s WHERE s.source = :kind ORDER BY s.id", IntegrationScanner::class.java)
            .setParameter("kind", COLLECTOR_KIND).setMaxResults(MAX_COLLECTORS).resultList
        if (scanners.isEmpty()) return emptyList()
        val ids = scanners.map { it.id!! }
        val latest = entityManager.createQuery(
            "SELECT r FROM GithubImportRun r WHERE r.collectorScannerId IN :ids AND r.collectedAt = " +
                "(SELECT MAX(r2.collectedAt) FROM GithubImportRun r2 WHERE r2.collectorScannerId = r.collectorScannerId)", GithubImportRun::class.java
        ).setParameter("ids", ids).resultList.associateBy { it.collectorScannerId }
        val counts = entityManager.createQuery(
            "SELECT r.collectorScannerId, COUNT(r) FROM GithubRepository r WHERE r.collectorScannerId IN :ids AND r.source = 'COLLECTOR' " +
                "AND r.removedAt IS NULL GROUP BY r.collectorScannerId", Array<Any>::class.java
        ).setParameter("ids", ids).resultList.associate { (it[0] as Long) to (it[1] as Long) }
        return scanners.map { s ->
            val run = latest[s.id]
            DependabotCollectorDto(
                s.id!!, s.name, s.githubInstance, s.enabled, s.serviceUserId, run?.finishedAt, run?.collectedAt, run?.id,
                run?.status?.name, run?.reposSeen ?: 0, counts[s.id] ?: 0L
            )
        }
    }

    @Transactional
    open fun purgeOldReports(now: Instant = Instant.now()): Int = reports.deleteOlderThan(now.minus(REPORT_RETENTION_DAYS, ChronoUnit.DAYS))

    private fun mergeErrors(existing: String?, added: List<String>): String {
        val old = try { existing?.let { mapper.readValue(it, Array<String>::class.java).toList() } } catch (_: Exception) { null } ?: emptyList()
        return mapper.writeValueAsString((old + added).take(MAX_ERRORS))
    }

    companion object {
        const val COLLECTOR_KIND = "DEPENDABOT_COLLECTOR"
        const val REPORT_RETENTION_DAYS = 14L
        private const val MAX_COLLECTORS = 100
        private const val CHUNK = 200
        private const val MAX_ERRORS = 50
    }
}

/** Mapping of validated collector data onto the types the shared persist path takes. */
object GithubCollectorMapping {
    fun repoDto(r: ValidatedCollectedRepo) = GithubAppClientService.GithubRepoDto(
        r.githubRepoId, r.name, r.owner, r.fullName, r.htmlUrl, r.archived, r.visibility, r.defaultBranch, r.pushedAt
    )

    /** Only an OK status carries counts and alerts; every other status is stored as a status alone. */
    fun counts(r: ValidatedCollectedRepo): GithubAppClientService.SeverityCounts = when (r.alertsStatus) {
        com.secman.domain.AlertsStatus.READ_OK -> GithubAppClientService.SeverityCounts(
            r.critical, r.high, r.medium, r.low, alerts = r.alerts.map(::alert)
        )
        com.secman.domain.AlertsStatus.DISABLED -> GithubAppClientService.SeverityCounts(disabled = true, outcome = GithubResponseClass.DISABLED)
        com.secman.domain.AlertsStatus.FORBIDDEN -> GithubAppClientService.SeverityCounts(outcome = GithubResponseClass.FORBIDDEN, detail = DETAIL)
        else -> GithubAppClientService.SeverityCounts(outcome = GithubResponseClass.ERROR, detail = DETAIL)
    }

    private fun alert(a: ValidatedCollectedAlert) = GithubAppClientService.AlertDto(
        a.number, a.packageName, a.ecosystem, a.manifestPath, a.severity, a.ghsaId, a.cveId, null,
        a.vulnerableVersionRange, a.firstPatchedVersion, a.htmlUrl, a.createdAt, null
    )

    private const val DETAIL = "reported by the collector"
}
