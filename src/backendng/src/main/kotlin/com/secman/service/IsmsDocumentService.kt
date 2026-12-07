package com.secman.service

import com.secman.domain.IsmsClassification
import com.secman.domain.IsmsDocument
import com.secman.domain.IsmsDocumentAction
import com.secman.domain.IsmsDocumentFile
import com.secman.domain.IsmsDocumentStatus
import com.secman.domain.IsmsDocumentType
import com.secman.domain.IsmsDocumentVersion
import com.secman.dto.IsmsDocumentDto
import com.secman.dto.IsmsDocumentRequest
import com.secman.dto.IsmsDocumentVersionDto
import com.secman.dto.IsmsPage
import com.secman.exception.IsmsNotFoundException
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsDocumentFileRepository
import com.secman.repository.IsmsDocumentRepository
import com.secman.repository.IsmsDocumentVersionRepository
import io.micronaut.context.annotation.Value
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate

/**
 * Controlled ISMS documents (clauses 5.2, 7.5): register, lifecycle and uploaded versions.
 *
 * Lifecycle (docs/ISMS.md): DRAFT -SUBMIT-> IN_REVIEW -APPROVE-> APPROVED -REVISE-> DRAFT,
 * IN_REVIEW -REJECT-> DRAFT, DRAFT/APPROVED -RETIRE-> RETIRED. Approval is refused to the
 * user who submitted the document (segregation of duties, Annex A 5.3).
 */
