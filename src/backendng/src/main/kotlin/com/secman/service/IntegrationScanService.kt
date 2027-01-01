package com.secman.service

import com.secman.domain.*
import com.secman.dto.*
import com.secman.repository.IntegrationRepository
import com.secman.repository.PqcTrendSql
import io.micronaut.context.event.ApplicationEventPublisher
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneOffset

/** Validates the complete body before entering the atomic database apply. */
@Singleton
class IntegrationScanService(private val validator: IntegrationRunValidator, private val writer: IntegrationRunWriter) {
    fun submit(request: IntegrationRunRequest, authentication: Authentication): IntegrationRunAck {
        writer.authorize(request.scannerId, request.subjectId, authentication)
        return writer.apply(validator.validate(request), authentication)
    }
}

@Singleton
open class IntegrationRunWriter(
    private val repository: IntegrationRepository,
    private val access: IntegrationAccessService,
    private val exceptions: ExceptionMaterializationService,
    private val events: ApplicationEventPublisher<PqcReadinessDegradedEvent>,
    private val register: com.secman.repository.AwsPublicIpRepository
) {
    private val log = LoggerFactory.getLogger(IntegrationRunWriter::class.java)

    /** Reject unassigned callers before image decoding; apply rechecks under locks after validation. */
    @Transactional
    open fun authorize(scannerId: Long, subjectId: Long, auth: Authentication) {
        val scanner = repository.find(IntegrationScanner::class.java, scannerId) ?: access.notFound()
        access.requireWriter(scanner, auth)
        val subject = repository.find(IntegrationSubject::class.java, subjectId) ?: access.notFound()
        if (subject.scannerId != scanner.id) access.notFound()
        access.requireAsset(subject.assetId, auth)
    }

    /**
     * Like [authorize], but the privacy mail of a direct source run is open to the ADMIN and VULN callers
     * who may submit it. Returns whether the subject belongs to that system scanner.
     */
    @Transactional
    open fun authorizePrivacy(scannerId: Long, subjectId: Long, auth: Authentication): Boolean {
        val scanner = repository.find(IntegrationScanner::class.java, scannerId) ?: access.notFound()
        val direct = scanner.systemKey == IntegrationDirectRunService.SOURCE_SYSTEM_KEY
        if (direct) access.requireDirectWriter(scanner, auth) else access.requireWriter(scanner, auth)
        val subject = repository.find(IntegrationSubject::class.java, subjectId) ?: access.notFound()
        if (subject.scannerId != scanner.id) access.notFound()
        access.requireAsset(subject.assetId, auth)
        return direct
    }

    /** The subject's asset, for display after [authorize] has checked access. */
    @Transactional
    open fun subjectAssetId(subjectId: Long): Long? = repository.find(IntegrationSubject::class.java, subjectId)?.assetId

    /** Applies one validated snapshot atomically: findings, inventory, PQC observation and subject state. */
    @Transactional
    open fun apply(validated: ValidatedIntegrationRun, auth: Authentication, direct: Boolean = false): IntegrationRunAck {
        val request = validated.request
        val scanner = repository.scannerForSubmission(request.scannerId) ?: access.notFound()
        if (direct) access.requireDirectWriter(scanner, auth) else access.requireWriter(scanner, auth)
        val subject = repository.lock(IntegrationSubject::class.java, request.subjectId) ?: access.notFound()
        if (subject.scannerId != scanner.id) access.notFound()
        access.requireAsset(subject.assetId, auth)
        repository.replay(request.scannerId, request.subjectId, request.runKey)?.let {
            if (it.contentDigest != validated.digest) conflict("Run key was already used with different content")
            return ack(it, true)
        }
        if (!IntegrationLifecycle.isNewer(request, subject.lastScanAt)) conflict("A newer or simultaneous snapshot already exists")
        // Also serialize adoption across different scanners bound to the same asset.
        val asset = repository.lock(Asset::class.java, subject.assetId) ?: access.notFound()
        if (register.retiredNow(asset.id!!)) conflict("The address is retired")
        requireSupportedBlocks(scanner.source, request)
        val run = newRun(validated).also(repository::persist)
        request.findings.forEachIndexed { index, input ->
            observe(scanner.source, subject, asset, run, input, validated.attachments[index])
        }
        if (IntegrationLifecycle.resolvesAbsent(request)) resolveAbsent(subject, run, request)
        request.inventory?.let { applyInventory(subject, run, it, request.status) }
        if (request.status != "FAILED" && request.status != "SKIPPED") {
            request.pqc?.let { applyPqc(asset, run, it) }
            request.personalData?.let { applyPersonalData(subject, run, it) }
        }
        storeScreenshots(subject, run, validated.screenshots)
        if (request.status == "SUCCESS" && (scanner.source != "WEB_SECURITY" || answered(request))) {
            asset.recordObservation(LocalDateTime.ofInstant(request.completedAt, ZoneOffset.UTC))
            repository.invalidateCurrentInventoryCaches()
        }
        recordSubjectOutcome(subject, request)
        exceptions.recomputeForAsset(asset.id!!)
        log.info("Integration run accepted: actorId={} scannerId={} subjectId={} runId={} accepted={} resolved={} components={} inventoryComplete={}",
            scanner.serviceUserId, scanner.id, subject.id, run.id, run.accepted, run.resolved,
            request.inventory?.components?.size ?: 0, request.inventory?.completeCoverage ?: false)
        return ack(run, false)
    }

    /** A complete successful snapshot resolves the open findings it no longer contains. */
    private fun resolveAbsent(subject: IntegrationSubject, run: IntegrationRun, request: IntegrationRunRequest) {
        val present = request.findings.mapTo(hashSetOf()) { it.externalId }
        var after = 0L
        do {
            val batch = repository.openFindingPage(subject.id!!, after)
            batch.filter { it.externalId !in present }.forEach { finding ->
                finding.state = "RESOLVED"
                finding.resolvedAt = request.completedAt
                val projection = finding.vulnerabilityId?.let { repository.find(Vulnerability::class.java, it) }
                finding.vulnerabilityId = null
                repository.flush()
                if (projection != null) repository.remove(projection)
                run.resolved++
            }
            after = batch.lastOrNull()?.id ?: after
        } while (batch.size == 500)
    }

    /** A web server answered: its page was reachable, or a TLS probe reached a conclusion. */
    private fun answered(request: IntegrationRunRequest) =
        request.inventory?.exposure?.reachability == "REACHABLE" ||
            (request.pqc != null && request.pqc.status != INCONCLUSIVE)

    private fun newRun(validated: ValidatedIntegrationRun): IntegrationRun {
        val request = validated.request
        return IntegrationRun(scannerId = request.scannerId, subjectId = request.subjectId, runKey = request.runKey,
            contentDigest = validated.digest, status = request.status, completeCoverage = request.completeCoverage,
            startedAt = request.startedAt, completedAt = request.completedAt, metadataJson = request.metadataJson,
            findingsJson = validated.findingsJson, inventoryJson = validated.inventoryJson,
            accepted = request.findings.size, errorCount = request.diagnostics?.errors?.size ?: 0,
            diagnosticsJson = validated.diagnosticsJson, pqcJson = validated.pqcJson)
    }

    private fun recordSubjectOutcome(subject: IntegrationSubject, request: IntegrationRunRequest) {
        subject.lastScanAt = request.completedAt
        subject.lastStatus = request.status
        if (request.status == "SUCCESS") {
            subject.lastSuccessfulScanAt = request.completedAt
            subject.staleNotifiedAt = null
        }
        repository.flush()
    }

    /** Run screenshots are kept for the latest runs of a subject only; older ones are dropped. */
    private fun storeScreenshots(subject: IntegrationSubject, run: IntegrationRun, screenshots: List<ValidatedIntegrationAttachment>) {
        screenshots.forEach {
            repository.persist(IntegrationAttachment(runId = run.id!!, fileName = it.fileName,
                contentType = it.contentType, content = it.bytes))
        }
        repository.deleteScreenshotsBeyond(subject.id!!, SCREENSHOT_RUNS)
    }

    private fun applyPersonalData(subject: IntegrationSubject, run: IntegrationRun, input: PersonalDataInput) {
        val summary = repository.privacySummary(subject.id!!) ?: IntegrationPrivacySummary(subjectId = subject.id!!)
        summary.runId = run.id!!
        summary.potentialProcessing = input.potentialProcessing
        summary.traces = input.traces
        summary.tableCount = input.tableCount
        summary.specialCategories = input.specialCategories
        summary.lifecycleEvidence = input.lifecycleEvidence
        summary.dataInRepository = input.dataInRepository
        summary.revision = input.revision
        summary.observedAt = run.completedAt
        summary.categories.clear()
        summary.categories.putAll(input.categories.orEmpty())
        if (summary.id == null) repository.persist(summary)
    }

    /** Latest observation wins: an older or equal run (e.g. from the other direct mode) never overwrites. */
    private fun applyPqc(asset: Asset, run: IntegrationRun, input: PqcObservationInput) {
        val (host, port) = IntegrationRunValidator.pqcEndpointOrNull(input.endpoint) ?: invalid("Invalid PQC endpoint")
        val stored = repository.pqcObservation(asset.id!!, host, port)
        if (stored != null && run.completedAt <= stored.observedAt) return
        // A failed probe says nothing: the known result stays and visibly ages.
        if (stored != null && stored.status != INCONCLUSIVE && input.status == INCONCLUSIVE) return
        val observation = stored ?: PqcObservation(assetId = asset.id!!, host = host, port = port, firstSeenAt = run.completedAt)
        observation.scannerId = run.scannerId
        observation.lastRunId = run.id!!
        if (stored == null || stored.status != input.status) observation.statusChangedAt = run.completedAt
        // Only a known good endpoint turning bad is reported, so a first import stays silent.
        if (stored != null && stored.status in QUANTUM_SAFE && input.status in QUANTUM_UNSAFE)
            events.publishEvent(PqcReadinessDegradedEvent(asset.id!!))
        observation.status = input.status
        observation.ipAddress = input.ip
        observation.tls13 = input.tls13
        observation.pqGroup = input.pqGroup
        observation.preferredGroup = input.preferredGroup
        observation.draftKyber = input.draftKyber
        observation.reason = input.reason?.filterNot { it.isISOControl() }
        observation.certificateKey = input.certificateKey ?: observation.certificateKey
        observation.certificateSignature = input.certificateSignature ?: observation.certificateSignature
        observation.certificateQuantumVulnerable = input.certificateQuantumVulnerable ?: observation.certificateQuantumVulnerable
        observation.observedAt = run.completedAt
        if (observation.id == null) repository.persist(observation)
        recordPeriod(observation)
    }

    /**
     * Extends the current status period, or starts the next one when the status changed or nothing was
     * observed for longer than the trend trusts. Such a gap ends the old period at its last observation.
     */
    private fun recordPeriod(observation: PqcObservation) {
        val observed = observation.observedAt
        val open = repository.openPqcPeriod(observation.assetId, observation.host, observation.port)
        val gap = open != null &&
            observed > open.lastObservedAt.plus(Duration.ofDays(PqcTrendSql.MAX_OBSERVATION_AGE_DAYS))
        if (open != null && !gap && open.status == observation.status) {
            open.lastObservedAt = observed
            return
        }
        open?.endedAt = if (gap) open.lastObservedAt else observed
        repository.persist(PqcStatusPeriod(assetId = observation.assetId, host = observation.host, port = observation.port,
            status = observation.status, startedAt = observed, lastObservedAt = observed))
    }

    private fun applyInventory(
        subject: IntegrationSubject,
        run: IntegrationRun,
        inventory: WebInventoryInput,
        runStatus: String
    ) {
        inventory.exposure?.let { input ->
            val exposure = repository.webExposure(subject.id!!) ?: WebExposure(subjectId = subject.id!!)
            exposure.lastRunId = run.id!!
            exposure.configuredUrl = input.configuredUrl
            exposure.effectiveUrl = input.effectiveUrl
            exposure.reachability = input.reachability
            exposure.httpStatus = input.httpStatus
            exposure.redirectCount = input.redirectCount
            exposure.vantagePoint = input.vantagePoint
            exposure.observedAt = run.completedAt
            if (exposure.id == null) repository.persist(exposure)
        }
        inventory.components.forEach { input ->
            val component = repository.webComponent(subject.id!!, input.componentKey)
                ?: WebComponent(
                    subjectId = subject.id!!,
                    componentKey = input.componentKey,
                    firstSeenAt = run.completedAt
                )
            component.category = input.category
            component.name = input.name
            component.version = input.version
            component.confidence = input.confidence
            component.evidenceType = input.evidenceType
            component.evidence = input.evidence
            component.sourceUrl = input.sourceUrl
            component.state = "OPEN"
            component.lastSeenAt = run.completedAt
            component.resolvedAt = null
            component.lastRunId = run.id!!
            if (component.id == null) repository.persist(component)
        }
        if (runStatus == "SUCCESS" && inventory.completeCoverage) {
            val present = inventory.components.mapTo(hashSetOf()) { it.componentKey }
            var after = 0L
            do {
                val batch = repository.openWebComponentPage(subject.id!!, after)
                batch.filter { it.componentKey !in present }.forEach { component ->
                    component.state = "RESOLVED"
                    component.resolvedAt = run.completedAt
                }
                after = batch.lastOrNull()?.id ?: after
            } while (batch.size == 500)
        }
    }

    private fun observe(scannerSource: String, subject: IntegrationSubject, asset: Asset, run: IntegrationRun,
                        input: IntegrationFindingInput, attachments: List<ValidatedIntegrationAttachment>) {
        val finding = repository.finding(subject.id!!, input.externalId) ?: IntegrationFinding(
            subjectId = subject.id!!, externalId = input.externalId, firstSeenAt = run.completedAt
        )
        var projection = finding.vulnerabilityId?.let { repository.find(Vulnerability::class.java, it) }
        if (finding.id == null && input.legacyIds.isNotEmpty()) {
            val candidates = repository.legacyCandidates(asset.id!!, input.legacyIds)
            if (repository.legacyIdentityClaimed(asset.id!!, input.legacyIds) || candidates.size > 1 ||
                candidates.any { it.source != "CLI_MANUAL" || repository.projectionClaimed(it.id!!) }) conflict("Legacy finding adoption conflicts")
            projection = candidates.singleOrNull()
            projection?.let {
                val original = (it.firstSeenAt ?: it.scanTimestamp).toInstant(ZoneOffset.UTC)
                if (original < finding.firstSeenAt) finding.firstSeenAt = original
                finding.projectionKey = it.vulnerabilityId!!
                finding.projectionProduct = it.vulnerableProductVersions
            }
        }
        val timestamp = LocalDateTime.ofInstant(run.completedAt, ZoneOffset.UTC)
        val newProjection = projection == null
        if (projection == null) projection = Vulnerability(asset = asset, scanTimestamp = timestamp)
        if (finding.projectionKey.isEmpty()) {
            finding.projectionKey = identifier(run.scannerId, subject.id!!, input.externalId)
            finding.projectionProduct = if (scannerSource == "WEB_SECURITY") "Webserver" else input.externalId
        }
        projection.vulnerabilityId = finding.projectionKey
        projection.source = com.secman.constants.VulnerabilitySources.INTEGRATION
        projection.cvssSeverity = when (input.severity) {
            "INFO" -> "Informational"
            else -> input.severity.lowercase().replaceFirstChar { it.uppercase() }
        }
        // The stable external ID also anchors PRODUCT-scoped exceptions across title changes.
        projection.vulnerableProductVersions = finding.projectionProduct
        projection.scanTimestamp = timestamp
        projection.firstSeenAt = LocalDateTime.ofInstant(finding.firstSeenAt, ZoneOffset.UTC)
        projection.importTimestamp = timestamp
        if (newProjection) repository.persist(projection)
        finding.vulnerabilityId = projection.id
        finding.state = "OPEN"; finding.resolvedAt = null; finding.lastSeenAt = run.completedAt
        finding.lastRunId = run.id!!
        finding.severity = input.severity; finding.title = input.title; finding.description = input.description
        finding.recommendation = input.recommendation; finding.evidence = input.evidence; finding.filePath = input.filePath
        finding.lineRange = input.lineRange; finding.url = input.url; finding.confidence = input.confidence
        finding.engine = input.engine; finding.model = input.model; finding.commitSha = input.commitSha
        finding.issueUrl = input.issueUrl; finding.fixPrUrl = input.fixPrUrl
        finding.ruleId = input.ruleId; finding.cwe = input.cwe; finding.owasp = input.owasp
        finding.validation = input.validation; finding.suppressed = input.suppressed
        finding.detectedBy = input.detectedBy?.takeIf { it.isNotEmpty() }?.joinToString("\n")
        if (finding.id == null) repository.persist(finding)
        attachments.forEach {
            repository.persist(IntegrationAttachment(findingId = finding.id!!, runId = run.id!!,
                fileName = it.fileName, contentType = it.contentType, content = it.bytes))
        }
    }

    private fun identifier(scannerId: Long, subjectId: Long, externalId: String): String =
        "INT:$scannerId:$subjectId:" + MessageDigest.getInstance("SHA-256").digest(externalId.toByteArray())
            .joinToString("") { "%02x".format(it) }
    private fun ack(run: IntegrationRun, replayed: Boolean) =
        IntegrationRunAck(run.id!!, run.scannerId, run.subjectId, run.status, run.accepted, run.resolved, replayed)
    private fun conflict(message: String): Nothing = throw HttpStatusException(HttpStatus.CONFLICT, message)
    private fun invalid(message: String): Nothing = throw HttpStatusException(HttpStatus.BAD_REQUEST, message)

    private companion object {
        const val INCONCLUSIVE = "INCONCLUSIVE"
        const val SCREENSHOT_RUNS = 3
        val QUANTUM_SAFE = setOf("PQ_PREFERRED", "PQ_SUPPORTED")
        val QUANTUM_UNSAFE = setOf("CLASSICAL_ONLY", "NO_TLS13")
    }
}
