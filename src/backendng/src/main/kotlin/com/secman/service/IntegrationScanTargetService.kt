package com.secman.service

import com.secman.domain.Asset
import com.secman.domain.IntegrationRun
import com.secman.domain.IntegrationScanner
import com.secman.domain.IntegrationSubject
import com.secman.dto.RunDiagnosticsInput
import com.secman.dto.ScanTargetDto
import com.secman.dto.ScanTargetPage
import com.secman.repository.IntegrationRepository
import com.secman.repository.ScanTargetQuery
import com.secman.repository.ScanTargetRow
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import java.time.Instant

/** Web assets a recurring check should cover, and how that check stands; serves the scanner and the health view. */
@Singleton
@Transactional
open class IntegrationScanTargetService(
    private val repository: IntegrationRepository,
    private val access: IntegrationAccessService,
    private val register: com.secman.repository.AwsPublicIpRepository,
    private val mapper: com.fasterxml.jackson.databind.ObjectMapper
) {
    private companion object {
        val STATES = listOf("NEVER", "OK", "FAILING", "OVERDUE", "SKIPPED")
        val AWS_IP_FILTERS = listOf("include", "exclude", "only")
        /** Applies until the mode's system scanner exists. */
        const val DEFAULT_STALE_HOURS = 192
    }

    /** One page of targets for a direct [mode] with the state counts of the caller's whole scope. */
    open fun targets(
        mode: String, state: String?, page: Int, size: Int, auth: Authentication,
        awsIps: String? = null, includeUnscannable: Boolean = false
    ): ScanTargetPage {
        if (page !in 0..100000 || size !in 1..100) invalid("Invalid pagination")
        val direct = IntegrationDirectRunService.MODES[mode]?.takeIf { mode != IntegrationDirectRunService.SOURCE_MODE }
            ?: invalid("Invalid mode")
        if (state != null && state !in STATES) invalid("Invalid state")
        // A bare address has no matching certificate, so only the PQC check covers addresses by default.
        val addresses = awsIps ?: if (mode == "pqc") "include" else "exclude"
        if (addresses !in AWS_IP_FILTERS) invalid("Invalid awsIps")
        val scanner = repository.scannerBySystemKey(direct.systemKey)
        val staleHours = scanner?.staleAfterHours ?: DEFAULT_STALE_HOURS
        val scope = access.storedScope(auth)
        val query = ScanTargetQuery(scope.unscoped, scope.assetIds, scanner?.id ?: -1, mode == "pqc", staleHours, Instant.now(),
            addresses, includeUnscannable)
        val found = repository.scanTargetCounts(query)
        val counts = STATES.associateWith { found[it] ?: 0L }
        val total = if (state == null) counts.values.sum() else counts.getValue(state)
        val rows = repository.scanTargetRows(query, state.orEmpty(), page * size, size)
        return ScanTargetPage(dtos(rows, staleHours), page, size, total, ((total + size - 1) / size).toInt(), counts)
    }

    private fun dtos(rows: List<ScanTargetRow>, staleHours: Int): List<ScanTargetDto> {
        val assets = repository.findMany(Asset::class.java, rows.map { it.assetId }).associateBy { it.id }
        val subjectIds = rows.mapNotNull { it.subjectId }
        val subjects = repository.findMany(IntegrationSubject::class.java, subjectIds).associateBy { it.id }
        val latest = repository.latestRuns(subjectIds).associateBy { it.subjectId }
        val addressAssets = register.byAssetIds(rows.map { it.assetId }).map { it.assetId }.toSet()
        return rows.map { row ->
            val asset = assets.getValue(row.assetId)
            val subject = row.subjectId?.let(subjects::getValue)
            ScanTargetDto(asset.id!!, asset.name, asset.uri!!.substringBefore('#').substringBefore('?'), asset.cloudAccountId,
                row.state, subject?.lastScanAt, subject?.lastSuccessfulScanAt,
                subject?.takeIf { it.lastScanAt != null }
                    ?.let { dueBase(row.state, it).plusSeconds(staleHours * 3600L) },
                subject?.lastStatus, latest[row.subjectId]?.let(::firstError),
                if (row.assetId in addressAssets) "AWS_IP" else "WEB")
        }
    }

    /** A deliberate skip postpones the next check; otherwise the last success counts. */
    private fun dueBase(state: String, subject: IntegrationSubject): Instant =
        subject.lastScanAt?.takeIf { state == "SKIPPED" } ?: subject.lastSuccessfulScanAt ?: subject.createdAt

    private fun firstError(run: IntegrationRun): String? = run.diagnosticsJson
        ?.let { mapper.readValue(it, RunDiagnosticsInput::class.java).errors?.firstOrNull() }

    private fun invalid(message: String): Nothing = throw HttpStatusException(HttpStatus.BAD_REQUEST, message)
}
