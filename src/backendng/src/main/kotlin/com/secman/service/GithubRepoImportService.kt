package com.secman.service

import com.secman.domain.AlertsStatus
import com.secman.domain.GithubAppConfig
import com.secman.domain.GithubRepoDependabotAlert
import com.secman.domain.GithubRepoFindingSnapshot
import com.secman.domain.GithubRepository
import com.secman.repository.GithubAppConfigRepository
import com.secman.repository.GithubRepoDependabotAlertRepository
import com.secman.repository.GithubRepoFindingSnapshotRepository
import com.secman.repository.GithubRepositoryRepository
import io.micronaut.context.annotation.Value
import io.micronaut.serde.annotation.Serdeable
import jakarta.inject.Singleton
import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import jakarta.transaction.Transactional
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Imports the repositories of every enabled GitHub App connection into secman: for each connection
 * all (pinned or allowed) installations are listed, each installation's repositories are upserted
 * by (instance, numeric GitHub repo id), and their open Dependabot alerts are counted for all four
 * severities. Organisation installations read one alert stream per organisation
 * (`/orgs/{org}/dependabot/alerts`); user installations, and organisations that answer 403/404,
 * are read per repository.
 *
 * Only a fully classified OK answer replaces a repo's counts, snapshot and alert rows. Disabled,
 * forbidden, failed and rate-limited answers update the repo's status and metadata but leave counts,
 * alerts and snapshots untouched (a missing answer is not zero). A repo that a *complete* listing of
 * its installation no longer contains gets `removedAt`; it is cleared when the repo reappears.
 *
 * Triggered by `POST /api/github/import` (CLI `import-github-repos`, MCP `import_github_repos`, or
 * the UI "Import now" button).
 *
 * The import never writes `ownerEmail` (the manual override); owners are resolved afterwards by the
 * owner discovery, in which an owner mapping is the ORG_MAPPING source.
 */
