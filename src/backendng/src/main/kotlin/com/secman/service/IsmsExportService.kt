package com.secman.service

import com.secman.repository.IsmsAuditFindingRepository
import com.secman.repository.IsmsAuditRepository
import com.secman.repository.IsmsControlRepository
import com.secman.repository.IsmsCorrectiveActionRepository
import com.secman.repository.IsmsDocumentRepository
import com.secman.util.ExcelSanitizer
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.apache.poi.ss.usermodel.FillPatternType
import org.apache.poi.ss.usermodel.IndexedColors
import org.apache.poi.xssf.streaming.SXSSFWorkbook
import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream
import java.time.LocalDate

/**
 * Excel exports of the ISMS registers. Every text cell goes through ExcelSanitizer (formula
 * and DDE injection, CLAUDE.md A03); rows are read page by page and capped.
 */
@Singleton
open class IsmsExportService(
    private val controlRepository: IsmsControlRepository,
    private val controlService: IsmsControlService,
    private val documentRepository: IsmsDocumentRepository,
    private val documentService: IsmsDocumentService,
    private val correctiveRepository: IsmsCorrectiveActionRepository,
    private val correctiveService: IsmsCorrectiveActionService,
    private val findingRepository: IsmsAuditFindingRepository,
    private val auditRepository: IsmsAuditRepository,
    private val auditService: IsmsAuditService
) {
    private val log = LoggerFactory.getLogger(IsmsExportService::class.java)

    companion object {
        const val MAX_ROWS = 50_000
        private const val PAGE = 500
    }

    /** Builds the Statement of Applicability workbook. */
    @Transactional
    open fun statementOfApplicability(actor: String): ByteArray {
        val controls = controlRepository.findAllOrdered().map { controlService.toDto(it) }
        val documentIds = controls.flatMap { it.documentIds }.toSet()
        val docCodes = if (documentIds.isEmpty()) emptyMap() else documentRepository.findByIdIn(documentIds).associate { it.id!! to it.docCode }
        val rows = controls.map { c ->
            listOf(
                c.controlRef, c.theme.name, c.title, if (c.applicable) "Yes" else "No", c.justification,
                c.implementationStatus.name, c.owner, c.evidence, c.lastReviewedOn?.toString(),
                c.requirementIds.size.toString(), c.riskIds.size.toString(),
                c.documentIds.mapNotNull { docCodes[it] }.joinToString(", ")
            )
        }
        val headers = listOf(
            "Control", "Theme", "Title", "Applicable", "Justification", "Implementation status", "Owner",
            "Evidence", "Last reviewed", "Linked requirements", "Linked risks", "Linked documents"
        )
        return write("Statement of Applicability", headers, rows, actor)
    }

    /** Builds the document register workbook, reading in pages. */
    @Transactional
    open fun documents(actor: String): ByteArray {
        val rows = readPaged({ documentRepository.findAllOrdered(it) }) { page ->
            documentService.toDtos(page).map { d ->
                listOf(
                    d.docCode, d.title, d.docType.name, d.classification.name, d.owner, d.status.name, d.currentVersion,
                    d.reviewIntervalMonths.toString(), d.lastReviewedOn?.toString(), d.nextReviewOn?.toString(),
                    if (d.reviewOverdue) "Yes" else "No", d.approvedBy, d.approvedAt?.toString()
                )
            }
        }
        val headers = listOf(
            "Code", "Title", "Type", "Classification", "Owner", "Status", "Current version", "Review interval (months)",
            "Last reviewed", "Next review", "Review overdue", "Approved by", "Approved at"
        )
        return write("ISMS Documents", headers, rows, actor)
    }

    /** Builds the corrective action workbook, reading in pages. */
    @Transactional
    open fun correctiveActions(actor: String): ByteArray {
        val rows = readPaged({ correctiveRepository.findAllOrdered(it) }) { page ->
            correctiveService.toDtos(page).map { a ->
                listOf(
                    a.refCode, a.kind.name, a.source.name, a.severity?.name, a.title, a.description, a.rootCause,
                    a.correction, a.correctiveAction, a.owner, a.dueDate?.toString(), a.status.name,
                    if (a.overdue) "Yes" else "No", a.verifiedBy, a.verifiedAt?.toString(), a.effectivenessNote
                )
            }
        }
        val headers = listOf(
            "Ref", "Kind", "Source", "Severity", "Title", "Description", "Root cause", "Correction", "Corrective action",
            "Owner", "Due date", "Status", "Overdue", "Verified by", "Verified at", "Effectiveness"
        )
        return write("Corrective Actions", headers, rows, actor)
    }

    /** Builds the audit findings workbook, reading in pages. */
    @Transactional
    open fun auditFindings(actor: String): ByteArray {
        val rows = readPaged({ findingRepository.findAllOrdered(it) }) { page ->
            val titles = auditRepository.findByIdIn(page.map { it.auditId }.toSet()).associate { it.id!! to it.title }
            auditService.toFindingDtos(page).map { f ->
                listOf(
                    titles[f.auditId], f.findingType.name, f.clause, f.controlRef, f.description, f.correctiveActionRef
                )
            }
        }
        val headers = listOf("Audit", "Type", "Clause", "Control", "Description", "Corrective action")
        return write("Audit Findings", headers, rows, actor)
    }

    private fun <E : Any> readPaged(fetch: (Pageable) -> Page<E>, map: (List<E>) -> List<List<String?>>): List<List<String?>> {
        val rows = mutableListOf<List<String?>>()
        var page = 0
        while (rows.size < MAX_ROWS) {
            val result = fetch(Pageable.from(page, PAGE))
            rows.addAll(map(result.content))
            if (result.content.size < PAGE) break
            page++
        }
        return rows.take(MAX_ROWS)
    }

    private fun write(sheetName: String, headers: List<String>, rows: List<List<String?>>, actor: String): ByteArray {
        val workbook = SXSSFWorkbook(100)
        try {
            val sheet = workbook.createSheet(sheetName)
            val headerStyle = workbook.createCellStyle().apply {
                fillForegroundColor = IndexedColors.GREY_25_PERCENT.index
                fillPattern = FillPatternType.SOLID_FOREGROUND
                setFont(workbook.createFont().apply { bold = true })
            }
            val headerRow = sheet.createRow(0)
            headers.forEachIndexed { i, h ->
                headerRow.createCell(i).apply { setCellValue(h); cellStyle = headerStyle }
            }
            rows.forEachIndexed { r, values ->
                val row = sheet.createRow(r + 1)
                values.forEachIndexed { i, v -> row.createCell(i).setCellValue(ExcelSanitizer.sanitize(v)) }
            }
            headers.indices.forEach { sheet.setColumnWidth(it, 24 * 256) }
            val out = ByteArrayOutputStream()
            workbook.write(out)
            log.info("ISMS export '{}' with {} rows by {} (outcome=success)", sheetName, rows.size, IsmsInput.forLog(actor))
            return out.toByteArray()
        } finally {
            workbook.close()
        }
    }

    fun filename(prefix: String): String = "${prefix}_${LocalDate.now()}.xlsx"
}
