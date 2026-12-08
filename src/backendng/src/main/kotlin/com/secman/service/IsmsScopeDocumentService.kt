package com.secman.service

import com.secman.domain.IsmsClassification
import com.secman.domain.IsmsDocument
import com.secman.domain.IsmsDocumentAction
import com.secman.domain.IsmsDocumentStatus
import com.secman.domain.IsmsScope
import com.secman.dto.IsmsDocumentRequest
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsDocumentRepository
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Files the approved clause 4.3 scope as the controlled document of the catalogue's `scope` entry.
 * Every approval adds one DOCX version. Whoever last edited the scope counts as the document's
 * submitter, so approving your own edit leaves the document IN_REVIEW (segregation of duties).
 */
@Singleton
open class IsmsScopeDocumentService(
    private val documentService: IsmsDocumentService,
    private val documents: IsmsDocumentRepository,
    private val catalogue: IsmsAiCatalogue,
    private val writer: IsmsAiDocxWriter
) {
    private companion object {
        val LABEL_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmssSSS").withZone(ZoneOffset.UTC)
        val CONTROL_CHARS = Regex("[\\p{Cntrl}&&[^\\t]]")
    }

    /** Stores [scope] as a new document version and moves the document to review or approved. */
    @Transactional
    open fun publish(scope: IsmsScope, actor: String) {
        val document = draftDocument(actor)
        val label = "scope-" + LABEL_TIME.format(Instant.now())
        val control = IsmsAiDocControl(
            code = document.docCode, title = document.title, version = label,
            classification = document.classification.name, owner = document.owner,
            origin = "Created from the ISMS scope record"
        )
        documentService.uploadVersion(
            documentId = document.id!!,
            originalName = "${document.docCode}-scope.docx",
            bytes = writer.render(control, body(scope)),
            versionLabel = label,
            changeNote = "Created on scope approval",
            actor = actor
        )
        val author = scope.updatedBy ?: actor
        documentService.transition(document.id!!, IsmsDocumentAction.SUBMIT, author)
        if (!author.equals(actor, ignoreCase = true)) {
            documentService.transition(document.id!!, IsmsDocumentAction.APPROVE, actor)
        }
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

    /** Scope text goes in line by line as plain paragraphs, so nothing is read as Markdown. */
    private fun body(scope: IsmsScope): List<IsmsAiBlock> = listOf(
        "Scope statement" to scope.scopeStatement,
        "Boundaries" to scope.boundaries,
        "Exclusions" to scope.exclusions
    ).flatMap { (heading, text) ->
        val lines = text.orEmpty().lines().map { CONTROL_CHARS.replace(it, "") }.filter { it.isNotBlank() }
        listOf(IsmsAiBlock.Heading(1, heading)) + lines.ifEmpty { listOf("-") }.map { IsmsAiBlock.Paragraph(it) }
    }
}
