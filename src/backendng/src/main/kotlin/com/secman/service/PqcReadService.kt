package com.secman.service

import com.secman.domain.Asset
import com.secman.domain.PqcObservation
import com.secman.dto.*
import com.secman.repository.IntegrationPageQuery
import com.secman.repository.IntegrationRepository
import com.secman.repository.PqcAssetQuery
import com.secman.util.ExcelSanitizer
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.xssf.streaming.SXSSFWorkbook
import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.time.Instant

/** Post-quantum TLS readiness reads, scoped to stored-record asset authorization and paged at the query. */
@Singleton
@Transactional
open class PqcReadService(private val repository: IntegrationRepository, private val access: IntegrationAccessService) {
    private val log = LoggerFactory.getLogger(PqcReadService::class.java)

    private companion object {
        const val EXPORT_PAGE_SIZE = 500
        val EXPORT_HEADERS = listOf("Asset", "Owner", "AWS account", "Verdict", "Endpoints", "Affected endpoints",
            "Last checked (UTC)", "Seen in last 24 h")
    }

    /** Counts per status, quantum-vulnerable certificates and latest observation within the caller's scope. */
    open fun summary(auth: Authentication): PqcSummaryDto {
        val scope = scope(auth)
        val counts = repository.pqcStatusCounts(scope.unscoped, scope.assets)
        val byStatus = IntegrationRunValidator.PQC_STATUSES.associateWith { counts[it] ?: 0L }
        val byVerdict = PqcVerdict.entries.associate {
            it.name to repository.pqcAssetCount(PqcAssetQuery(scope.unscoped, scope.assets, null, it.ordinal))
        }
        return PqcSummaryDto(byStatus.values.sum(), byStatus, repository.pqcVulnerableCertificates(scope.unscoped, scope.assets),
            repository.pqcLastObserved(scope.unscoped, scope.assets), byVerdict)
    }

    /** One page of assets with their verdict, scoped like [observations]. */
    open fun assets(page: Int, size: Int, filter: PqcAssetFilter, auth: Authentication): PqcAssetPage {
        if (page !in 0..100000 || size !in 1..100) invalid("Invalid pagination")
        val query = assetQuery(filter, auth)
        val total = repository.pqcAssetCount(query)
        return PqcAssetPage(assetPage(query, page * size, size), page, size, total, ((total + size - 1) / size).toInt())
    }

    /** Every asset matching [filter] as a streamed workbook, read page by page. */
    open fun export(filter: PqcAssetFilter, auth: Authentication): ByteArray {
        val query = assetQuery(filter, auth)
        val workbook = SXSSFWorkbook(100)
        try {
            val sheet = workbook.createSheet("Post-quantum readiness")
            writeRow(sheet, 0, EXPORT_HEADERS)
            var rows = 0
            do {
                val batch = assetPage(query, rows, EXPORT_PAGE_SIZE)
                batch.forEach { writeRow(sheet, ++rows, cells(it)) }
            } while (batch.size == EXPORT_PAGE_SIZE)
            log.info("PQC readiness exported: actor={} verdict={} search={} rows={} outcome=success",
                logSafe(auth.name), filter.verdict ?: "ALL", logSafe(filter.search, 200), rows)
            return ByteArrayOutputStream().also { workbook.write(it) }.toByteArray()
        } finally {
            workbook.dispose()
            workbook.close()
        }
    }

    private fun assetQuery(filter: PqcAssetFilter, auth: Authentication): PqcAssetQuery {
        val verdict = filter.verdict?.let { name -> PqcVerdict.entries.find { it.name == name } ?: invalid("Invalid PQC filter") }
        if ((filter.search?.length ?: 0) > 200) invalid("Invalid PQC filter")
        val scope = scope(auth)
        return PqcAssetQuery(scope.unscoped, scope.assets, filter.search?.takeIf { it.isNotBlank() }?.let(::likePattern),
            verdict?.ordinal ?: -1)
    }