@Singleton
open class GithubRepoImportService(
    private val githubAppConfigRepository: GithubAppConfigRepository,
    private val githubRepositoryRepository: GithubRepositoryRepository,
    private val snapshotRepository: GithubRepoFindingSnapshotRepository,
    private val alertRepository: GithubRepoDependabotAlertRepository,
    private val githubClient: GithubAppClientService,
    private val entityManager: EntityManager,
    private val hostPolicy: GithubApiHostPolicy,
    @Value("\${secman.github.import.status-refresh-days:7}") private val statusRefreshDays: Long,
    @Value("\${secman.github.import.rate-limit-reserve:500}") private val rateLimitReserve: Int = 500
) {
    private val logger = LoggerFactory.getLogger(GithubRepoImportService::class.java)

    /**
     * Provider for self-reference so persistRepo's @Transactional applies on the internal
     * call (AOP proxy bypass fix, same as CrowdStrikeVulnerabilityImportService / Feature 053).
     * Without it the per-repo snapshot insert and alert upsert each commit separately - a crash
     * or concurrent import can leave a repo half written.
     */
    @jakarta.inject.Inject
    private lateinit var selfProvider: jakarta.inject.Provider<GithubRepoImportService>

    /** Per-connection slice of an [ImportResult], so an operator sees which instance failed. */
    @Serdeable
    data class ConnectionSummary(
        val connectionId: Long?,
        val displayName: String,
        val instanceHost: String,
        val installations: Int,
        val reposDiscovered: Int,
        val errors: Int
    )

    @Serdeable
    data class ImportResult(
        val reposDiscovered: Int,
        val reposNew: Int,
        val reposUpdated: Int,
        val totalCritical: Int,
        val totalHigh: Int,
        val reposWithAlertsDisabled: List<String>,
        val errors: List<String>,
        val importedAt: Instant,
        val totalMedium: Int = 0,
        val totalLow: Int = 0,
        val reposRemoved: Int = 0,
        val connections: List<ConnectionSummary> = emptyList(),
        val rateLimited: Boolean = false,
        val reposOk: Int = 0,
        val reposFailed: Int = 0
    )

    /** Mutable totals of one run. */
    private class Run(val now: Instant, val progress: GithubImportProgress) {
        var discovered = 0
        var succeeded = 0
        var failed = 0
        var rateLimited = false
        var aborted = false
        var created = 0
        var updated = 0
        var critical = 0
        var high = 0
        var medium = 0
        var low = 0
        var removed = 0
        val disabled = mutableListOf<String>()
        val errors = mutableListOf<String>()
    }

    /** Everything needed to read one installation. */
    private class Scope(
        val config: GithubAppConfig,
        val installation: GithubAppClientService.InstallationDto,
        val apiBaseUrl: String,
        val token: String
    ) {
        /** Instance identity of the repos read here, derived from the API base URL like the stored rows. */
        val instance: String = GithubInstances.hostFor(apiBaseUrl)
        val installationId: String get() = installation.installationId.toString()
    }

    /** Counts of one repo plus whether the alerts-enabled check ran for it. */
    private class Read(val counts: GithubAppClientService.SeverityCounts, val statusChecked: Boolean = false)

    /** True when at least one connection is enabled, i.e. an import has something to do. */
    open fun hasEnabledConnection(): Boolean = githubAppConfigRepository.findByIsActive(true).isNotEmpty()

    /**
     * Imports every enabled connection. [progress] is called after each repository and installation so a
     * caller holding a lease can renew it; it returns false to stop the import.
     */
    open fun importRepositories(progress: GithubImportProgress = GithubImportProgress.NONE): ImportResult {
        val connections = githubAppConfigRepository.findByIsActive(true).sortedBy { it.id }
        if (connections.isEmpty()) {
            throw IllegalStateException("No enabled GitHub App connection — configure one under Admin → GitHub App")
        }
        val run = Run(Instant.now(), progress)
        val summaries = connections.map { importConnection(it, run) }
        logger.info(
            "GitHub import complete: {} connection(s), {} discovered, {} new, {} updated, {} removed, " +
                "{} critical, {} high, {} medium, {} low, {} errors",
            connections.size, run.discovered, run.created, run.updated, run.removed,
            run.critical, run.high, run.medium, run.low, run.errors.size
        )
        return ImportResult(
            reposDiscovered = run.discovered, reposNew = run.created, reposUpdated = run.updated,
            totalCritical = run.critical, totalHigh = run.high,
            reposWithAlertsDisabled = run.disabled, errors = run.errors, importedAt = run.now,
            totalMedium = run.medium, totalLow = run.low, reposRemoved = run.removed, connections = summaries,
            rateLimited = run.rateLimited, reposOk = run.succeeded, reposFailed = run.failed
        )
    }

    private fun importConnection(config: GithubAppConfig, run: Run): ConnectionSummary {
        if (run.aborted) return ConnectionSummary(config.id, config.label(), config.instanceHost, 0, 0, 0)
        val discoveredBefore = run.discovered
        val errorsBefore = run.errors.size
        var installationCount = 0
        try {
            val apiBaseUrl = config.effectiveApiBaseUrl()
            hostPolicy.requireAllowed(apiBaseUrl)
            val installations = githubClient.selectInstallations(config, githubClient.listInstallations(config))
            installationCount = installations.size
            if (installations.isEmpty()) {
                run.errors.add("${config.label()}: no installation to import (check the allowed organizations)")
            }
            for (installation in installations) {
                if (run.aborted) break
                importInstallation(config, installation, apiBaseUrl, run)
            }
        } catch (e: Exception) {
            logger.warn("GitHub import: connection {} failed: {}", config.id, e.message)
            run.errors.add("${config.label()}: ${e.message}")
        }
        return ConnectionSummary(
            connectionId = config.id, displayName = config.label(), instanceHost = config.instanceHost,
            installations = installationCount, reposDiscovered = run.discovered - discoveredBefore,
            errors = run.errors.size - errorsBefore
        )
    }

    private fun importInstallation(
        config: GithubAppConfig,
        installation: GithubAppClientService.InstallationDto,
        apiBaseUrl: String,
        run: Run
    ) {
        val where = "${config.label()} / ${installation.accountLogin}"
        try {
            val token = githubClient.getInstallationToken(config, installation.installationId.toString())
            githubClient.resetRateLimitObservation()
            val repos = githubClient.listInstallationRepositories(token, apiBaseUrl)
            run.discovered += repos.size
            val scope = Scope(config, installation, apiBaseUrl, token)
            val complete = processRepositories(scope, repos, run)
            if (complete && config.id != null) {
                run.removed += selfProvider.get().markUnlistedRemoved(config.id!!, scope.installationId, run.now)
            }
            if (!run.progress.heartbeat()) stopForLostLease(run)
        } catch (e: GithubAppClientService.GithubRateLimitedException) {
            run.rateLimited = true
            logger.warn("GitHub import stopped for {}: rate limited", where)
            run.errors.add("$where: ${e.message}")
        } catch (e: Exception) {
            logger.warn("GitHub import: installation {} failed: {}", where, e.message)
            run.errors.add("$where: ${e.message}")
        }
    }

    /** Reads and stores every listed repo. Returns true when all of them were persisted (removal is then safe). */
    private fun processRepositories(
        scope: Scope,
        repos: List<GithubAppClientService.GithubRepoDto>,
        run: Run
    ): Boolean {
        val orgAlerts = loadOrganizationAlerts(scope)
        if (belowReserve()) return stopForReserve(scope, repos, run)
        var complete = true
        for ((index, repo) in repos.withIndex()) {
            try {
                processRepository(scope, repo, orgAlerts, run)
            } catch (e: GithubAppClientService.GithubRateLimitedException) {
                run.rateLimited = true
                logger.warn("GitHub import stopped at {}: rate limited", repo.fullName)
                run.errors.add("${repo.fullName}: ${e.message}")
                repos.drop(index + 1).forEach { run.errors.add("${it.fullName}: not processed (rate limited)") }
                run.failed += repos.size - index
                return false
            } catch (e: Exception) {
                logger.warn("GitHub import: failed for {}: {}", repo.fullName, e.message)
                run.errors.add("${repo.fullName}: ${e.message}")
                run.failed++
                complete = false
            }
            if (!run.progress.heartbeat()) return stopForLostLease(run)
            if (belowReserve()) return stopForReserve(scope, repos.drop(index + 1), run)
        }
        return complete
    }

    /** True when the API budget the last request drew on has fallen below `rate-limit-reserve`. */
    private fun belowReserve(): Boolean = githubClient.rateLimitRemaining()?.let { it < rateLimitReserve } == true

    /** Stops the installation and flags the run: the repos left are reported, never counted as absent. */
    private fun stopForReserve(scope: Scope, notProcessed: List<GithubAppClientService.GithubRepoDto>, run: Run): Boolean {
        run.rateLimited = true
        logger.warn("GitHub import stopped for {}: API rate limit reserve ({}) reached", scope.installation.accountLogin, rateLimitReserve)
        run.errors.add(
            "${scope.config.label()} / ${scope.installation.accountLogin}: stopped, API rate limit reserve reached " +
                "(${notProcessed.size} repositories not processed)"
        )
        run.failed += notProcessed.size
        return false
    }

    private fun stopForLostLease(run: Run): Boolean {
        run.aborted = true
        run.errors.add("import stopped: the import lease was lost")
        return false
    }

    /** One alert stream per organisation installation; null = read each repo on its own. */
    private fun loadOrganizationAlerts(scope: Scope): GithubAppClientService.OrgAlerts? {
        if (!scope.installation.isOrganization) return null
        return try {
            githubClient.streamOrgAlerts(scope.token, scope.installation.accountLogin, scope.apiBaseUrl)
        } catch (e: GithubAppClientService.GithubRateLimitedException) {
            throw e
        } catch (e: GithubAppClientService.GithubApiException) {
            logger.warn("GitHub import: organization alert stream of {} failed, reading per repository: {}", scope.installation.accountLogin, e.message)
            null
        }
    }

    private fun processRepository(
        scope: Scope,
        repo: GithubAppClientService.GithubRepoDto,
        orgAlerts: GithubAppClientService.OrgAlerts?,
        run: Run
    ) {
        val read = try {
            readRepository(scope, repo, orgAlerts, run.now)
        } catch (e: GithubAppClientService.GithubRateLimitedException) {
            throw e
        } catch (e: GithubAppClientService.GithubApiException) {
            logger.warn("GitHub import: reading alerts of {} failed: {}", repo.fullName, e.message)
            Read(GithubAppClientService.SeverityCounts(outcome = GithubResponseClass.ERROR, detail = failureDetail(e)))
        }
        val counts = read.counts
        when (counts.effectiveOutcome) {
            GithubResponseClass.OK -> {
                run.succeeded++
                run.critical += counts.critical
                run.high += counts.high
                run.medium += counts.medium
                run.low += counts.low
            }
            GithubResponseClass.DISABLED -> {
                run.succeeded++
                run.disabled.add(repo.fullName)
            }
            else -> {
                run.failed++
                run.errors.add("${repo.fullName}: ${counts.detail ?: counts.effectiveOutcome.name.lowercase()}")
            }
        }
        // Via the self proxy so @Transactional applies; deadlock-retried because the per-repo
        // transaction takes a PESSIMISTIC_WRITE lock on the repo row.
        val wasNew = DeadlockRetry.withRetry("github-import ${repo.fullName}") {
            selfProvider.get().persistRepo(
                repo, counts, run.now, scope.instance, scope.config.id, scope.installationId, read.statusChecked
            )
        }
        if (wasNew) run.created++ else run.updated++
    }

    private fun readRepository(
        scope: Scope,
        repo: GithubAppClientService.GithubRepoDto,
        orgAlerts: GithubAppClientService.OrgAlerts?,
        now: Instant
    ): Read {
        if (orgAlerts == null) {
            return Read(githubClient.countOpenDependabotAlerts(scope.token, repo.owner, repo.name, scope.apiBaseUrl))
        }
        val alerts = orgAlerts.byRepositoryId[repo.repoId]
        if (alerts != null) return Read(GithubAppClientService.SeverityCounts.of(alerts))
        return readRepositoryAbsentFromStream(scope, repo, now)
    }

    /**
     * A repo missing from the organisation stream has no open alerts or has them switched off. With the
     * Administration permission the two are told apart, at most every `status-refresh-days` per repo;
     * without it (or in between) it counts as OK with zero alerts, except a repo already known as DISABLED.
     */
    private fun readRepositoryAbsentFromStream(
        scope: Scope,
        repo: GithubAppClientService.GithubRepoDto,
        now: Instant
    ): Read {
        val zero = GithubAppClientService.SeverityCounts()
        if (!GithubPermissions.hasRead(scope.installation.permissions, "administration")) return Read(zero)
        val stored = githubRepositoryRepository.findByGithubInstanceAndGithubRepoId(scope.instance, repo.repoId).orElse(null)
        val checkedAt = stored?.alertsStatusCheckedAt
        val due = checkedAt == null || checkedAt.isBefore(now.minus(statusRefreshDays, ChronoUnit.DAYS))
        val disabled = GithubAppClientService.SeverityCounts(disabled = true, outcome = GithubResponseClass.DISABLED)
        if (!due) return Read(if (stored.alertsStatus == AlertsStatus.DISABLED) disabled else zero)
        return when (githubClient.isDependabotEnabled(scope.token, repo.owner, repo.name, scope.apiBaseUrl)) {
            false -> Read(disabled, statusChecked = true)
            true -> Read(zero, statusChecked = true)
            null -> Read(zero)
        }
    }

    /** Marks the installation's repos that this run did not list as removed; returns how many. */
    @Transactional
    open fun markUnlistedRemoved(connectionId: Long, installationId: String, runStart: Instant): Int {
        val removed = githubRepositoryRepository.markUnlistedRemoved(connectionId, installationId, runStart, Instant.now())
        if (removed > 0) {
            logger.info("GitHub import: {} repo(s) of connection {} installation {} are no longer listed", removed, connectionId, installationId)
        }
        return removed
    }

    /**
     * Upsert one repo and, for an OK read, its snapshot and current alert rows; any other outcome only
     * records the status. Returns true when a new repo row was created.
     */
    @Transactional
    open fun persistRepo(
        repoDto: GithubAppClientService.GithubRepoDto,
        counts: GithubAppClientService.SeverityCounts,
        now: Instant,
        instance: String = "github.com",
        connectionId: Long? = null,
        installationId: String? = null,
        statusChecked: Boolean = false
    ): Boolean = write(Write(repoDto, counts, now, instance, connectionId, installationId, statusChecked))?.isNew ?: false

    /** How a repository came to be written: which source, and for the collector which scanner. */
    private class Write(
        val repoDto: GithubAppClientService.GithubRepoDto,
        val counts: GithubAppClientService.SeverityCounts,
        val now: Instant,
        val instance: String,
        val connectionId: Long? = null,
        val installationId: String? = null,
        val statusChecked: Boolean = false,
        val source: String = "APP",
        val collectorScannerId: Long? = null,
        val alertsStatusOverride: String? = null,
        val skip: (GithubRepository) -> Boolean = { false }
    )

    /** Result of [persistCollected]: a new row, an updated row, or nothing because the stored data is newer. */
    enum class CollectedOutcome { NEW, UPDATED, STALE }

    /** The outcome and the id of the stored row (also for a stale one, which stays untouched). */
    data class CollectedResult(val outcome: CollectedOutcome, val repositoryId: Long)

    private class Written(val isNew: Boolean, val id: Long)

    /**
     * The collector's write: the same upsert as [persistRepo] with source COLLECTOR and the scanner recorded.
     * [collectedAt] stands for "now", so a replay of an older snapshot never overwrites newer data: when the
     * stored repository was seen after [collectedAt] (by any writer) nothing is written and the result is
     * [CollectedOutcome.STALE]. [alertsStatus] is the collector's own status word; only OK replaces counts.
     */
    @Transactional
    open fun persistCollected(
        repoDto: GithubAppClientService.GithubRepoDto,
        counts: GithubAppClientService.SeverityCounts,
        collectedAt: Instant,
        instance: String,
        collectorScannerId: Long,
        alertsStatus: String
    ): CollectedResult {
        val override = alertsStatus.takeIf { it == AlertsStatus.UNKNOWN }
        val spec = Write(
            repoDto, counts, collectedAt, instance, source = "COLLECTOR", collectorScannerId = collectorScannerId,
            alertsStatusOverride = override, skip = { it.lastSeenAt?.isAfter(collectedAt) == true }
        )
        val written = write(spec)
        if (written != null) return CollectedResult(if (written.isNew) CollectedOutcome.NEW else CollectedOutcome.UPDATED, written.id)
        val stored = githubRepositoryRepository.findByGithubInstanceAndGithubRepoId(instance, repoDto.repoId).orElseThrow()
        return CollectedResult(CollectedOutcome.STALE, stored.id!!)
    }

    /** The shared upsert; null when [Write.skip] says the stored row is newer. */
    private fun write(w: Write): Written? {
        val resolved = githubRepositoryRepository.findByGithubInstanceAndGithubRepoId(w.instance, w.repoDto.repoId).orElse(null)

        // Serialize concurrent imports of the same repo (CLI + UI "Import now" can overlap):
        // a PESSIMISTIC_WRITE row lock makes the snapshot insert + alert upsert below mutually
        // exclusive per repo. New repos can't be locked (no row yet) - there the unique
        // constraints on (instance, github_repo_id) / (instance, full_name) make the second
        // concurrent creator fail instead of duplicating.
        val existing = resolved?.id?.let {
            entityManager.find(GithubRepository::class.java, it, LockModeType.PESSIMISTIC_WRITE)
        }
        if (existing != null && w.skip(existing)) return null

        val isNew = existing == null
        val repo = existing ?: GithubRepository()
        applyMetadata(repo, w.repoDto, w.instance, w.connectionId, w.installationId, w.now)
        repo.source = w.source
        repo.collectorScannerId = w.collectorScannerId
        if (w.statusChecked) repo.alertsStatusCheckedAt = w.now
        // ownerEmail is the user-maintained manual override. Owner mappings are no longer copied into it:
        // they are the ORG_MAPPING source of the owner resolution (GithubOwnerDiscoveryService).
        val outcome = w.counts.effectiveOutcome
        if (outcome == GithubResponseClass.OK) applyOkCounts(repo, w.counts, w.now) else applyNonOkStatus(repo, outcome, w.counts.detail)
        w.alertsStatusOverride?.let {
            repo.alertsStatus = it
            repo.lastImportError = null
        }
        val saved = if (isNew) githubRepositoryRepository.save(repo) else githubRepositoryRepository.update(repo)
        if (outcome == GithubResponseClass.OK) {
            writeSnapshot(saved.id!!, w.counts, w.now)
            upsertAlerts(saved.id!!, w.counts.alerts, w.now)
        }
        return Written(isNew, saved.id ?: 0L)
    }

    private fun applyMetadata(
        repo: GithubRepository,
        dto: GithubAppClientService.GithubRepoDto,
        instance: String,
        connectionId: Long?,
        installationId: String?,
        now: Instant
    ) {
        repo.githubRepoId = dto.repoId
        repo.githubInstance = instance
        repo.name = dto.name
        repo.owner = dto.owner
        repo.fullName = dto.fullName
        repo.htmlUrl = dto.htmlUrl
        repo.archived = dto.archived
        repo.visibility = dto.visibility
        repo.defaultBranch = dto.defaultBranch
        repo.pushedAt = dto.pushedAt
        repo.githubConnectionId = connectionId ?: repo.githubConnectionId
        repo.installationId = installationId ?: repo.installationId
        repo.lastSeenAt = now
        repo.removedAt = null
    }

    private fun applyOkCounts(repo: GithubRepository, counts: GithubAppClientService.SeverityCounts, now: Instant) {
        repo.criticalCount = counts.critical
        repo.highCount = counts.high
        repo.mediumCount = counts.medium
        repo.lowCount = counts.low
        repo.lastImportAt = now
        if (counts.critical + counts.high > 0) {
            repo.lastHighCriticalFindingAt = now
        }
        repo.alertsStatus = AlertsStatus.READ_OK
        repo.lastAlertsOkAt = now
        repo.lastImportError = null
    }

    /** Status only: counts, alerts and snapshots stay as they were. */
    private fun applyNonOkStatus(repo: GithubRepository, outcome: GithubResponseClass, detail: String?) {
        repo.alertsStatus = when (outcome) {
            GithubResponseClass.DISABLED -> AlertsStatus.DISABLED
            GithubResponseClass.FORBIDDEN -> AlertsStatus.FORBIDDEN
            else -> AlertsStatus.ERROR
        }
        repo.lastImportError = if (outcome == GithubResponseClass.DISABLED) null else sanitizeDetail(detail)
    }

    private fun writeSnapshot(repoId: Long, counts: GithubAppClientService.SeverityCounts, now: Instant) {
        snapshotRepository.save(
            GithubRepoFindingSnapshot(
                githubRepositoryId = repoId,
                snapshotAt = now,
                criticalCount = counts.critical,
                highCount = counts.high,
                mediumCount = counts.medium,
                lowCount = counts.low
            )
        )
    }

    /** Upserts by alert number (keeping `firstSeenAt`) and deletes alerts that are no longer open. */
    private fun upsertAlerts(repoId: Long, fetched: List<GithubAppClientService.AlertDto>, now: Instant) {
        val current = fetched.associateBy { it.alertNumber }
        val stored = alertRepository.findByGithubRepositoryId(repoId).associateBy { it.alertNumber }

        val closed = stored.values.filter { it.alertNumber !in current }
        if (closed.isNotEmpty()) alertRepository.deleteAll(closed)

        val (known, fresh) = current.values.partition { it.alertNumber in stored }
        val updated = known.map { fill(stored.getValue(it.alertNumber), it, repoId, now) }
        if (updated.isNotEmpty()) alertRepository.updateAll(updated)
        val inserted = fresh.map { fill(GithubRepoDependabotAlert(), it, repoId, now) }
        if (inserted.isNotEmpty()) alertRepository.saveAll(inserted)
    }

    private fun fill(
        row: GithubRepoDependabotAlert,
        a: GithubAppClientService.AlertDto,
        repoId: Long,
        now: Instant
    ): GithubRepoDependabotAlert {
        row.githubRepositoryId = repoId
        row.alertNumber = a.alertNumber
        row.packageName = a.packageName
        row.ecosystem = a.ecosystem
        row.manifestPath = a.manifestPath
        row.severity = a.severity
        row.ghsaId = a.ghsaId
        row.cveId = a.cveId
        row.summary = a.summary
        row.vulnerableVersionRange = a.vulnerableVersionRange
        row.firstPatchedVersion = a.firstPatchedVersion
        row.htmlUrl = a.htmlUrl
        row.alertCreatedAt = a.alertCreatedAt
        row.alertUpdatedAt = a.alertUpdatedAt
        row.firstSeenAt = row.firstSeenAt ?: now
        return row
    }

    /** Client-safe reason for a failed read: the HTTP status, never the response body. */
    private fun failureDetail(e: GithubAppClientService.GithubApiException): String =
        if (e.status > 0) "read failed (HTTP ${e.status})" else "read failed"

    /** One line, bounded, free of CR/LF: what is stored as `last_import_error`. */
    private fun sanitizeDetail(detail: String?): String? =
        detail?.replace(Regex("[\\r\\n]+"), " ")?.trim()?.take(MAX_ERROR_LENGTH)?.takeIf { it.isNotEmpty() }

    internal fun githubInstance(apiBaseUrl: String): String = GithubInstances.hostFor(apiBaseUrl)

    private companion object {
        const val MAX_ERROR_LENGTH = 500
    }
}