@Singleton
open class IsmsDocumentService(
    private val documentRepository: IsmsDocumentRepository,
    private val versionRepository: IsmsDocumentVersionRepository,
    private val fileRepository: IsmsDocumentFileRepository,
    @Value("\${secman.isms.max-document-bytes:20971520}") private val maxDocumentBytes: Long
) {
    private val log = LoggerFactory.getLogger(IsmsDocumentService::class.java)

    val maxUploadBytes: Long get() = maxDocumentBytes

    companion object {
        private val DOC_CODE = Regex("^[A-Za-z0-9._-]{1,40}$")
        private val VERSION_LABEL = Regex("^[A-Za-z0-9._-]{1,40}$")
    }

    /** Pages documents with optional status, type and text filters. */
    @Transactional
    open fun list(
        status: IsmsDocumentStatus?,
        docType: IsmsDocumentType?,
        search: String?,
        page: Int?,
        size: Int?
    ): IsmsPage<IsmsDocumentDto> {
        val result = documentRepository.search(status, docType, IsmsInput.likePattern(search), IsmsInput.pageable(page, size))
        return IsmsPage.ofMapped(result, toDtos(result.content))
    }

    @Transactional
    open fun get(id: Long): IsmsDocumentDto = toDtos(listOf(find(id))).single()

    /** Creates a DRAFT document; the document code must be unique. */
    @Transactional
    open fun create(request: IsmsDocumentRequest, actor: String): IsmsDocumentDto {
        val document = IsmsDocument()
        apply(document, request)
        if (documentRepository.existsByDocCode(document.docCode)) throw IsmsValidationException("Document code already exists")
        val saved = documentRepository.save(document)
        log.info("ISMS document {} created by {}", saved.id, IsmsInput.forLog(actor))
        return get(saved.id!!)
    }

    /** A RETIRED document cannot be changed; an APPROVED one gets its next review date recomputed. */
    @Transactional
    open fun update(id: Long, request: IsmsDocumentRequest, actor: String): IsmsDocumentDto {
        val document = find(id)
        if (document.status == IsmsDocumentStatus.RETIRED) throw IsmsValidationException("A retired document cannot be changed")
        apply(document, request)
        documentRepository.findByDocCode(document.docCode).ifPresent {
            if (it.id != id) throw IsmsValidationException("Document code already exists")
        }
        if (document.status == IsmsDocumentStatus.APPROVED) document.nextReviewOn = nextReview(document.lastReviewedOn, document)
        documentRepository.update(document)
        log.info("ISMS document {} updated by {}", id, IsmsInput.forLog(actor))
        return get(id)
    }

    /** Only DRAFT or RETIRED documents can be deleted, so an approved document is retired instead. */
    @Transactional
    open fun delete(id: Long, actor: String) {
        val document = find(id)
        if (document.status != IsmsDocumentStatus.DRAFT && document.status != IsmsDocumentStatus.RETIRED) {
            throw IsmsValidationException("Only draft or retired documents can be deleted")
        }
        documentRepository.delete(document)
        log.info("ISMS document {} deleted by {}", id, IsmsInput.forLog(actor))
    }

    /** Applies a lifecycle action. SUBMIT needs an uploaded version; APPROVE is refused for the user who submitted the document (segregation of duties). */
    @Transactional
    open fun transition(id: Long, action: IsmsDocumentAction?, actor: String): IsmsDocumentDto {
        val document = find(id)
        val requested = IsmsInput.present(action, "Action")
        when (requested) {
            IsmsDocumentAction.SUBMIT -> {
                expect(document, IsmsDocumentStatus.DRAFT)
                if (versionRepository.countByDocumentId(id) == 0L) {
                    throw IsmsValidationException("Upload a version before submitting the document for review")
                }
                document.status = IsmsDocumentStatus.IN_REVIEW
                document.submittedBy = actor
            }
            IsmsDocumentAction.APPROVE -> {
                expect(document, IsmsDocumentStatus.IN_REVIEW)
                if (document.submittedBy.equals(actor, ignoreCase = true)) {
                    throw IsmsValidationException("A document cannot be approved by the user who submitted it")
                }
                val today = LocalDate.now()
                document.status = IsmsDocumentStatus.APPROVED
                document.approvedBy = actor
                document.approvedAt = Instant.now()
                document.lastReviewedOn = today
                document.nextReviewOn = nextReview(today, document)
            }
            IsmsDocumentAction.REJECT -> {
                expect(document, IsmsDocumentStatus.IN_REVIEW)
                document.status = IsmsDocumentStatus.DRAFT
            }
            IsmsDocumentAction.REVISE -> {
                expect(document, IsmsDocumentStatus.APPROVED)
                document.status = IsmsDocumentStatus.DRAFT
            }
            IsmsDocumentAction.RETIRE -> {
                expect(document, IsmsDocumentStatus.DRAFT, IsmsDocumentStatus.APPROVED)
                document.status = IsmsDocumentStatus.RETIRED
            }
        }
        documentRepository.update(document)
        log.info("ISMS document {} {} by {} (outcome=success)", id, requested, IsmsInput.forLog(actor))
        return get(id)
    }

    /** A periodic review that found nothing to change moves the review dates forward. */
    @Transactional
    open fun confirmReview(id: Long, actor: String): IsmsDocumentDto {
        val document = find(id)
        expect(document, IsmsDocumentStatus.APPROVED)
        val today = LocalDate.now()
        document.lastReviewedOn = today
        document.nextReviewOn = nextReview(today, document)
        documentRepository.update(document)
        log.info("ISMS document {} review confirmed by {}", id, IsmsInput.forLog(actor))
        return get(id)
    }

    // ---- Versions --------------------------------------------------------------------------

    @Transactional
    open fun listVersions(documentId: Long): List<IsmsDocumentVersionDto> {
        find(documentId)
        return versionRepository.findByDocumentIdOrderByUploadedAtDesc(documentId).map(::toVersionDto)
    }

    /** Only a DRAFT accepts uploads, so an approved version can never change underneath its approval. The file is validated before anything is stored and hashed with SHA-256. */
    @Transactional
    open fun uploadVersion(
        documentId: Long,
        originalName: String?,
        bytes: ByteArray,
        versionLabel: String?,
        changeNote: String?,
        actor: String
    ): IsmsDocumentVersionDto {
        val document = find(documentId)
        expect(document, IsmsDocumentStatus.DRAFT)
        val label = IsmsInput.required(versionLabel, "Version label", 40)
        if (!VERSION_LABEL.matches(label)) throw IsmsValidationException("Version label may only contain letters, digits, '.', '_' and '-'")
        if (versionRepository.existsByDocumentIdAndVersionLabel(documentId, label)) {
            throw IsmsValidationException("This version label already exists for the document")
        }
        val accepted = IsmsDocumentFileValidator.validate(originalName, bytes, maxDocumentBytes)
        val version = versionRepository.save(
            IsmsDocumentVersion(
                documentId = documentId,
                versionLabel = label,
                filename = accepted.filename,
                contentType = accepted.contentType,
                sizeBytes = bytes.size.toLong(),
                sha256 = sha256(bytes),
                changeNote = IsmsInput.optional(changeNote, "Change note", 1000),
                uploadedBy = actor
            )
        )
        fileRepository.save(IsmsDocumentFile(versionId = version.id!!, content = bytes))
        document.currentVersion = label
        documentRepository.update(document)
        log.info(
            "ISMS document {} version {} uploaded by {} ({} bytes, outcome=success)",
            documentId, version.id, IsmsInput.forLog(actor), bytes.size
        )
        return toVersionDto(version)
    }

    /** A stored version ready to be streamed. */
    data class Download(val filename: String, val contentType: String, val content: ByteArray)

    /** Returns the stored bytes for one version of the given document and logs the actor. */
    @Transactional
    open fun download(documentId: Long, versionId: Long, actor: String): Download {
        val version = versionRepository.findByIdAndDocumentId(versionId, documentId)
            .orElseThrow { IsmsNotFoundException("Document version") }
        val file = fileRepository.findByVersionId(versionId).orElseThrow { IsmsNotFoundException("Document file") }
        log.info("ISMS document {} version {} downloaded by {}", documentId, versionId, IsmsInput.forLog(actor))
        return Download(version.filename, version.contentType, file.content)
    }

    // ---- Mapping ---------------------------------------------------------------------------

    /** Maps a page of documents with one grouped count query instead of one per row. */
    fun toDtos(documents: List<IsmsDocument>): List<IsmsDocumentDto> {
        val ids = documents.mapNotNull { it.id }
        val counts = if (ids.isEmpty()) emptyMap() else versionRepository.countByDocumentIds(ids)
            .associate { (it[0] as Number).toLong() to (it[1] as Number).toLong() }
        val today = LocalDate.now()
        return documents.map { d ->
            IsmsDocumentDto(
                id = d.id!!, docCode = d.docCode, title = d.title, docType = d.docType,
                classification = d.classification, owner = d.owner, description = d.description,
                status = d.status, currentVersion = d.currentVersion, reviewIntervalMonths = d.reviewIntervalMonths,
                lastReviewedOn = d.lastReviewedOn, nextReviewOn = d.nextReviewOn,
                reviewOverdue = isReviewOverdue(d, today),
                submittedBy = d.submittedBy, approvedBy = d.approvedBy, approvedAt = d.approvedAt,
                versionCount = counts[d.id] ?: 0, createdAt = d.createdAt, updatedAt = d.updatedAt
            )
        }
    }

    private fun toVersionDto(v: IsmsDocumentVersion) = IsmsDocumentVersionDto(
        id = v.id!!, versionLabel = v.versionLabel, filename = v.filename, contentType = v.contentType,
        sizeBytes = v.sizeBytes, sha256 = v.sha256, changeNote = v.changeNote,
        uploadedBy = v.uploadedBy, uploadedAt = v.uploadedAt
    )

    private fun apply(document: IsmsDocument, request: IsmsDocumentRequest) {
        val code = IsmsInput.required(request.docCode, "Document code", 40)
        if (!DOC_CODE.matches(code)) throw IsmsValidationException("Document code may only contain letters, digits, '.', '_' and '-'")
        val interval = request.reviewIntervalMonths ?: 12
        if (interval !in 1..60) throw IsmsValidationException("Review interval must be between 1 and 60 months")
        document.docCode = code
        document.title = IsmsInput.required(request.title, "Title")
        document.docType = IsmsInput.present(request.docType, "Document type")
        document.classification = request.classification ?: IsmsClassification.INTERNAL
        document.owner = IsmsInput.optional(request.owner, "Owner")
        document.description = IsmsInput.optional(request.description, "Description", IsmsInput.LONG_TEXT)
        document.reviewIntervalMonths = interval
    }

    private fun expect(document: IsmsDocument, vararg allowed: IsmsDocumentStatus) {
        if (document.status !in allowed) {
            throw IsmsValidationException("This action is not allowed while the document is ${document.status}")
        }
    }

    private fun nextReview(from: LocalDate?, document: IsmsDocument): LocalDate? =
        from?.plusMonths(document.reviewIntervalMonths.toLong())

    private fun find(id: Long): IsmsDocument = documentRepository.findById(id).orElseThrow { IsmsNotFoundException("Document") }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

/** Only an approved document is due for review; drafts and retired documents are not. */
fun isReviewOverdue(document: IsmsDocument, today: LocalDate): Boolean =
    document.status == IsmsDocumentStatus.APPROVED && document.nextReviewOn?.isBefore(today) == true
