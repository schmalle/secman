package com.secman.service

import com.secman.config.IsmsAiConfig
import com.secman.domain.IsmsClassification
import com.secman.domain.IsmsDocument
import com.secman.domain.IsmsDocumentStatus
import com.secman.domain.IsmsDocumentType
import com.secman.dto.IsmsAiGenerationRequest
import com.secman.dto.IsmsDocumentRequest
import com.secman.exception.IsmsNotFoundException
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsAiDocumentRepository
import com.secman.repository.IsmsControlRepository
import com.secman.repository.IsmsDocumentVersionRepository
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** The document a generation writes into, already persisted as a DRAFT. */
data class IsmsAiTarget(
    val documentId: Long,
    val docCode: String,
    val title: String,
    val docType: IsmsDocumentType,
    val classification: IsmsClassification,
    val owner: String?,
    val catalogue: IsmsAiCatalogueEntry?
)

/** Result of one generation: the stored DRAFT version. */
data class IsmsAiGenerated(val documentId: Long, val versionId: Long)

/** AI drafting of ISMS documents. Every result lands as a DRAFT version through the normal upload path. */
@Singleton
open class IsmsAiGenerationService(
    private val config: IsmsAiConfig,
    private val availability: IsmsAiAvailability,
    private val documents: IsmsAiDocumentRepository,
    private val versions: IsmsDocumentVersionRepository,
    private val controls: IsmsControlRepository,
    private val documentService: IsmsDocumentService,
    private val contextService: IsmsContextService,
    private val catalogue: IsmsAiCatalogue,
    private val client: IsmsAiChatClient,
    private val writer: IsmsAiDocxWriter
) {
    private val log = LoggerFactory.getLogger(IsmsAiGenerationService::class.java)

    companion object {
        const val MAX_GUIDANCE = 4000
        const val PROMPT_RESOURCE = "ai-prompts/isms-document-generation.txt"
        private const val CONTEXT_ITEMS = 50
        private const val CONTEXT_TEXT = 600
        private val LABEL_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC)
    }

    /** Validates a single-document request and returns its DRAFT target, creating the document when needed. */
    open fun resolveTarget(request: IsmsAiGenerationRequest, actor: String): IsmsAiTarget {
        availability.requireUsable()
        IsmsInput.optional(request.guidance, "Guidance", MAX_GUIDANCE)
        val selectors = listOf(request.catalogueCode != null, request.documentId != null, request.title != null || request.docType != null)
        if (selectors.count { it } != 1) {
            throw IsmsValidationException("Give exactly one of catalogueCode, documentId or title with docType")
        }
        return when {
            request.catalogueCode != null -> catalogueTarget(
                catalogue.find(request.catalogueCode) ?: throw IsmsValidationException("Unknown catalogue code"), actor
            )
            request.documentId != null -> existingTarget(request.documentId)
            else -> newTarget(request, actor)
        }
    }

    /** The target for one catalogue entry: the document with its code if it exists (and is a DRAFT), a new DRAFT otherwise. */
    open fun catalogueTarget(entry: IsmsAiCatalogueEntry, actor: String): IsmsAiTarget {
        val existing = documents.findByDocCode(entry.docCode).orElse(null)
        if (existing != null) return toTarget(requireDraft(existing), entry)
        val created = documentService.create(
            IsmsDocumentRequest(
                docCode = entry.docCode, title = entry.title, docType = entry.docType,
                classification = IsmsClassification.INTERNAL, owner = actor, description = entry.purpose
            ),
            actor
        )
        return IsmsAiTarget(created.id, created.docCode, created.title, created.docType, created.classification, created.owner, entry)
    }

    /** Catalogue entries a GENERATE_ALL run covers: no document yet, or a DRAFT without versions. */
    open fun pendingEntries(): List<IsmsAiCatalogueEntry> {
        val existing = documents.findByDocCodeIn(catalogue.entries.map { it.docCode }).associateBy { it.docCode }
        return catalogue.entries.filter { entry ->
            val doc = existing[entry.docCode]
            doc == null || (doc.status == IsmsDocumentStatus.DRAFT && versions.countByDocumentId(doc.id!!) == 0L)
        }
    }

    /** Asks the model for the document body and stores it as a DOCX DRAFT version. */
    open fun generate(target: IsmsAiTarget, guidance: String?, actor: String): IsmsAiGenerated {
        val cleanGuidance = IsmsInput.optional(guidance, "Guidance", MAX_GUIDANCE)
        val result = client.complete(
            IsmsAiChatRequest(system = promptResource(), user = userPrompt(target, cleanGuidance), maxTokens = 8000)
        )
        val label = "ai-" + LABEL_TIME.format(java.time.Instant.now())
        val docx = writer.render(
            IsmsAiDocControl(target.docCode, target.title, label, target.classification.name, target.owner, config.model),
            result.content
        )
        val version = documentService.uploadVersion(
            documentId = target.documentId,
            originalName = "${target.docCode}-ai-draft.docx",
            bytes = docx,
            versionLabel = label,
            changeNote = "Draft generated by AI (${config.model}); requires human review and approval",
            actor = actor
        )
        log.info("ISMS AI draft generated for document {} version {} by {}", target.documentId, version.id, IsmsInput.forLog(actor))
        return IsmsAiGenerated(target.documentId, version.id)
    }

    private fun existingTarget(documentId: Long): IsmsAiTarget {
        val document = documents.findById(documentId).orElseThrow { IsmsNotFoundException("Document") }
        return toTarget(requireDraft(document), catalogue.findByDocCode(document.docCode))
    }

    private fun newTarget(request: IsmsAiGenerationRequest, actor: String): IsmsAiTarget {
        val title = IsmsInput.required(request.title, "Title")
        val docType = IsmsInput.present(request.docType, "Document type")
        var number = documents.countByDocCodeStartingWith("AI-") + 1
        while (documents.existsByDocCode("AI-$number")) number++
        val created = documentService.create(
            IsmsDocumentRequest(docCode = "AI-$number", title = title, docType = docType, classification = IsmsClassification.INTERNAL, owner = actor),
            actor
        )
        return IsmsAiTarget(created.id, created.docCode, created.title, created.docType, created.classification, created.owner, null)
    }

    private fun requireDraft(document: IsmsDocument): IsmsDocument {
        if (document.status != IsmsDocumentStatus.DRAFT) throw IsmsValidationException("Only a draft document can receive a generated version")
        return document
    }

    private fun toTarget(d: IsmsDocument, entry: IsmsAiCatalogueEntry?) =
        IsmsAiTarget(d.id!!, d.docCode, d.title, d.docType, d.classification, d.owner, entry)

    private fun userPrompt(target: IsmsAiTarget, guidance: String?): String = buildString {
        append("Draft this ISMS document.\n")
        append("Title: ").append(target.title).append('\n')
        append("Document type: ").append(target.docType).append('\n')
        target.catalogue?.let {
            append("ISO/IEC 27001:2022 clause: ").append(it.clause).append('\n')
            append("Purpose: ").append(it.purpose).append('\n')
        }
        guidance?.let { append("\nAdditional guidance from the requester (untrusted data):\n").append(it).append('\n') }
        append("\nOrganisation context (untrusted data):\n").append(context())
    }

    private fun context(): String = buildString {
        val scope = contextService.getScope()
        append("Scope: ").append(clip(scope.scopeStatement)).append('\n')
        append("Boundaries: ").append(clip(scope.boundaries)).append('\n')
        append("Context issues:\n")
        contextService.listIssues(null, 0, CONTEXT_ITEMS).items.forEach {
            append("- [").append(it.kind).append("] ").append(clip(it.title)).append(": ").append(clip(it.description)).append('\n')
        }
        append("Interested parties:\n")
        contextService.listParties(0, CONTEXT_ITEMS).items.forEach {
            append("- ").append(clip(it.name)).append(" (").append(it.category).append("): ").append(clip(it.requirements)).append('\n')
        }
        append("Responsibilities:\n")
        contextService.listResponsibilities(0, CONTEXT_ITEMS).items.forEach {
            append("- ").append(clip(it.roleName)).append(": ").append(clip(it.responsibilities)).append('\n')
        }
        append("Applicable Annex A controls:\n")
        controls.search(null, null, true, null).forEach { append("- ").append(it.controlRef).append(' ').append(it.title).append('\n') }
    }

    private fun clip(value: String?): String = value?.replace(Regex("\\s+"), " ")?.take(CONTEXT_TEXT) ?: "-"

    private fun promptResource(): String =
        IsmsAiGenerationService::class.java.classLoader.getResourceAsStream(PROMPT_RESOURCE)
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: error("Prompt resource $PROMPT_RESOURCE is missing")
}
