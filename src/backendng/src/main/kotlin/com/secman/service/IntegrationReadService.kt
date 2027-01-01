package com.secman.service

import com.secman.domain.*
import com.secman.dto.*
import com.secman.repository.IntegrationRepository
import com.secman.repository.IntegrationPageQuery
import com.secman.repository.IntegrationCountQuery
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import java.time.Instant

@Singleton
@Transactional
open class IntegrationReadService(private val repository: IntegrationRepository, private val access: IntegrationAccessService,
                                  private val mapper: com.fasterxml.jackson.databind.ObjectMapper) {
    open fun bindingTarget(request: IntegrationSubjectRequest, auth: Authentication): Map<String, Any?> {
        access.requireAdmin(auth)
        if ((request.assetId == null) == (request.githubRepositoryId == null)) invalid("Exactly one inventory ID is required")
        request.githubRepositoryId?.let {
            val repo = repository.find(GithubRepository::class.java, it) ?: access.notFound()
            return mapOf("id" to repo.id, "name" to repo.fullName, "uri" to repo.htmlUrl,
                "instance" to repo.githubInstance, "repositoryId" to repo.githubRepoId, "owner" to repo.ownerEmail)
        }
        access.requireAsset(request.assetId!!, auth)
        val asset = repository.find(Asset::class.java, request.assetId) ?: access.notFound()
        return mapOf("id" to asset.id, "name" to asset.name, "uri" to asset.uri,
            "cloudAccountId" to asset.cloudAccountId, "owner" to asset.owner)
    }

    open fun scanners(auth: Authentication): List<IntegrationScannerDto> {
        val ids = access.assetIds(auth)
        val admin = "ADMIN" in auth.roles
        if (!admin && ids.isEmpty()) return emptyList()
        return repository.page(IntegrationScanner::class.java, IntegrationPageQuery.SCANNERS,
            mapOf("unscoped" to admin, "assets" to ids.ifEmpty { setOf(-1L) }), 0, 100).content.map(IntegrationAdminService::scannerDto)
    }

    open fun capabilities() = IntegrationCapabilitiesDto(
        CONTRACT_VERSION, IntegrationRunValidator.MAX_FINDINGS, IntegrationRunValidator.MAX_COMPONENTS,
        IntegrationRunValidator.MAX_ATTACHMENTS_PER_FINDING, IntegrationRunValidator.MAX_ATTACHMENT_BYTES,
        IntegrationRunValidator.MAX_RUN_BYTES, MAX_PAGE_SIZE,
        IntegrationRunValidator.SOURCES.sorted(), IntegrationDirectRunService.MODES.keys.toList())


    open fun subjects(scannerId: Long, page: Int, size: Int, auth: Authentication): IntegrationPage<IntegrationSubjectDto> {
        pagination(page, size)
        val scope = access.storedScope(auth)
        val result = repository.page(IntegrationSubject::class.java, IntegrationPageQuery.SUBJECTS,
            mapOf("scanner" to scannerId, "unscoped" to scope.unscoped, "assets" to scope.assetIds), page, size)
        return mapped(result, subjectDtos(result.content))
    }

    open fun subject(id: Long, auth: Authentication): IntegrationSubjectDto {
        val subject = repository.find(IntegrationSubject::class.java, id) ?: access.notFound()
        access.requireAsset(subject.assetId, auth)
        return subjectDtos(listOf(subject)).single()
    }

    /** Run history within stored-record scope. */
    open fun runs(page: Int, size: Int, filter: IntegrationRunFilter, auth: Authentication): IntegrationPage<IntegrationRunDto> {
        pagination(page, size)
        if (filter.status != null && filter.status !in IntegrationRunValidator.STATUSES) invalid("Invalid run filter")
        val scope = access.storedScope(auth)
        val result = repository.page(IntegrationRun::class.java, IntegrationPageQuery.RUNS,
            mapOf("unscoped" to scope.unscoped, "assets" to scope.assetIds, "scanner" to filter.scannerId,
                "subject" to filter.subjectId, "asset" to filter.assetId, "status" to filter.status,
                "since" to (filter.since ?: Instant.EPOCH)), page, size)
        val subjects = repository.findMany(IntegrationSubject::class.java, result.content.map { it.subjectId }).associateBy { it.id }
        val assets = repository.findMany(Asset::class.java, subjects.values.map { it.assetId }).associateBy { it.id }
        val scanners = repository.findMany(IntegrationScanner::class.java, result.content.map { it.scannerId }).associateBy { it.id }
        return mapped(result, result.content.map { r ->
            runDto(r, scanners.getValue(r.scannerId).name, assets.getValue(subjects.getValue(r.subjectId).assetId).name)
        })
    }

    private fun runDto(r: IntegrationRun, scannerName: String, subjectName: String) = IntegrationRunDto(
        r.id!!, r.scannerId, r.subjectId, scannerName, subjectName, r.status, r.completeCoverage,
        r.startedAt, r.completedAt, r.accepted, r.resolved, r.metadataJson, r.errorCount)

    open fun findings(page: Int, size: Int, filter: IntegrationFindingFilter, auth: Authentication): IntegrationPage<IntegrationFindingDto> {
        pagination(page, size)
        validate(filter)
        val ids = if (filter.includeHistorical) access.assetIds(auth) else access.currentAssetIds(auth)
        if (ids.isEmpty()) return emptyPage(page, size)
        val params = mapOf("assets" to ids, "scanner" to filter.scannerId, "subject" to filter.subjectId,
            "repo" to filter.githubRepositoryId, "source" to filter.source, "owner" to filter.owner,
            "severity" to filter.severity, "state" to filter.state, "search" to filter.search?.takeIf { it.isNotBlank() }?.lowercase(),
            "asset" to filter.assetId, "ruleId" to filter.ruleId, "cwe" to filter.cwe, "owasp" to filter.owasp,
            "validation" to filter.validation, "suppressed" to filter.suppressed)
        val result = repository.page(IntegrationFinding::class.java, IntegrationPageQuery.FINDINGS, params, page, size)
        return mapped(result, findingDtos(result.content))
    }

    private fun validate(filter: IntegrationFindingFilter) {
        if (filter.source != null && filter.source !in IntegrationRunValidator.SOURCES + IntegrationRunValidator.RETIRED_SOURCES ||
            filter.severity != null && filter.severity !in IntegrationRunValidator.SEVERITIES ||
            filter.state != null && filter.state !in setOf("OPEN", "RESOLVED") ||
            (filter.search?.length ?: 0) > 200 || (filter.owner?.length ?: 0) > 255 ||
            (filter.ruleId?.length ?: 0) > 200 || (filter.owasp?.length ?: 0) > 100 ||
            filter.cwe != null && !IntegrationRunValidator.CWE.matches(filter.cwe) ||
            filter.validation != null && filter.validation !in IntegrationRunValidator.VALIDATION_STATES)
            invalid("Invalid finding filter")
    }

    open fun finding(id: Long, auth: Authentication): IntegrationFindingDto {
        val finding = authorizedFinding(id, auth)
        return findingDtos(listOf(finding)).single()
    }

    open fun attachment(findingId: Long, attachmentId: Long, auth: Authentication): IntegrationAttachment {
        authorizedFinding(findingId, auth)
        val attachment = repository.find(IntegrationAttachment::class.java, attachmentId) ?: access.notFound()
        if (attachment.findingId != findingId) access.notFound()
        return attachment
    }

    open fun summary(auth: Authentication): IntegrationSummaryDto = summaryFor(access.currentAssetIds(auth))

    open fun webExposureSummary(auth: Authentication): WebExposureSummaryDto {
        val ids = access.currentAssetIds(auth)
        if (ids.isEmpty()) return WebExposureSummaryDto(0, 0, 0, 0, 0, 0, 0, 0, 0, null)
        fun count(query: IntegrationCountQuery) = repository.count(query, ids)
        return WebExposureSummaryDto(
            count(IntegrationCountQuery.WEB_CONFIGURED), count(IntegrationCountQuery.WEB_SCANNED),
            count(IntegrationCountQuery.WEB_REACHABLE), count(IntegrationCountQuery.WEB_UNREACHABLE),
            count(IntegrationCountQuery.WEB_UNKNOWN), count(IntegrationCountQuery.WEB_COMPONENTS),
            count(IntegrationCountQuery.WEB_JAVASCRIPT), count(IntegrationCountQuery.WEB_CSS),
            count(IntegrationCountQuery.WEB_SERVERS), repository.latestWebExposure(ids)
        )
    }

    open fun webExposures(
        page: Int, size: Int, filter: WebExposureFilter, auth: Authentication
    ): IntegrationPage<WebExposureDto> {
        pagination(page, size)
        if (filter.reachability != null && filter.reachability !in IntegrationRunValidator.REACHABILITY)
            invalid("Invalid exposure filter")
        val ids = access.currentAssetIds(auth)
        if (ids.isEmpty()) return emptyPage(page, size)
        val result = repository.page(
            WebExposure::class.java, IntegrationPageQuery.WEB_EXPOSURES,
            mapOf("assets" to ids, "asset" to filter.assetId, "reachability" to filter.reachability), page, size
        )
        val subjects = repository.findMany(IntegrationSubject::class.java, result.content.map { it.subjectId })
            .associateBy { it.id }
        val assets = repository.findMany(Asset::class.java, subjects.values.map { it.assetId })
            .associateBy { it.id }
        return mapped(result, result.content.map { exposure ->
            val subject = subjects.getValue(exposure.subjectId)
            val asset = assets.getValue(subject.assetId)
            WebExposureDto(
                exposure.id!!, subject.id!!, asset.id!!, asset.name, asset.owner,
                exposure.configuredUrl, exposure.effectiveUrl, exposure.reachability,
                exposure.httpStatus, exposure.redirectCount, exposure.vantagePoint, exposure.observedAt
            )
        })
    }

    open fun webComponents(
        page: Int, size: Int, filter: WebComponentFilter, auth: Authentication
    ): IntegrationPage<WebComponentDto> {
        pagination(page, size)
        if (filter.category != null && filter.category !in IntegrationRunValidator.COMPONENT_CATEGORIES ||
            filter.state != null && filter.state !in setOf("OPEN", "RESOLVED") ||
            (filter.search?.length ?: 0) > 200) invalid("Invalid component filter")
        val ids = if (filter.includeHistorical) access.assetIds(auth) else access.currentAssetIds(auth)
        if (ids.isEmpty()) return emptyPage(page, size)
        val result = repository.page(
            WebComponent::class.java, IntegrationPageQuery.WEB_COMPONENTS,
            mapOf(
                "assets" to ids, "asset" to filter.assetId, "category" to filter.category, "state" to filter.state,
                "search" to filter.search?.takeIf { it.isNotBlank() }?.lowercase()
            ), page, size
        )
        val subjects = repository.findMany(IntegrationSubject::class.java, result.content.map { it.subjectId })
            .associateBy { it.id }
        val assets = repository.findMany(Asset::class.java, subjects.values.map { it.assetId })
            .associateBy { it.id }
        return mapped(result, result.content.map { component ->
            val subject = subjects.getValue(component.subjectId)
            val asset = assets.getValue(subject.assetId)
            WebComponentDto(
                component.id!!, subject.id!!, asset.id!!, asset.name, asset.owner,
                component.componentKey, component.category, component.name, component.version,
                component.confidence, component.evidenceType, component.evidence, component.sourceUrl,
                component.state, component.firstSeenAt, component.lastSeenAt, component.resolvedAt
            )
        })
    }

    open fun run(id: Long, auth: Authentication): IntegrationRunDetailDto {
        val (r, s) = authorizedRun(id, auth)
        val a = repository.find(Asset::class.java, s.assetId) ?: access.notFound()
        val c = repository.find(IntegrationScanner::class.java, r.scannerId) ?: access.notFound()
        val historical = mapper.readValue(r.findingsJson, Array<IntegrationFindingInput>::class.java).toList()
        val attachments = repository.runAttachmentMetadata(r.id!!).map {
            IntegrationRunAttachmentDto(it[0] as Long, it[1] as Long, it[2] as String, it[3] as String)
        }
        val inventory = if (r.inventoryJson.trim() == "null") null else
            mapper.readValue(r.inventoryJson, WebInventoryInput::class.java)
        val screenshots = repository.screenshotMetadata(r.id!!).map {
            IntegrationAttachmentDto(it[0] as Long, it[1] as String, it[2] as String)
        }
        return IntegrationRunDetailDto(runDto(r, c.name, a.name), historical, attachments, inventory,
            r.pqcJson?.let { mapper.readValue(it, PqcObservationInput::class.java) },
            r.diagnosticsJson?.let { mapper.readValue(it, RunDiagnosticsInput::class.java) },
            personalData(r).takeIf { PERSONAL_DATA_ROLES.any { it in auth.roles } }, screenshots)
    }

    private fun personalData(run: IntegrationRun): PersonalDataInput? =
        repository.privacySummary(run.subjectId)?.takeIf { it.runId == run.id }?.let {
            PersonalDataInput(it.potentialProcessing, it.traces, it.tableCount, it.categories.toMap(),
                it.specialCategories, it.lifecycleEvidence, it.dataInRepository, it.revision)
        }

    /** One run screenshot; 404 unless it belongs to a run the caller may read. */
    open fun screenshot(runId: Long, screenshotId: Long, auth: Authentication): IntegrationAttachment {
        authorizedRun(runId, auth)
        val attachment = repository.find(IntegrationAttachment::class.java, screenshotId) ?: access.notFound()
        if (attachment.runId != runId || attachment.findingId != null) access.notFound()
        return attachment
    }

    private fun authorizedRun(id: Long, auth: Authentication): Pair<IntegrationRun, IntegrationSubject> {
        val run = repository.find(IntegrationRun::class.java, id) ?: access.notFound()
        val subject = repository.find(IntegrationSubject::class.java, run.subjectId) ?: access.notFound()
        access.requireAsset(subject.assetId, auth)
        return run to subject
    }

    /** Latest personal-data summary per source subject within stored-record scope. */
    open fun privacySummaries(
        page: Int, size: Int, filter: PrivacySummaryFilter, auth: Authentication
    ): IntegrationPage<PrivacySummaryDto> {
        pagination(page, size)
        if (filter.category != null && !IntegrationRunValidator.PRIVACY_CATEGORY.matches(filter.category))
            invalid("Invalid privacy filter")
        val scope = access.storedScope(auth)
        val result = repository.page(IntegrationPrivacySummary::class.java, IntegrationPageQuery.PRIVACY_SUMMARIES,
            mapOf("unscoped" to scope.unscoped, "assets" to scope.assetIds, "asset" to filter.assetId,
                "potential" to filter.potential, "category" to filter.category), page, size)
        val subjects = repository.findMany(IntegrationSubject::class.java, result.content.map { it.subjectId }).associateBy { it.id }
        val assets = repository.findMany(Asset::class.java, subjects.values.map { it.assetId }).associateBy { it.id }
        return mapped(result, result.content.map { summary ->
            val subject = subjects.getValue(summary.subjectId)
            val asset = assets.getValue(subject.assetId)
            PrivacySummaryDto(subject.id!!, asset.id!!, asset.name, asset.owner, subject.scannerId, summary.runId,
                summary.potentialProcessing, summary.traces, summary.tableCount, summary.categories.toMap(),
                summary.specialCategories, summary.lifecycleEvidence, summary.dataInRepository,
                summary.revision, summary.observedAt)
        })
    }

    /** Internal aggregate only; callers exposing this must enforce their ADMIN/SECCHAMPION policy. */
    open fun globalSummary(): IntegrationSummaryDto = summaryFor(null)

    private fun summaryFor(assetIds: Set<Long>?): IntegrationSummaryDto {
        if (assetIds?.isEmpty() == true) return IntegrationSummaryDto(0, 0, 0, 0, 0, 0, 0)
        fun count(query: IntegrationCountQuery) = repository.count(query, assetIds)
        return IntegrationSummaryDto(
            count(IntegrationCountQuery.SCANNERS), count(IntegrationCountQuery.SUBJECTS),
            count(IntegrationCountQuery.HEALTHY), count(IntegrationCountQuery.FAILED),
            count(IntegrationCountQuery.UNSCANNED), count(IntegrationCountQuery.STALE), count(IntegrationCountQuery.FINDINGS)
        )
    }

    private fun authorizedFinding(id: Long, auth: Authentication): IntegrationFinding {
        val finding = repository.find(IntegrationFinding::class.java, id) ?: access.notFound()
        val subject = repository.find(IntegrationSubject::class.java, finding.subjectId) ?: access.notFound()
        access.requireAsset(subject.assetId, auth)
        return finding
    }

    private fun subjectDtos(subjects: List<IntegrationSubject>): List<IntegrationSubjectDto> {
        val assets = repository.findMany(Asset::class.java, subjects.map { it.assetId }).associateBy { it.id }
        val scanners = repository.findMany(IntegrationScanner::class.java, subjects.map { it.scannerId }).associateBy { it.id }
        val repos = repository.findMany(GithubRepository::class.java, subjects.mapNotNull { it.githubRepositoryId }).associateBy { it.id }
        val counts = repository.openCounts(subjects.map { it.id!! })
        return subjects.map { s ->
            val a = assets.getValue(s.assetId)
            val c = scanners.getValue(s.scannerId)
            val r = repos[s.githubRepositoryId]
            IntegrationSubjectDto(s.id!!, s.scannerId, s.assetId, s.githubRepositoryId, a.name, a.uri, a.owner,
                r?.githubInstance, r?.githubRepoId, s.lastStatus, s.lastScanAt, s.lastSuccessfulScanAt,
                c.enabled && isStale(s, c.staleAfterHours), counts[s.id] ?: 0,
                a.cloudAccountId, s.targetUrl)
        }
    }

    /** Overdue since the last success, unless a recent deliberate skip shows the scans still run. */
    private fun isStale(subject: IntegrationSubject, staleHours: Int): Boolean {
        val cutoff = Instant.now().minusSeconds(staleHours * 3600L)
        val skippedRecently = subject.lastStatus == "SKIPPED" && subject.lastScanAt?.let { it >= cutoff } == true
        return !skippedRecently && (subject.lastSuccessfulScanAt ?: subject.createdAt) < cutoff
    }

    private fun findingDtos(findings: List<IntegrationFinding>): List<IntegrationFindingDto> {
        val subjects = repository.findMany(IntegrationSubject::class.java, findings.map { it.subjectId }).associateBy { it.id }
        val assets = repository.findMany(Asset::class.java, subjects.values.map { it.assetId }).associateBy { it.id }
        val scanners = repository.findMany(IntegrationScanner::class.java, subjects.values.map { it.scannerId }).associateBy { it.id }
        val projections = repository.findMany(Vulnerability::class.java, findings.mapNotNull { it.vulnerabilityId }).associateBy { it.id }
        val attachments = repository.attachmentMetadata(findings.map { it.id!! }).groupBy { it[0] as Long }
        return findings.map { f ->
            val s = subjects.getValue(f.subjectId); val a = assets.getValue(s.assetId); val c = scanners.getValue(s.scannerId)
            IntegrationFindingDto(f.id!!, c.id!!, c.name, c.source, s.id!!, a.name, a.id!!, s.githubRepositoryId, a.owner,
                f.externalId, f.severity, f.state, f.title, f.description, f.recommendation, f.evidence, f.filePath, f.lineRange,
                f.url, f.confidence, f.engine, f.model, f.commitSha, f.issueUrl, f.fixPrUrl,
                f.firstSeenAt, f.lastSeenAt, f.resolvedAt, f.vulnerabilityId?.takeIf { it in projections },
                projections[f.vulnerabilityId]?.excepted ?: false,
                attachments[f.id].orEmpty().map { IntegrationAttachmentDto(it[1] as Long, it[2] as String, it[3] as String) },
                f.ruleId, f.cwe, f.owasp, f.validation, f.suppressed == true, f.detectedBy?.split('\n').orEmpty())
        }
    }

    private fun pagination(page: Int, size: Int) { if (page !in 0..100000 || size !in 1..MAX_PAGE_SIZE) invalid("Invalid pagination") }
    private companion object {
        const val MAX_PAGE_SIZE = 100
        const val CONTRACT_VERSION = 2
        val PERSONAL_DATA_ROLES = listOf("ADMIN", "VULN", "SECCHAMPION")
    }
    private fun invalid(message: String): Nothing = throw HttpStatusException(HttpStatus.BAD_REQUEST, message)
    private fun <T> emptyPage(page: Int, size: Int) = IntegrationPage<T>(emptyList(), 0, 0, page, size)
    private fun <T, R> mapped(page: IntegrationPage<T>, content: List<R>) = IntegrationPage(content, page.totalElements, page.totalPages, page.number, page.size)
}
