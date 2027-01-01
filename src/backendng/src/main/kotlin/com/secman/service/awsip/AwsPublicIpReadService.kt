package com.secman.service.awsip

import com.secman.domain.AwsPublicIp
import com.secman.domain.IntegrationSubject
import com.secman.dto.AwsIpRegisterCounts
import com.secman.dto.AwsPublicIpDto
import com.secman.dto.AwsPublicIpFilter
import com.secman.dto.AwsPublicIpPage
import com.secman.dto.PqcVerdict
import com.secman.repository.AwsPublicIpQuery
import com.secman.repository.AwsPublicIpRepository
import com.secman.repository.IntegrationRepository
import com.secman.repository.PqcAssetQuery
import com.secman.repository.ScanTargetQuery
import com.secman.repository.ScanTargetRow
import com.secman.service.IntegrationAccessService
import com.secman.service.IntegrationDirectRunService
import com.secman.service.logSafe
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
import java.time.Instant

/** The register as the caller may see it: stored asset scope, paged at the query. */
@Singleton
@Transactional
open class AwsPublicIpReadService(
    private val register: AwsPublicIpRepository,
    private val integrations: IntegrationRepository,
    private val access: IntegrationAccessService
) {
    private companion object {
        val STATES = listOf("ACTIVE", "RETIRED", "ALL")
        const val EXPORT_PAGE_SIZE = 1000
        const val EXPORT_MAX_ROWS = 50_000
        const val DEFAULT_STALE_HOURS = 192
        val EXPORT_HEADERS = listOf("Address", "Account ID", "Label", "Scanned", "Owner", "Source time",
            "First imported", "Last imported", "Retired", "Scan state", "Last scan", "PQC verdict", "Server")
    }

    private val log = LoggerFactory.getLogger(AwsPublicIpReadService::class.java)

    /** Counts cover the whole scope, independent of the filters. */
    open fun list(page: Int, size: Int, filter: AwsPublicIpFilter, auth: Authentication): AwsPublicIpPage {
        if (page !in 0..100000 || size !in 1..100) invalid("Invalid pagination")
        val query = query(filter, auth)
        val total = register.total(query)
        val counts = register.stateCounts(query.unscoped, query.assetIds)
        fun count(matches: (Boolean, Boolean) -> Boolean) = counts.filter { matches(it.first, it.second) }.sumOf { it.third }
        return AwsPublicIpPage(
            dtos(register.page(query, page * size, size), query), page, size, total, ((total + size - 1) / size).toInt(),
            AwsIpRegisterCounts(count { retired, _ -> !retired }, count { retired, s -> !retired && s },
                count { retired, s -> !retired && !s }, count { retired, _ -> retired }))
    }

    /** Streamed page by page, capped in size. */
    open fun export(filter: AwsPublicIpFilter, auth: Authentication): ByteArray {
        val query = query(filter, auth)
        val workbook = SXSSFWorkbook(100)
        try {
            val sheet = workbook.createSheet("Internet-facing addresses")
            writeRow(sheet, 0, EXPORT_HEADERS)
            var rows = 0
            do {
                val batch = dtos(register.page(query, rows, EXPORT_PAGE_SIZE), query)
                batch.forEach { writeRow(sheet, ++rows, cells(it)) }
            } while (batch.size == EXPORT_PAGE_SIZE && rows < EXPORT_MAX_ROWS)
            val truncated = rows == EXPORT_MAX_ROWS && register.total(query) > rows
            if (truncated) writeRow(sheet, rows + 1, listOf("Truncated at $EXPORT_MAX_ROWS rows"))
            log.info("AWS public IPs exported: actor={} state={} rows={} truncated={} outcome=success",
                logSafe(auth.name), query.state, rows, truncated)
            return ByteArrayOutputStream().also { workbook.write(it) }.toByteArray()
        } finally {
            workbook.dispose()
            workbook.close()
        }
    }

    private fun query(filter: AwsPublicIpFilter, auth: Authentication): AwsPublicIpQuery {
        val state = filter.state?.takeIf { it.isNotBlank() } ?: "ACTIVE"
        if (state !in STATES) invalid("Invalid state")
        val search = filter.search?.trim().orEmpty()
        val account = filter.accountId?.trim().orEmpty()
        if (search.length > 200 || account.length > 12) invalid("Invalid filter")
        val pattern = if (search.isEmpty()) ""
        else "%" + search.lowercase().replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"
        val scope = access.storedScope(auth)
        return AwsPublicIpQuery(scope.unscoped, scope.assetIds, state, account, filter.scannable, pattern)
    }

    /** One bounded set of lookups per page. */
    private fun dtos(rows: List<AwsPublicIp>, query: AwsPublicIpQuery): List<AwsPublicIpDto> {
        if (rows.isEmpty()) return emptyList()
        val ids = rows.map { it.assetId }.toSet()
        val assets = register.assets(ids)
        val servers = register.serversByIp(rows.map { it.ip }.toSet(), query.unscoped, query.assetIds).groupBy { it.ip }
        val targets = targets(ids)
        val subjects = integrations.findMany(IntegrationSubject::class.java, targets.values.mapNotNull { it.subjectId })
            .associateBy { it.id }
        val verdicts = integrations.pqcAssetRows(PqcAssetQuery(false, ids, null, -1), 0, ids.size)
            .filter { it.lastObservedAt != null && it.endpointCount > 0 }
            .associate { it.assetId to PqcVerdict.entries[it.rank].name }
        // Whether the asset detail page would open (24-hour currentness).
        val current = integrations.currentAssetIdsAmong((ids + servers.values.map { it.first().id!! }).toList())
        return rows.map { row ->
            val target = targets[row.assetId]
            val server = servers[row.ip]?.firstOrNull()
            AwsPublicIpDto(row.id!!, row.assetId, row.ip, row.accountId, row.label, row.scannable,
                assets[row.assetId]?.owner, row.sourceObservedAt.toString(), row.firstImportedAt.toString(),
                row.lastImportedAt.toString(), row.retiredAt?.toString(), target?.state,
                target?.subjectId?.let { subjects[it]?.lastScanAt?.toString() }, verdicts[row.assetId],
                server?.id, server?.name, row.assetId in current, server?.id in current)
        }
    }

    /** The PQC scan-target state; retired and unscannable addresses are no targets. */
    private fun targets(assetIds: Set<Long>): Map<Long, ScanTargetRow> {
        val scanner = integrations.scannerBySystemKey(IntegrationDirectRunService.MODES.getValue("pqc").systemKey)
        val query = ScanTargetQuery(false, assetIds, scanner?.id ?: -1, true,
            scanner?.staleAfterHours ?: DEFAULT_STALE_HOURS, Instant.now(), "only", false)
        return integrations.scanTargetRows(query, "", 0, assetIds.size).associateBy { it.assetId }
    }

    private fun cells(row: AwsPublicIpDto) = listOf(
        row.ip, row.accountId, row.label, if (row.scannable) "Yes" else "No", row.owner, row.sourceObservedAt,
        row.firstImportedAt, row.lastImportedAt, row.retiredAt, row.scanState, row.lastScanAt, row.pqcVerdict,
        row.serverName
    )

    private fun writeRow(sheet: Sheet, index: Int, values: List<String?>) {
        val row = sheet.createRow(index)
        values.forEachIndexed { column, value -> row.createCell(column).setCellValue(ExcelSanitizer.sanitize(value)) }
    }

    private fun invalid(message: String): Nothing = throw HttpStatusException(HttpStatus.BAD_REQUEST, message)
}