    private fun assetPage(query: PqcAssetQuery, offset: Int, limit: Int): List<PqcAssetDto> {
        val rows = repository.pqcAssetRows(query, offset, limit)
        val current = repository.currentAssetIdsAmong(rows.map { it.assetId })
        return rows.map {
            PqcAssetDto(it.assetId, it.assetName, it.owner, it.cloudAccountId, PqcVerdict.entries[it.rank].name,
                it.endpointCount, it.affectedCount, it.lastObservedAt, it.assetId in current)
        }
    }

    private fun cells(row: PqcAssetDto) = listOf(
        row.assetName, row.owner, row.cloudAccountId, PqcVerdict.valueOf(row.verdict).label, row.endpointCount.toString(),
        row.affectedEndpointCount.toString(), row.lastObservedAt.toString(), if (row.current) "Yes" else "No"
    )

    private fun writeRow(sheet: Sheet, index: Int, values: List<String?>) {
        val row = sheet.createRow(index)
        values.forEachIndexed { column, value -> row.createCell(column).setCellValue(ExcelSanitizer.sanitize(value)) }
    }

    /** One page of observations, severity-ordered, validated and scoped before the query runs. */
    open fun observations(page: Int, size: Int, filter: PqcObservationFilter, auth: Authentication): PqcObservationPage {
        if (page !in 0..100000 || size !in 1..100) invalid("Invalid pagination")
        if (filter.status != null && filter.status !in IntegrationRunValidator.PQC_STATUSES ||
            (filter.search?.length ?: 0) > 200) invalid("Invalid PQC filter")
        val scope = scope(auth)
        if (!scope.unscoped && scope.assets.isEmpty()) return PqcObservationPage(emptyList(), page, size, 0, 0)
        val result = repository.page(PqcObservation::class.java, IntegrationPageQuery.PQC_OBSERVATIONS,
            mapOf("unscoped" to scope.unscoped, "assets" to scope.assets.ifEmpty { setOf(-1L) }, "asset" to filter.assetId,
                "status" to filter.status, "search" to filter.search?.takeIf { it.isNotBlank() }?.let(::likePattern)), page, size)
        val assets = repository.findMany(Asset::class.java, result.content.map { it.assetId }).associateBy { it.id }
        return PqcObservationPage(result.content.map { o ->
            PqcObservationDto(o.id!!, o.assetId, assets.getValue(o.assetId).name, o.host, o.port, o.status, o.ipAddress, o.tls13,
                o.pqGroup, o.preferredGroup, o.draftKyber, o.reason, o.certificateKey, o.certificateSignature,
                o.certificateQuantumVulnerable, o.firstSeenAt, o.observedAt)
        }, page, size, result.totalElements, result.totalPages)
    }

    /** Assets by verdict at the end of each of the last [weeks] weeks, oldest first. */
    open fun trend(weeks: Int, assetId: Long?, auth: Authentication): PqcTrendDto {
        if (weeks !in 1..104) invalid("Weeks must be between 1 and 104")
        val scope = scope(auth)
        val now = Instant.now()
        val counts = repository.pqcTrend(scope.unscoped, scope.assets, assetId ?: -1, weeks, now)
            .associate { (week, rank, assets) -> (week to rank) to assets }
        return PqcTrendDto((weeks - 1 downTo 0).map { week ->
            PqcTrendPoint(now.minus(Duration.ofDays(7L * week)),
                PqcVerdict.entries.associate { it.name to (counts[week to it.ordinal] ?: 0L) })
        })
    }

    /** Either every asset (ADMIN, SECCHAMPION) or an explicit authorized ID set. */
    private data class Scope(val unscoped: Boolean, val assets: Set<Long>)

    /** ADMIN and SECCHAMPION are global, so no ID list is materialized for them. */
    private fun scope(auth: Authentication) =
        if ("ADMIN" in auth.roles || "SECCHAMPION" in auth.roles) Scope(true, emptySet()) else Scope(false, access.assetIds(auth))

    /** Lower-cased substring pattern with LIKE wildcards escaped; matches the query's ESCAPE '!'. */
    private fun likePattern(search: String) =
        "%" + search.lowercase().replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"

    private fun invalid(message: String): Nothing = throw HttpStatusException(HttpStatus.BAD_REQUEST, message)
}
