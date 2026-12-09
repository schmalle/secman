package com.secman.service

import com.secman.dto.IsmsPage
import com.secman.repository.IsmsAuditFindingRepository
import com.secman.repository.IsmsAuditRepository
import com.secman.repository.IsmsControlRepository
import com.secman.repository.IsmsCorrectiveActionRepository
import com.secman.repository.IsmsDocumentAiReviewRepository
import com.secman.repository.IsmsDocumentRepository
import com.secman.repository.IsmsManagementReviewRepository
import com.secman.util.ExcelSanitizer
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.apache.poi.ss.usermodel.CellStyle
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
    private val auditService: IsmsAuditService,
    private val contextService: IsmsContextService,
    private val planningService: IsmsPlanningService,
    private val reviewRepository: IsmsManagementReviewRepository,
    private val aiReviewRepository: IsmsDocumentAiReviewRepository,
    private val aiReviewService: IsmsAiReviewService,
    private val scopeRegisters: IsmsScopeRegisterService
) {
    private val log = LoggerFactory.getLogger(IsmsExportService::class.java)

    companion object {
        const val MAX_ROWS = 50_000
        /** Below the 32,767-character limit of an Excel cell. */
        private const val MAX_CELL = 32_000
        private const val PAGE = 500
        private const val SERVICE_PAGE = IsmsInput.MAX_PAGE_SIZE
    }

    /** One register as a worksheet: name, header row and already-stringified rows. */
    class Sheet(val name: String, val headers: List<String>, val rows: List<List<String?>>)

    /** Builds the Statement of Applicability workbook. */
    @Transactional
    open fun statementOfApplicability(actor: String): ByteArray = write(soaSheet(), actor)

    private fun soaSheet(): Sheet {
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
        return Sheet("Statement of Applicability", headers, rows)
    }

    /** Builds the document register workbook, reading in pages. */
    @Transactional
    open fun documents(actor: String): ByteArray = write(documentSheet(), actor)

    private fun documentSheet(): Sheet {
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
        return Sheet("ISMS Documents", headers, rows)
    }

    /** Builds the corrective action workbook, reading in pages. */
    @Transactional
    open fun correctiveActions(actor: String): ByteArray = write(correctiveSheet(), actor)

    private fun correctiveSheet(): Sheet {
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
        return Sheet("Corrective Actions", headers, rows)
    }

    /** Builds the audit findings workbook, reading in pages. */
    @Transactional
    open fun auditFindings(actor: String): ByteArray = write(findingSheet(), actor)

    private fun findingSheet(): Sheet {
        val rows = readPaged({ findingRepository.findAllOrdered(it) }) { page ->
            val titles = auditRepository.findByIdIn(page.map { it.auditId }.toSet()).associate { it.id!! to it.title }
            auditService.toFindingDtos(page).map { f ->
                listOf(
                    titles[f.auditId], f.findingType.name, f.clause, f.controlRef, f.description, f.correctiveActionRef
                )
            }
        }
        val headers = listOf("Audit", "Type", "Clause", "Control", "Description", "Corrective action")
        return Sheet("Audit Findings", headers, rows)
    }

    /**
     * Every register as one sheet for the auditor package, in the order of docs/ISMS.md. The
     * "Document AI reviews" sheet is appended by the caller because it belongs to the AI module.
     */
    @Transactional
    open fun registerSheets(): List<Sheet> = listOf(
        scopeSheet(), issueSheet(), partySheet(), responsibilitySheet(), documentSheet().renamed("Documents"),
        soaSheet(), treatmentSheet(), objectiveSheet(), awarenessSheet(), auditSheet(),
        findingSheet().renamed("Audit findings"), reviewSheet(), correctiveSheet().renamed("Corrective actions"),
        aiReviewSheet()
    ) + scopeRegisterSheets()

    /** The scope document registers, appended after the older registers so existing sheet positions stay put. */
    private fun scopeRegisterSheets(): List<Sheet> = listOf(
        Sheet(
            "Processes", listOf("Area", "Process", "Purpose", "Owner", "In scope", "Objective links"),
            scopeRegisters.listProcesses().map { listOf(it.area, it.name, it.purpose, it.owner, yesNo(it.inScope), it.objectiveIds.size.toString()) }
        ),
        Sheet(
            "Interfaces", listOf("Interface", "Description", "Responsibility", "Party link", "Document link"),
            scopeRegisters.listInterfaces().map { listOf(it.name, it.description, it.responsibility, it.partyId?.toString(), it.documentId?.toString()) }
        ),
        Sheet(
            "Exclusions", listOf("Excluded item", "Justification", "Linked controls"),
            scopeRegisters.listExclusions().map { listOf(it.item, it.justification, it.controlIds.size.toString()) }
        ),
        Sheet(
            "Compliance obligations", listOf("Obligation", "Kind", "Applicability", "Note"),
            scopeRegisters.listCompliance().map { listOf(it.name, it.kind.name, it.applicability.name, it.note) }
        ),
        Sheet(
            "Scope references", listOf("Document link", "External title", "External version", "Content"),
            scopeRegisters.listReferences().map { listOf(it.documentId?.toString(), it.externalTitle, it.externalVersion, it.content) }
        ),
        Sheet(
            "Scope revisions", listOf("Version", "Date", "Decision", "Comment", "Source", "Recorded by"),
            scopeRegisters.listRevisions().map { listOf(it.version, it.revisionDate.toString(), it.decision, it.comment, it.source.name, it.createdBy) }
        )
    )

    private fun yesNo(value: Boolean) = if (value) "Yes" else "No"

    private fun Sheet.renamed(name: String) = Sheet(name, headers, rows)

    private fun scopeSheet(): Sheet {
        val s = contextService.getScope()
        val headers = listOf("Status", "Version", "Scope statement", "Boundaries", "Exclusions", "Approved by", "Approved at", "Updated by")
        val row = listOf(s.status.name, s.version, s.scopeStatement, s.boundaries, s.exclusions, s.approvedBy, s.approvedAt?.toString(), s.updatedBy)
        return Sheet("Scope", headers, listOf(row))
    }

    private fun issueSheet(): Sheet {
        val rows = readServicePages({ p -> contextService.listIssues(null, p, SERVICE_PAGE) }) {
            listOf(it.kind.name, it.title, it.description, it.impact.name, it.treatment)
        }
        return Sheet("Context issues", listOf("Kind", "Title", "Description", "Impact", "Treatment"), rows)
    }

    private fun partySheet(): Sheet {
        val rows = readServicePages({ p -> contextService.listParties(p, SERVICE_PAGE) }) {
            listOf(it.name, it.category.name, it.requirements, it.addressedBy, if (it.inScope) "Yes" else "No")
        }
        return Sheet("Interested parties", listOf("Name", "Category", "Requirements", "Addressed by", "In scope"), rows)
    }

    private fun responsibilitySheet(): Sheet {
        val rows = readServicePages({ p -> contextService.listResponsibilities(p, SERVICE_PAGE) }) {
            listOf(it.roleName, it.responsibilities, it.assignee, it.deputy)
        }
        return Sheet("Responsibilities", listOf("Role", "Responsibilities", "Assignee", "Deputy"), rows)
    }

    private fun treatmentSheet(): Sheet {
        val rows = readServicePages({ p -> planningService.listTreatments(null, p, SERVICE_PAGE) }) {
            listOf(
                it.riskName, it.option.name, it.description, it.owner, it.dueDate?.toString(), it.status.name,
                it.residualRiskLevel?.name, it.acceptedBy, it.acceptedAt?.toString(), if (it.overdue) "Yes" else "No"
            )
        }
        val headers = listOf("Risk", "Option", "Description", "Owner", "Due date", "Status", "Residual risk", "Accepted by", "Accepted at", "Overdue")
        return Sheet("Risk treatments", headers, rows)
    }

    private fun objectiveSheet(): Sheet {
        val rows = readServicePages({ p -> planningService.listObjectives(p, SERVICE_PAGE) }) {
            listOf(
                it.title, it.metric, it.targetValue?.toPlainString(), (it.measuredValue ?: it.currentValue)?.toPlainString(), it.unit,
                it.direction.name, it.kpiSource.name, it.owner, it.dueDate?.toString(), it.trackStatus.name
            )
        }
        val headers = listOf("Title", "Metric", "Target", "Current", "Unit", "Direction", "KPI source", "Owner", "Due date", "Track status")
        return Sheet("Objectives", headers, rows)
    }

    private fun awarenessSheet(): Sheet {
        val rows = readServicePages({ p -> planningService.listAwareness(p, SERVICE_PAGE) }) {
            listOf(
                it.title, it.kind.name, it.audience, if (it.mandatory) "Yes" else "No", it.plannedOn?.toString(), it.completedOn?.toString(),
                it.participantsTarget?.toString(), it.participantsCompleted?.toString(), it.notes
            )
        }
        val headers = listOf("Title", "Kind", "Audience", "Mandatory", "Planned", "Completed", "Target participants", "Completed participants", "Notes")
        return Sheet("Awareness", headers, rows)
    }

    private fun auditSheet(): Sheet {
        val rows = readServicePages({ p -> auditService.list(null, p, SERVICE_PAGE) }) {
            listOf(
                it.title, it.scope, it.criteria, it.leadAuditor, it.plannedStart?.toString(), it.plannedEnd?.toString(),
                it.actualEnd?.toString(), it.status.name, it.conclusion, it.findingCount.toString(), it.openNonconformities.toString()
            )
        }
        val headers = listOf("Title", "Scope", "Criteria", "Lead auditor", "Planned start", "Planned end", "Actual end", "Status", "Conclusion", "Findings", "Open nonconformities")
        return Sheet("Audits", headers, rows)
    }

    private fun reviewSheet(): Sheet {
        val rows = readPaged({ reviewRepository.findAll(it) }) { page ->
            page.map { r ->
                listOf(
                    r.title, r.reviewDate.toString(), r.status.name, r.attendees, r.discussion, r.decisions,
                    r.finalizedBy, r.finalizedAt?.toString()
                )
            }
        }
        val headers = listOf("Title", "Date", "Status", "Attendees", "Discussion", "Decisions", "Finalized by", "Finalized at")
        return Sheet("Management reviews", headers, rows)
    }

    /** Every stored AI review, oldest first, so an auditor sees how a document's assessment evolved. */
    private fun aiReviewSheet(): Sheet {
        val rows = readPaged({ aiReviewRepository.findAll(Pageable.from(it.number, it.size, Sort.of(Sort.Order.asc("id")))) }) { page ->
            val codes = documentRepository.findByIdIn(page.map { it.documentId }.toSet()).associate { it.id to it.docCode }
            page.map { r ->
                val review = aiReviewService.toDto(r)
                val gaps = review.gaps.joinToString("\n") { g -> "${g.severity}${g.clause?.let { c -> " [$c]" } ?: ""}: ${g.finding}" }
                listOf(
                    codes[r.documentId] ?: "#${r.documentId}", r.versionLabel, r.createdAt?.toString(), r.requestedBy, r.model,
                    r.score.toString(), r.verdict.name, r.summary, gaps.take(MAX_CELL)
                )
            }
        }
        val headers = listOf("Document", "Version", "Reviewed at", "Requested by", "Model", "Score", "Verdict", "Summary", "Gaps")
        return Sheet("Document AI reviews", headers, rows)
    }

    /** Reads an IsmsPage-returning service list page by page, bounded by [MAX_ROWS]. */
    private fun <T> readServicePages(fetch: (Int) -> IsmsPage<T>, map: (T) -> List<String?>): List<List<String?>> {
        val rows = mutableListOf<List<String?>>()
        var page = 0
        while (rows.size < MAX_ROWS) {
            val items = fetch(page).items
            items.mapTo(rows, map)
            if (items.size < SERVICE_PAGE) break
            page++
        }
        return rows.take(MAX_ROWS)
    }

    /** One workbook with one sheet per entry; used by the auditor package. */
    fun workbook(sheets: List<Sheet>): ByteArray = renderWorkbook(sheets)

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

    private fun write(sheet: Sheet, actor: String): ByteArray {
        val bytes = renderWorkbook(listOf(sheet))
        log.info("ISMS export '{}' with {} rows by {} (outcome=success)", sheet.name, sheet.rows.size, IsmsInput.forLog(actor))
        return bytes
    }

    private fun renderWorkbook(sheets: List<Sheet>): ByteArray {
        val workbook = SXSSFWorkbook(100)
        try {
            val headerStyle = workbook.createCellStyle().apply {
                fillForegroundColor = IndexedColors.GREY_25_PERCENT.index
                fillPattern = FillPatternType.SOLID_FOREGROUND
                setFont(workbook.createFont().apply { bold = true })
            }
            sheets.forEach { writeSheet(workbook, it, headerStyle) }
            val out = ByteArrayOutputStream()
            workbook.write(out)
            return out.toByteArray()
        } finally {
            workbook.dispose()
            workbook.close()
        }
    }

    private fun writeSheet(workbook: SXSSFWorkbook, data: Sheet, headerStyle: CellStyle) {
        val sheet = workbook.createSheet(data.name)
        val headerRow = sheet.createRow(0)
        data.headers.forEachIndexed { i, h ->
            headerRow.createCell(i).apply { setCellValue(h); cellStyle = headerStyle }
        }
        data.rows.forEachIndexed { r, values ->
            val row = sheet.createRow(r + 1)
            values.forEachIndexed { i, v -> row.createCell(i).setCellValue(ExcelSanitizer.sanitize(v)) }
        }
        data.headers.indices.forEach { sheet.setColumnWidth(it, 24 * 256) }
    }

    fun filename(prefix: String): String = "${prefix}_${LocalDate.now()}.xlsx"
}
