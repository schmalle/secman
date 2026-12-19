package com.secman.service

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.GithubImportRun
import com.secman.dto.DependabotCollectorDto
import com.secman.dto.DependabotSnapshotAck
import com.secman.dto.DependabotSnapshotRequest
import com.secman.domain.IntegrationScanner
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.time.Instant

/**
 * `POST /api/integrations/v1/dependabot-snapshots` (the edge collector of secman_source, design section 10).
 *
 * Authorization is the integration scanner path of `POST /runs`: the scanner must exist, be enabled, be of kind
 * DEPENDABOT_COLLECTOR, and the caller must be its assigned service user ([IntegrationAccessService.requireCollectorWriter]);
 * ADMIN without the assignment is refused. The body is explicit DTOs, validated before anything is written. Each
 * repository is its own short transaction (no outbound call is made, so nothing is held across I/O), retried on
 * deadlock. A page is idempotent per (scanner, instance, collectedAt, repository): a replay writes nothing.
 */
@Singleton
open class GithubCollectorService(
    private val store: GithubCollectorStore,
    private val validator: DependabotSnapshotValidator,
    private val owners: GithubCollectorOwners,
    private val access: IntegrationAccessService,
    private val mapper: ObjectMapper
) {
    private val log = LoggerFactory.getLogger(GithubCollectorService::class.java)

    /** Parses one request body of at most [DependabotSnapshotValidator.MAX_BYTES]; 413 above that, 422 when it is not the contract's JSON. */
    open fun parse(body: ByteArray): DependabotSnapshotRequest {
        if (body.size > DependabotSnapshotValidator.MAX_BYTES) throw HttpStatusException(HttpStatus.REQUEST_ENTITY_TOO_LARGE, "Snapshot exceeds the size limit")
        return try {
            mapper.readerFor(DependabotSnapshotRequest::class.java).without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).readValue<DependabotSnapshotRequest>(body)
        } catch (_: java.io.IOException) {
            throw HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Snapshot is not valid JSON for the contract")
        }
    }

    /** The MCP path: the arguments map is converted into the same DTO and size-checked like a body. */
    open fun parse(arguments: Map<String, Any>): DependabotSnapshotRequest = parse(mapper.writeValueAsBytes(arguments))

    /** Writes one page and answers with its totals; see the class comment for authorization and idempotency. */
    open fun submit(request: DependabotSnapshotRequest, auth: Authentication): DependabotSnapshotAck {
        val scanner = authorize(request, auth)
        val snapshot = validator.validate(request, scanner.githubInstance ?: unprocessable("Scanner has no GitHub instance"))
        val run = findOrCreateRun(snapshot.scannerId, snapshot.collectedAt, auth.name)
        val page = CollectorPage(snapshot.scannerId, snapshot.instance, snapshot.collectedAt, run.id!!)
        val written = writeRepositories(page, snapshot)
        val ownerErrors = resolveOwners(page, snapshot, written)
        val removed = if (snapshot.complete) removeUnreported(page, written, run) else 0
        val delta = RunDelta(
            snapshot.repositories.size, written.accepted.size, written.failed, removed,
            written.accepted.sumOf { it.alertsOpen }, written.errors + ownerErrors
        )
        store.addToRun(run.id!!, delta)
        audit(auth, page, written, removed)
        return DependabotSnapshotAck(snapshot.scannerId, snapshot.collectedAt, written.accepted.size, written.duplicates, removed, run.id!!, written.failed)
    }

    /** R32: the registered collectors (ADMIN checked by the caller) with their last submission. */
    open fun collectors(): List<DependabotCollectorDto> = store.collectors()

    private fun authorize(request: DependabotSnapshotRequest, auth: Authentication): IntegrationScanner {
        val id = request.scannerId?.takeIf { it > 0 } ?: unprocessable("Invalid snapshot field: scannerId")
        val scanner = store.scanner(id) ?: access.notFound()
        access.requireCollectorWriter(scanner, auth)
        return scanner
    }

    private fun findOrCreateRun(scannerId: Long, collectedAt: Instant, actor: String): GithubImportRun {
        store.findRun(scannerId, collectedAt)?.let { return it }
        return try {
            store.createRun(scannerId, collectedAt, GithubImportCoordinator.sanitizeLine(actor, 255) ?: "collector").also { store.purgeOldReports() }
        } catch (e: Exception) {
            // A concurrent first page of the same run created it between the lookup and the insert.
            store.findRun(scannerId, collectedAt) ?: throw e
        }
    }

    /** What a page's repositories turned into. */
    private class Written(val accepted: MutableList<Accepted> = ArrayList(), var duplicates: Int = 0, var failed: Int = 0, val errors: MutableList<String> = ArrayList())
    /** A repository this page wrote, with its row id for the owner resolution. */
    private class Accepted(val repositoryId: Long, val repo: ValidatedCollectedRepo) {
        val alertsOpen: Int get() = if (repo.alertsStatus == com.secman.domain.AlertsStatus.READ_OK) repo.critical + repo.high + repo.medium + repo.low else 0
    }

    private fun writeRepositories(page: CollectorPage, snapshot: ValidatedSnapshot): Written {
        val written = Written()
        for (repo in snapshot.repositories) {
            try {
                val stored = DeadlockRetry.withRetry("github-collector ${repo.fullName}") { store.storeRepo(page, repo) }
                if (stored.status == CollectedStatus.ACCEPTED) written.accepted.add(Accepted(stored.repositoryId!!, repo)) else written.duplicates++
            } catch (e: Exception) {
                // A concurrent identical replay wins the unique key; that is a duplicate, not a failure.
                if (store.isReported(page, repo.githubRepoId)) { written.duplicates++; continue }
                written.failed++
                written.errors.add("${repo.fullName}: could not be stored (${e.javaClass.simpleName})")
                log.warn("GitHub collector: storing {} failed: {}", logSafe(repo.fullName), e.javaClass.simpleName)
            }
        }
        return written
    }

    /** Owner resolution is best effort: a failure is recorded on the run and never fails the page. */
    private fun resolveOwners(page: CollectorPage, snapshot: ValidatedSnapshot, written: Written): List<String> {
        val items = written.accepted.filter { needsOwner(it.repo) }.map { CollectedOwnerItem(it.repositoryId, it.repo.evidence) }
        return try {
            owners.resolve(page.instance, snapshot.collectedAt, items)
            emptyList()
        } catch (e: Exception) {
            log.warn("GitHub collector: owner resolution failed for run {}: {}", page.runId, e.javaClass.simpleName)
            listOf("owner resolution failed for ${items.size} repositories (${e.javaClass.simpleName})")
        }
    }

    /** Evidence is gathered for repositories with open alerts, so those are resolved even when it came back empty. */
    private fun needsOwner(repo: ValidatedCollectedRepo): Boolean =
        (repo.alertsStatus == com.secman.domain.AlertsStatus.READ_OK && repo.critical + repo.high + repo.medium + repo.low > 0) || !repo.evidence.isEmpty

    /** Removal only after a complete final page and only when nothing of this run failed to store: an unwritten repository is not an absent one. */
    private fun removeUnreported(page: CollectorPage, written: Written, run: GithubImportRun): Int {
        if (written.failed > 0 || run.reposFailed > 0) {
            log.warn("GitHub collector: removal skipped for run {}: a repository of the run could not be stored", page.runId)
            return 0
        }
        return store.removeUnreported(page.scannerId, page.instance, page.collectedAt)
    }

    private fun audit(auth: Authentication, page: CollectorPage, w: Written, removed: Int) {
        log.info(
            "AUDIT: operation=GITHUB_COLLECTOR_SNAPSHOT, actor={}, scannerId={}, instance={}, runId={}, accepted={}, duplicates={}, failed={}, removed={}, outcome={}",
            logSafe(auth.name), page.scannerId, page.instance, page.runId, w.accepted.size, w.duplicates, w.failed, removed, if (w.failed == 0) "SUCCESS" else "PARTIAL"
        )
    }

    private fun unprocessable(message: String): Nothing = throw HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, message)
}
