package com.secman.service

import com.secman.domain.IsmsClassification
import com.secman.domain.IsmsDocument
import com.secman.domain.IsmsDocumentAction
import com.secman.domain.IsmsDocumentStatus
import com.secman.domain.IsmsRevisionSource
import com.secman.domain.IsmsScope
import com.secman.domain.IsmsScopeStatus
import com.secman.dto.IsmsDocumentRequest
import com.secman.dto.IsmsScopeFinding
import com.secman.dto.IsmsScopeFindingSeverity
import com.secman.dto.IsmsScopeOverview
import com.secman.dto.IsmsScopePreview
import com.secman.dto.IsmsScopeRevisionDto
import com.secman.exception.IsmsNotFoundException
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsDocumentRepository
import com.secman.repository.IsmsScopeRepository
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Builds, previews and approves the clause 4.3 scope document. [approve] is the ONE approval path:
 * the UI and the MCP tool both call it, so the completeness blockers and the segregation of duties
 * are identical on every channel. Every approval adds one DOCX version to the controlled document of
 * the catalogue's `scope` entry. Whoever last edited the scope counts as the document's submitter,
 * so approving your own edit leaves the document IN_REVIEW.
 */
@Singleton
open class IsmsScopeDocumentService(
    private val documentService: IsmsDocumentService,
    private val documents: IsmsDocumentRepository,
    private val catalogue: IsmsAiCatalogue,
    private val scopeRepository: IsmsScopeRepository,
    private val assembler: IsmsScopeDocumentAssembler,
    private val completeness: IsmsScopeCompletenessService,
    private val docxRenderer: IsmsScopeDocxRenderer,
    private val htmlRenderer: IsmsScopeHtmlRenderer,
    private val registers: IsmsScopeRegisterService
) {
    private val log = LoggerFactory.getLogger(IsmsScopeDocumentService::class.java)

    private companion object {
        val LABEL_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmssSSS").withZone(ZoneOffset.UTC)
        const val DRAFT_LABEL = "DRAFT - not approved"
        const val APPROVED_LABEL = "APPROVED"
        const val DEFAULT_DECISION = "Approved"
    }

    /** The readiness findings for the document as it stands now. */
    @Transactional
    open fun findings(): List<IsmsScopeFinding> {
        val snapshot = assembler.load()
        return completeness.findingsFor(snapshot, assembler.assemble(snapshot, IsmsScopeBuildContext(DRAFT_LABEL, LocalDate.now())))
    }

    /** The registers and the findings as data, for API clients that edit the scope. */
    @Transactional
    open fun overview(): IsmsScopeOverview {
        val snapshot = assembler.load()
        val model = assembler.assemble(snapshot, IsmsScopeBuildContext(DRAFT_LABEL, LocalDate.now()))
        return IsmsScopeOverview(
            snapshot.scope, snapshot.meta, registers.listSections(), snapshot.processes, snapshot.exclusions, snapshot.interfaces,
            snapshot.obligations, snapshot.references, snapshot.categories, snapshot.entities, snapshot.triggers, snapshot.revisions,
            completeness.findingsFor(snapshot, model)
        )
    }

    /** Escaped HTML of the draft plus its findings. */
    @Transactional
    open fun preview(): IsmsScopePreview {
        val snapshot = assembler.load()
        val model = assembler.assemble(snapshot, IsmsScopeBuildContext(DRAFT_LABEL, LocalDate.now()))
        val findings = completeness.findingsFor(snapshot, model)
        return IsmsScopePreview(htmlRenderer.render(model), findings, completeness.approvable(findings))
    }

    /** The draft download: a Word file whose cover says it is not approved. */
    @Transactional
    open fun draftDocx(): ByteArray {
        val snapshot = assembler.load()
        return docxRenderer.render(assembler.assemble(snapshot, IsmsScopeBuildContext(DRAFT_LABEL, LocalDate.now())))
    }

    /**
     * Approves the scope: refuses while a BLOCKER is open, files the document, records the decision
     * in the revision history and logs actor, [channel] and outcome. Returns the approved scope.
     */
    @Transactional
    open fun approve(actor: String, decision: String?, comment: String?, channel: String): IsmsScope {
        val scope = scopeRepository.findAllOrdered().firstOrNull() ?: throw IsmsNotFoundException("Scope")
        val snapshot = assembler.load()
        val draftModel = assembler.assemble(snapshot, IsmsScopeBuildContext(DRAFT_LABEL, LocalDate.now()))
        val blockers = completeness.findingsFor(snapshot, draftModel).filter { it.severity == IsmsScopeFindingSeverity.BLOCKER }
        if (blockers.isNotEmpty()) {
            log.warn("ISMS scope approval refused for {} via {}: {} blockers", IsmsInput.forLog(actor), channel, blockers.size)
            throw IsmsValidationException("The scope document cannot be approved yet: " + blockers.joinToString("; ") { "${it.section}: ${it.message}" })
        }
        val decisionText = IsmsInput.optional(decision, "Decision", 200) ?: DEFAULT_DECISION
        val commentText = IsmsInput.optional(comment, "Comment", 2000)
        val pending = IsmsScopeRevisionDto(0, scope.version.orEmpty(), LocalDate.now(), decisionText, commentText, IsmsRevisionSource.APPROVAL, null, actor, null)
        val approvedModel = assembler.assemble(snapshot, IsmsScopeBuildContext(APPROVED_LABEL, LocalDate.now(), pending))
        scope.status = IsmsScopeStatus.APPROVED
        scope.approvedBy = actor
        scope.approvedAt = Instant.now()
        val versionId = publish(scope, actor, docxRenderer.render(approvedModel))
        registers.recordApproval(scope.version.orEmpty(), decisionText, commentText, versionId, actor)
        log.info("ISMS scope approved by {} via {} (outcome=success, documentVersion={})", IsmsInput.forLog(actor), channel, versionId)
        return scopeRepository.update(scope)
    }

    /** Stores [bytes] as a new document version and moves the document to review or approved; returns the version id. */
    private fun publish(scope: IsmsScope, actor: String, bytes: ByteArray): Long {
        val document = draftDocument(actor)
        val label = "scope-" + LABEL_TIME.format(Instant.now())
        val version = documentService.uploadVersion(
            documentId = document.id!!, originalName = "${document.docCode}-scope.docx", bytes = bytes,
            versionLabel = label, changeNote = "Created on scope approval", actor = actor
        )
        val author = scope.updatedBy ?: actor
        documentService.transition(document.id!!, IsmsDocumentAction.SUBMIT, author)
        if (!author.equals(actor, ignoreCase = true)) {
            documentService.transition(document.id!!, IsmsDocumentAction.APPROVE, actor)
        }
        return version.id
    }

    /** The scope document in DRAFT, created when missing. A retired one was withdrawn on purpose and is not revived. */
    private fun draftDocument(actor: String): IsmsDocument {
        val entry = catalogue.find("scope") ?: error("Catalogue entry 'scope' is missing")
        val existing = documents.findByDocCode(entry.docCode).orElse(null)
        if (existing == null) {
            val created = documentService.create(
                IsmsDocumentRequest(
                    docCode = entry.docCode, title = entry.title, docType = entry.docType,
                    classification = IsmsClassification.INTERNAL, owner = actor, description = entry.purpose
                ),
                actor
            )
            return documents.findById(created.id).orElseThrow()
        }
        if (existing.status == IsmsDocumentStatus.RETIRED) {
            throw IsmsValidationException("Document ${entry.docCode} is retired; delete it before approving the scope")
        }
        existing.status = IsmsDocumentStatus.DRAFT
        return documents.update(existing)
    }
}
