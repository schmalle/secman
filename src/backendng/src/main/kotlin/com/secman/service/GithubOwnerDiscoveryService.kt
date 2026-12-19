package com.secman.service

import com.secman.domain.GithubAppConfig
import com.secman.domain.GithubContactStatus
import com.secman.domain.GithubIdentitySource
import com.secman.domain.GithubImportRun
import com.secman.domain.GithubRepository
import com.secman.repository.GithubAppConfigRepository
import com.secman.repository.GithubRepositoryRepository
import io.micronaut.context.annotation.Requires
import io.micronaut.data.model.Pageable
import io.micronaut.serde.annotation.Serdeable
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicBoolean

/** What to resolve: [repositoryIds] null means every repository that is due; [limit] bounds one on-demand call. */
data class OwnerDiscoveryRequest(
    val dryRun: Boolean = false,
    val repositoryIds: List<Long>? = null,
    val actor: String = "system",
    val limit: Int? = null
)

/** What happened to one repository. */
@Serdeable
data class OwnerDiscoveryOutcome(
    val repositoryId: Long,
    val repository: String,
    val status: String,
    val contacts: List<ResolvedContact> = emptyList(),
    val recipients: List<String> = emptyList(),
    val unowned: Boolean = true,
    val propertyInvalid: Boolean = false,
    val missingPermission: List<String> = emptyList(),
    val error: String? = null
)

/** Totals and per-repository outcomes of one run (outcomes capped at 200). */
@Serdeable
data class OwnerDiscoveryResult(
    val status: String,
    val dryRun: Boolean,
    val reposEvaluated: Int,
    val reposResolved: Int,
    val reposFailed: Int,
    val reposUnowned: Int,
    val contactsWritten: Int,
    val rateLimited: Boolean,
    val staleSuggestionsDeleted: Int,
    val outcomes: List<OwnerDiscoveryOutcome>,
    val errors: List<String>
)

/**
 * Owner discovery (design section 5): for repositories that are new, were pushed since the last
 * resolution or whose resolution is older than `refresh-days` (or on demand), read the evidence from
 * GitHub with the installation token, resolve it with the pure [GithubOwnerResolver], store the
 * contacts and the effective recipients. It never changes MANUAL, CONFIRMED or REJECTED contacts.
 *
 * GitHub is read outside any transaction; the database is touched in short batch transactions of
 * [GithubOwnerDiscoveryStore]. One run at a time per backend instance (an in-process guard); a second
 * request answers [AlreadyRunningException].
 */
