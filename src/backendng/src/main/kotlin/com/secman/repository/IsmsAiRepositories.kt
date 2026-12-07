package com.secman.repository

import com.secman.domain.IsmsAiJob
import com.secman.domain.IsmsAiJobKind
import com.secman.domain.IsmsAiJobStatus
import com.secman.domain.IsmsDocument
import com.secman.domain.IsmsDocumentAiReview
import io.micronaut.data.annotation.Query
import io.micronaut.data.annotation.Repository
import io.micronaut.data.jpa.repository.JpaRepository
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import java.time.Instant
import java.util.Optional

/** Persistence for AI jobs; every list is paged at the query (CLAUDE.md A04). */
@Repository
interface IsmsAiJobRepository : JpaRepository<IsmsAiJob, Long> {
    @Query(value = "SELECT j FROM IsmsAiJob j ORDER BY j.id DESC", countQuery = "SELECT COUNT(j) FROM IsmsAiJob j")
    fun findNewestFirst(pageable: Pageable): Page<IsmsAiJob>

    fun existsByKindAndStatusIn(kind: IsmsAiJobKind, statuses: Collection<IsmsAiJobStatus>): Boolean

    /** Startup recovery: a job left QUEUED or RUNNING by a restart can never finish, so it is closed as failed. */
    @Query(
        "UPDATE IsmsAiJob j SET j.status = :failed, j.error = :error, j.finishedAt = :now, j.updatedAt = :now " +
            "WHERE j.status IN :active"
    )
    fun failInterrupted(failed: IsmsAiJobStatus, error: String, now: Instant, active: Collection<IsmsAiJobStatus>): Int
}

/** Persistence for stored AI reviews. */
@Repository
interface IsmsDocumentAiReviewRepository : JpaRepository<IsmsDocumentAiReview, Long> {
    @Query(
        value = "SELECT r FROM IsmsDocumentAiReview r WHERE r.documentId = :documentId ORDER BY r.id DESC",
        countQuery = "SELECT COUNT(r) FROM IsmsDocumentAiReview r WHERE r.documentId = :documentId"
    )
    fun findByDocument(documentId: Long, pageable: Pageable): Page<IsmsDocumentAiReview>

    /** The newest review of each document, paged so the analysis never loads the whole table. */
    @Query(
        value = """
        SELECT r FROM IsmsDocumentAiReview r
        WHERE r.id = (SELECT MAX(r2.id) FROM IsmsDocumentAiReview r2 WHERE r2.documentId = r.documentId)
        ORDER BY r.id ASC
        """,
        countQuery = """
        SELECT COUNT(r) FROM IsmsDocumentAiReview r
        WHERE r.id = (SELECT MAX(r2.id) FROM IsmsDocumentAiReview r2 WHERE r2.documentId = r.documentId)
        """
    )
    fun findLatestPerDocument(pageable: Pageable): Page<IsmsDocumentAiReview>

    @Query("SELECT COUNT(DISTINCT r.documentId) FROM IsmsDocumentAiReview r")
    fun countReviewedDocuments(): Long
}

/** Document lookups the AI features need beyond IsmsDocumentRepository. */
@Repository
interface IsmsAiDocumentRepository : JpaRepository<IsmsDocument, Long> {
    fun findByDocCode(docCode: String): Optional<IsmsDocument>

    fun findByDocCodeIn(docCodes: Collection<String>): List<IsmsDocument>

    fun findByIdIn(ids: Collection<Long>): List<IsmsDocument>

    fun existsByDocCode(docCode: String): Boolean

    fun countByDocCodeStartingWith(prefix: String): Long

    /** Live documents nobody has reviewed with AI yet. */
    @Query(
        value = """
        SELECT d FROM IsmsDocument d
        WHERE d.status <> com.secman.domain.IsmsDocumentStatus.RETIRED
          AND NOT EXISTS (SELECT 1 FROM IsmsDocumentAiReview r WHERE r.documentId = d.id)
        ORDER BY d.docCode ASC
        """,
        countQuery = """
        SELECT COUNT(d) FROM IsmsDocument d
        WHERE d.status <> com.secman.domain.IsmsDocumentStatus.RETIRED
          AND NOT EXISTS (SELECT 1 FROM IsmsDocumentAiReview r WHERE r.documentId = d.id)
        """
    )
    fun findNeverReviewed(pageable: Pageable): Page<IsmsDocument>
}