@Singleton
open class GithubOwnerDiscoveryService(
    private val configs: GithubAppConfigRepository,
    private val repositories: GithubRepositoryRepository,
    private val store: GithubOwnerDiscoveryStore,
    private val collector: GithubOwnerEvidenceCollector,
    private val identities: GithubIdentityLinkService,
    private val github: GithubAppClientService,
    private val hostPolicy: GithubApiHostPolicy,
    private val settings: GithubOwnerDiscoverySettings
) {
    private val log = LoggerFactory.getLogger(GithubOwnerDiscoveryService::class.java)
    private val running = AtomicBoolean(false)

    /** Another discovery is running on this instance. */
    class AlreadyRunningException : IllegalStateException("An owner discovery is already running")

    /** Mutable totals of one run. */
    private class Totals {
        var evaluated = 0; var resolved = 0; var failed = 0; var unowned = 0; var written = 0
        var rateLimited = false
        val outcomes = ArrayList<OwnerDiscoveryOutcome>()
        val errors = ArrayList<String>()
        fun add(o: OwnerDiscoveryOutcome) {
            if (outcomes.size < MAX_OUTCOMES) outcomes.add(o)
        }
    }

    /** One run's shared state: the clock, caches and the candidates left under [limit]. */
    private class RunState(val request: OwnerDiscoveryRequest, val start: Instant, val totals: Totals) {
        val cache = EvidenceRunCache()
        var left: Int = request.limit ?: Int.MAX_VALUE
    }

    /** Runs one discovery over every connection with owner discovery on; at most one run per backend instance at a time. */
    open fun discover(request: OwnerDiscoveryRequest): OwnerDiscoveryResult {
        if (!running.compareAndSet(false, true)) throw AlreadyRunningException()
        try {
            val connections = configs.findByIsActive(true).filter { it.ownerDiscoveryEnabled }.sortedBy { it.id }
            if (connections.isEmpty()) throw IllegalStateException("No enabled GitHub App connection with owner discovery switched on")
            val state = RunState(request, Instant.now(), Totals())
            val mappings = store.orgMappings()
            val register = store.registerByUrl()
            for (config in connections) {
                if (state.left <= 0 || state.totals.rateLimited) break
                runConnection(config, state, mappings, register)
            }
            return finish(state)
        } finally {
            running.set(false)
        }
    }

    private fun finish(state: RunState): OwnerDiscoveryResult {
        val t = state.totals
        val deleted = if (state.request.dryRun) 0 else store.purgeStale(state.start.minus(settings.retentionDays, ChronoUnit.DAYS))
        val status = when {
            state.request.dryRun -> "DRY_RUN"
            t.failed > 0 && t.resolved == 0 -> "FAILURE"
            t.failed > 0 || t.rateLimited || t.errors.isNotEmpty() -> "PARTIAL"
            else -> "SUCCESS"
        }
        log.info(
            "AUDIT: operation=GITHUB_OWNER_DISCOVERY, actor={}, dryRun={}, evaluated={}, resolved={}, failed={}, unowned={}, outcome={}",
            state.request.actor.replace(Regex("[\\p{Cntrl}]"), " "), state.request.dryRun, t.evaluated, t.resolved, t.failed, t.unowned, status
        )
        return OwnerDiscoveryResult(status, state.request.dryRun, t.evaluated, t.resolved, t.failed, t.unowned, t.written, t.rateLimited, deleted, t.outcomes, t.errors.take(MAX_ERRORS))
    }

    private fun runConnection(config: GithubAppConfig, state: RunState, mappings: Map<String, String>, register: Map<String, List<AppRegisterRow>>) {
        try {
            val base = config.effectiveApiBaseUrl()
            hostPolicy.requireAllowed(base)
            val orgInstallations = github.listInstallations(config).filter { it.isOrganization }.map { it.installationId.toString() }.toSet()
            var after = 0L
            while (state.left > 0 && !state.totals.rateLimited) {
                val page = nextPage(config, state, after)
                if (page.isEmpty()) break
                after = page.maxOf { it.id!! }
                processPage(config, base, orgInstallations, page.take(state.left), state, mappings, register)
            }
        } catch (e: GithubAppClientService.GithubRateLimitedException) {
            state.totals.rateLimited = true
        } catch (e: Exception) {
            log.warn("GitHub owner discovery: connection {} failed: {}", config.id, e.javaClass.simpleName)
            state.totals.errors.add("${config.label()}: ${GithubImportCoordinator.sanitizeLine(e.message, MAX_ERROR_LENGTH) ?: e.javaClass.simpleName}")
        }
    }

    /** The next keyset page of candidates, or the requested repositories of this connection once. */
    private fun nextPage(config: GithubAppConfig, state: RunState, afterId: Long): List<GithubRepository> {
        val ids = state.request.repositoryIds
        if (ids != null) {
            if (afterId > 0) return emptyList()
            return ids.distinct().take(MAX_EXPLICIT).chunked(CHUNK).flatMap { repositories.findByIdIn(it) }
                .filter { it.githubConnectionId == config.id && it.removedAt == null && it.installationId != null }
                .sortedBy { it.id }
        }
        val refreshBefore = state.start.minus(settings.refreshDays, ChronoUnit.DAYS)
        return repositories.findDiscoveryCandidates(config.id!!, afterId, refreshBefore, Pageable.from(0, BATCH))
    }

    private fun processPage(
        config: GithubAppConfig, base: String, orgInstallations: Set<String>, page: List<GithubRepository>,
        state: RunState, mappings: Map<String, String>, register: Map<String, List<AppRegisterRow>>
    ) {
        val collected = ArrayList<RepoEvidence>()
        for (repo in page) {
            if (stopForRateLimit(state)) break
            state.left--
            state.totals.evaluated++
            val evidence = collectOne(config, base, repo, orgInstallations, state)
            if (evidence != null) collected.add(evidence)
        }
        if (collected.isNotEmpty()) resolveAndStore(config, collected, state, mappings, register)
    }

    private fun stopForRateLimit(state: RunState): Boolean {
        val remaining = github.rateLimitRemaining()
        if (remaining != null && remaining < settings.rateLimitReserve) state.totals.rateLimited = true
        return state.totals.rateLimited
    }

    private fun collectOne(config: GithubAppConfig, base: String, repo: GithubRepository, orgInstallations: Set<String>, state: RunState): RepoEvidence? {
        return try {
            val token = github.getInstallationToken(config, repo.installationId!!)
            val ctx = EvidenceContext(token, base)
            val evidence = collector.collect(ctx, repo, state.cache, state.start)
            if (repo.installationId in orgInstallations && !state.request.dryRun) storeScim(config, ctx, repo, state)
            if (evidence.notes.errors.isNotEmpty()) failed(state, repo, "Evidence could not be read: ${evidence.notes.errors.joinToString()}") else evidence
        } catch (e: GithubAppClientService.GithubRateLimitedException) {
            state.totals.rateLimited = true
            null
        } catch (e: Exception) {
            failed(state, repo, e.javaClass.simpleName)
        }
    }

    private fun failed(state: RunState, repo: GithubRepository, reason: String): RepoEvidence? {
        state.totals.failed++
        state.totals.add(OwnerDiscoveryOutcome(repo.id!!, repo.fullName, "FAILED", error = reason))
        return null
    }

    /** SCIM users of the repository's organisation become SCIM identity links (once per organisation and run). */
    private fun storeScim(config: GithubAppConfig, ctx: EvidenceContext, repo: GithubRepository, state: RunState) {
        val key = "${ctx.apiBaseUrl}|${repo.owner.lowercase()}"
        val known = state.cache.scimByOrg.containsKey(key)
        val users = collector.scimUsers(ctx, repo.owner, state.cache)
        if (!known && users.isNotEmpty()) {
            identities.upsertDerived(config.instanceHost, GithubIdentitySource.SCIM, users.map { Triple(it.login, it.email, null) })
        }
    }

    private fun resolveAndStore(
        config: GithubAppConfig, evidence: List<RepoEvidence>, state: RunState,
        mappings: Map<String, String>, register: Map<String, List<AppRegisterRow>>
    ) {
        val instance = config.instanceHost
        if (!state.request.dryRun) storeSignedLinks(instance, evidence)
        val links = identities.forLogins(instance, evidence.flatMap { it.logins() }.toSet()).map { IdentityLinkRef(it.githubLogin, it.email, it.source.name) }
        val contactsByRepo = store.contactsFor(evidence.map { it.repo.id!! })
        val registerRows = evidence.associate { it.repo.id!! to register[GithubOwnerResolver.normalizeUrl(it.repo.htmlUrl.orEmpty())].orEmpty() }
        val users = store.usersByName(registerRows.values.flatten().flatMap { listOf(it.businessOwner, it.applicationManager) }.filter { OwnerEmails.normalize(it) == null && it.isNotBlank() }.map { it.trim() }.distinct())
        val resolved = evidence.map { ev ->
            val inputs = inputsFor(ev, contactsByRepo[ev.repo.id!!].orEmpty(), registerRows[ev.repo.id!!].orEmpty(), users, links, mappings)
            val repo = ev.repo
            val ref = OwnerRepoRef(instance, repo.owner, repo.name, repo.defaultBranch, repo.htmlUrl.orEmpty())
            ResolvedRepo(repo, GithubOwnerResolver.resolve(ref, inputs, settings.resolverConfig(), RecipientCall(), state.start), githubIds(ev))
        }
        record(resolved, evidence, state)
    }

    private fun record(resolved: List<ResolvedRepo>, evidence: List<RepoEvidence>, state: RunState) {
        val t = state.totals
        if (!state.request.dryRun) t.written += store.persist(resolved, state.start)
        val notes = evidence.associate { it.repo.id!! to it.notes.missingPermission.toList() }
        for (r in resolved) {
            t.resolved++
            if (r.resolution.unowned) t.unowned++
            t.add(OwnerDiscoveryOutcome(r.repo.id!!, r.repo.fullName, if (state.request.dryRun) "DRY_RUN" else "RESOLVED", r.resolution.contacts, r.resolution.recipients, r.resolution.unowned, r.resolution.propertyInvalid, notes[r.repo.id!!].orEmpty()))
        }
    }

    private fun storeSignedLinks(instance: String, evidence: List<RepoEvidence>) {
        val ids = evidence.flatMap { it.commits }.filter { it.committerId != null }.associate { it.committerLogin.lowercase() to it.committerId }
        val entries = GithubOwnerResolver.signedCommitLinks(evidence.flatMap { it.commits }).map { (login, email) -> Triple(login, email, ids[login]) }
        if (entries.isNotEmpty()) identities.upsertDerived(instance, GithubIdentitySource.SIGNED_COMMIT, entries)
    }

    private fun inputsFor(
        ev: RepoEvidence, rows: List<com.secman.domain.GithubRepoContact>, register: List<AppRegisterRow>,
        users: List<SecmanUserRef>, links: List<IdentityLinkRef>, mappings: Map<String, String>
    ): OwnerInputs {
        fun ref(c: com.secman.domain.GithubRepoContact) = ContactRef(c.source.name, c.email, c.githubLogin)
        return OwnerInputs(
            customProperties = ev.properties, manualOwnerEmail = ev.repo.ownerEmail,
            confirmedContacts = rows.filter { it.status == GithubContactStatus.CONFIRMED }.map(::ref),
            rejectedContacts = rows.filter { it.status == GithubContactStatus.REJECTED }.map(::ref),
            appRegister = register, secmanUsers = users, codeowners = ev.codeowners,
            teams = ev.teams.mapKeys { it.key.lowercase() }, collaboratorsAdmin = ev.admins,
            teamsWithPermission = ev.teamsWithPermission, commits = ev.commits, identityLinks = links, orgMappings = mappings
        )
    }

    private fun githubIds(ev: RepoEvidence): Map<String, Long> =
        (ev.admins + ev.teams.values.flatten()).filter { it.githubId != null }.associate { it.login.lowercase() to it.githubId!! } +
            ev.commits.filter { it.committerId != null }.associate { it.committerLogin.lowercase() to it.committerId!! }

    private companion object {
        const val BATCH = 25
        const val CHUNK = 200
        const val MAX_EXPLICIT = 200
        const val MAX_OUTCOMES = 200
        const val MAX_ERRORS = 50
        const val MAX_ERROR_LENGTH = 300
    }
}

/** Runs owner discovery after every successful or partial import when `secman.github.owner-discovery.enabled=true`. */
@Singleton
@Requires(property = "secman.github.owner-discovery.enabled", value = "true")
open class GithubOwnerDiscoveryHook(private val discovery: GithubOwnerDiscoveryService) : GithubPostImportHook {
    private val log = LoggerFactory.getLogger(GithubOwnerDiscoveryHook::class.java)

    override fun afterImport(run: GithubImportRun) {
        try {
            val result = discovery.discover(OwnerDiscoveryRequest(actor = "import-run-${run.id}"))
            log.info("Owner discovery after import run {}: {} evaluated, {} resolved, {} failed", run.id, result.reposEvaluated, result.reposResolved, result.reposFailed)
        } catch (e: GithubOwnerDiscoveryService.AlreadyRunningException) {
            log.info("Owner discovery after import run {} skipped: another discovery is running", run.id)
        } catch (e: IllegalStateException) {
            log.info("Owner discovery after import run {} skipped: {}", run.id, e.message)
        }
    }
}
