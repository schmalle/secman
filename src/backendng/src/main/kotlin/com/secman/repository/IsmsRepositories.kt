package com.secman.repository

import com.secman.domain.IsmsAudit
import com.secman.domain.IsmsAuditFinding
import com.secman.domain.IsmsAuditStatus
import com.secman.domain.IsmsAwarenessActivity
import com.secman.domain.IsmsContextIssue
import com.secman.domain.IsmsControl
import com.secman.domain.IsmsControlTheme
import com.secman.domain.IsmsCorrectiveAction
import com.secman.domain.IsmsCorrectiveKind
import com.secman.domain.IsmsCorrectiveStatus
import com.secman.domain.IsmsDocument
import com.secman.domain.IsmsDocumentFile
import com.secman.domain.IsmsDocumentStatus
import com.secman.domain.IsmsDocumentType
import com.secman.domain.IsmsDocumentVersion
import com.secman.domain.IsmsImplementationStatus
import com.secman.domain.IsmsInterestedParty
import com.secman.domain.IsmsIssueKind
import com.secman.domain.IsmsManagementReview
import com.secman.domain.IsmsObjective
import com.secman.domain.IsmsResponsibility
import com.secman.domain.IsmsReviewStatus
import com.secman.domain.IsmsRiskTreatment
import com.secman.domain.IsmsScope
import com.secman.domain.IsmsTreatmentStatus
import io.micronaut.data.annotation.Query
import io.micronaut.data.annotation.Repository
import io.micronaut.data.jpa.repository.JpaRepository
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import java.time.LocalDate
import java.util.Optional

/*
 * Repositories of the ISMS workspace. Every list is paged at the query (CLAUDE.md A04) except
 * the Statement of Applicability, which is bounded by the seeded Annex A catalogue.
 */

@Repository
interface IsmsScopeRepository : JpaRepository<IsmsScope, Long> {
    /** The service keeps at most one scope row; ordering makes a stray duplicate deterministic. */
    @Query("SELECT s FROM IsmsScope s ORDER BY s.id ASC")
    fun findAllOrdered(): List<IsmsScope>
}

/** Persistence for context issues. */
@Repository
interface IsmsContextIssueRepository : JpaRepository<IsmsContextIssue, Long> {
    fun findByKind(kind: IsmsIssueKind, pageable: Pageable): Page<IsmsContextIssue>
}

/** Persistence for interested parties. */
@Repository
interface IsmsInterestedPartyRepository : JpaRepository<IsmsInterestedParty, Long>

/** Persistence for role responsibilities. */
@Repository
interface IsmsResponsibilityRepository : JpaRepository<IsmsResponsibility, Long>

/** Persistence for the document register. */
@Repository
interface IsmsDocumentRepository : JpaRepository<IsmsDocument, Long> {
    fun existsByDocCode(docCode: String): Boolean

    fun findByDocCode(docCode: String): Optional<IsmsDocument>

    @Query(
        value = """
        SELECT d FROM IsmsDocument d
        WHERE (:status IS NULL OR d.status = :status)
          AND (:docType IS NULL OR d.docType = :docType)
          AND (:search IS NULL OR LOWER(d.title) LIKE :search OR LOWER(d.docCode) LIKE :search)
        ORDER BY d.docCode ASC
        """,
        countQuery = """
        SELECT COUNT(d) FROM IsmsDocument d
        WHERE (:status IS NULL OR d.status = :status)
          AND (:docType IS NULL OR d.docType = :docType)
          AND (:search IS NULL OR LOWER(d.title) LIKE :search OR LOWER(d.docCode) LIKE :search)
        """
    )
    fun search(status: IsmsDocumentStatus?, docType: IsmsDocumentType?, search: String?, pageable: Pageable): Page<IsmsDocument>

    fun countByStatus(status: IsmsDocumentStatus): Long

    @Query("SELECT COUNT(d) FROM IsmsDocument d WHERE d.status = com.secman.domain.IsmsDocumentStatus.APPROVED AND d.nextReviewOn < :today")
    fun countReviewOverdue(today: LocalDate): Long

    fun findByIdIn(ids: Collection<Long>): List<IsmsDocument>

    /** Ordered and paged so exports can read it in bounded chunks. */
    @Query(value = "SELECT d FROM IsmsDocument d ORDER BY d.docCode ASC", countQuery = "SELECT COUNT(d) FROM IsmsDocument d")
    fun findAllOrdered(pageable: Pageable): Page<IsmsDocument>
}

/** Persistence for document version metadata; bytes live in a separate table. */
@Repository
interface IsmsDocumentVersionRepository : JpaRepository<IsmsDocumentVersion, Long> {
    fun findByDocumentIdOrderByUploadedAtDesc(documentId: Long): List<IsmsDocumentVersion>

    fun countByDocumentId(documentId: Long): Long

    fun findByIdAndDocumentId(id: Long, documentId: Long): Optional<IsmsDocumentVersion>

    fun existsByDocumentIdAndVersionLabel(documentId: Long, versionLabel: String): Boolean

    @Query("SELECT v.documentId, COUNT(v) FROM IsmsDocumentVersion v WHERE v.documentId IN :documentIds GROUP BY v.documentId")
    fun countByDocumentIds(documentIds: Collection<Long>): List<Array<Any>>
}

/** Persistence for version file contents, kept apart so listings never load blobs. */
@Repository
interface IsmsDocumentFileRepository : JpaRepository<IsmsDocumentFile, Long> {
    /** At most one stored file exists per document version. */
    fun findByVersionId(versionId: Long): Optional<IsmsDocumentFile>
}

/** Persistence for Annex A controls; the catalogue is small and bounded. */
@Repository
interface IsmsControlRepository : JpaRepository<IsmsControl, Long> {
    /** Refs already seeded; the catalogue has 93 rows, so this read is bounded by design. */
    @Query("SELECT c.controlRef FROM IsmsControl c")
    fun findAllControlRefs(): List<String>

    @Query(
        """
        SELECT c FROM IsmsControl c
        WHERE (:theme IS NULL OR c.theme = :theme)
          AND (:status IS NULL OR c.implementationStatus = :status)
          AND (:applicable IS NULL OR c.applicable = :applicable)
          AND (:search IS NULL OR LOWER(c.title) LIKE :search OR c.controlRef LIKE :search)
        ORDER BY c.sortOrder ASC
        """
    )
    fun search(
        theme: IsmsControlTheme?,
        status: IsmsImplementationStatus?,
        applicable: Boolean?,
        search: String?
    ): List<IsmsControl>

    @Query("SELECT c FROM IsmsControl c ORDER BY c.sortOrder ASC")
    fun findAllOrdered(): List<IsmsControl>

    fun countByApplicable(applicable: Boolean): Long

    fun countByApplicableAndImplementationStatus(applicable: Boolean, status: IsmsImplementationStatus): Long

    fun countByIdIn(ids: Collection<Long>): Long

    fun findByIdIn(ids: Collection<Long>): List<IsmsControl>
}

/** Persistence for risk treatments. */
@Repository
interface IsmsRiskTreatmentRepository : JpaRepository<IsmsRiskTreatment, Long> {
    fun findByStatus(status: IsmsTreatmentStatus, pageable: Pageable): Page<IsmsRiskTreatment>

    fun countByStatusIn(statuses: Collection<IsmsTreatmentStatus>): Long

    fun countByStatusInAndDueDateLessThan(statuses: Collection<IsmsTreatmentStatus>, today: LocalDate): Long

    @Query(
        """
        SELECT COUNT(t) FROM IsmsRiskTreatment t
        WHERE t.option = com.secman.domain.IsmsTreatmentOption.ACCEPT
          AND t.acceptedBy IS NULL
          AND t.status <> com.secman.domain.IsmsTreatmentStatus.CANCELLED
        """
    )
    /** Counts ACCEPT treatments still open without a recorded risk acceptance. */
    fun countPendingAcceptance(): Long
}

/** Persistence for objectives. */
@Repository
interface IsmsObjectiveRepository : JpaRepository<IsmsObjective, Long> {
    fun countByIdIn(ids: Collection<Long>): Long
}

/** Persistence for awareness activities. */
@Repository
interface IsmsAwarenessActivityRepository : JpaRepository<IsmsAwarenessActivity, Long> {
    fun countByCompletedOnIsNotNull(): Long

    @Query(
        """
        SELECT AVG(a.participantsCompleted * 100.0 / a.participantsTarget) FROM IsmsAwarenessActivity a
        WHERE a.participantsTarget > 0 AND a.participantsCompleted IS NOT NULL
        """
    )
    fun averageCompletionPercent(): Double?
}

/** Persistence for audits. */
@Repository
interface IsmsAuditRepository : JpaRepository<IsmsAudit, Long> {
    fun findByStatus(status: IsmsAuditStatus, pageable: Pageable): Page<IsmsAudit>

    fun countByStatus(status: IsmsAuditStatus): Long

    fun findFirstByStatusOrderByPlannedStartAsc(status: IsmsAuditStatus): Optional<IsmsAudit>

    /** Batch lookup used by mappers so a page costs one query instead of one per row. */
    fun findByIdIn(ids: Collection<Long>): List<IsmsAudit>
}

/** Persistence for audit findings, including the counts that gate closing an audit. */
@Repository
interface IsmsAuditFindingRepository : JpaRepository<IsmsAuditFinding, Long> {
    fun findByAuditIdOrderByIdAsc(auditId: Long): List<IsmsAuditFinding>

    fun findByIdAndAuditId(id: Long, auditId: Long): Optional<IsmsAuditFinding>

    fun existsByCorrectiveActionId(correctiveActionId: Long): Boolean

    fun findByCorrectiveActionIdIn(ids: Collection<Long>): List<IsmsAuditFinding>

    @Query("SELECT f.auditId, COUNT(f) FROM IsmsAuditFinding f WHERE f.auditId IN :auditIds GROUP BY f.auditId")
    fun countByAuditIds(auditIds: Collection<Long>): List<Array<Any>>

    /** Nonconformity findings per audit whose corrective action is missing or not yet closed. */
    @Query(
        """
        SELECT f.auditId, COUNT(f) FROM IsmsAuditFinding f
        LEFT JOIN IsmsCorrectiveAction c ON c.id = f.correctiveActionId
        WHERE f.auditId IN :auditIds
          AND f.findingType IN (com.secman.domain.IsmsFindingType.MAJOR_NC, com.secman.domain.IsmsFindingType.MINOR_NC)
          AND (c.id IS NULL OR c.status <> com.secman.domain.IsmsCorrectiveStatus.CLOSED)
        GROUP BY f.auditId
        """
    )
    fun countOpenNonconformitiesByAuditIds(auditIds: Collection<Long>): List<Array<Any>>

    @Query(
        """
        SELECT COUNT(f) FROM IsmsAuditFinding f
        WHERE f.auditId = :auditId AND f.correctiveActionId IS NULL
          AND f.findingType IN (com.secman.domain.IsmsFindingType.MAJOR_NC, com.secman.domain.IsmsFindingType.MINOR_NC)
        """
    )
    fun countNonconformitiesWithoutAction(auditId: Long): Long

    @Query(
        value = "SELECT f FROM IsmsAuditFinding f ORDER BY f.auditId ASC, f.id ASC",
        countQuery = "SELECT COUNT(f) FROM IsmsAuditFinding f"
    )
    fun findAllOrdered(pageable: Pageable): Page<IsmsAuditFinding>
}

/** Persistence for management reviews. */
@Repository
interface IsmsManagementReviewRepository : JpaRepository<IsmsManagementReview, Long> {
    /** The latest review with the given status. */
    fun findFirstByStatusOrderByReviewDateDesc(status: IsmsReviewStatus): Optional<IsmsManagementReview>
}

/** Persistence for corrective actions. */
@Repository
interface IsmsCorrectiveActionRepository : JpaRepository<IsmsCorrectiveAction, Long> {
    @Query(
        value = """
        SELECT c FROM IsmsCorrectiveAction c
        WHERE (:status IS NULL OR c.status = :status)
          AND (:kind IS NULL OR c.kind = :kind)
          AND (:search IS NULL OR LOWER(c.title) LIKE :search OR LOWER(COALESCE(c.owner, '')) LIKE :search)
        ORDER BY c.id DESC
        """,
        countQuery = """
        SELECT COUNT(c) FROM IsmsCorrectiveAction c
        WHERE (:status IS NULL OR c.status = :status)
          AND (:kind IS NULL OR c.kind = :kind)
          AND (:search IS NULL OR LOWER(c.title) LIKE :search OR LOWER(COALESCE(c.owner, '')) LIKE :search)
        """
    )
    fun search(status: IsmsCorrectiveStatus?, kind: IsmsCorrectiveKind?, search: String?, pageable: Pageable): Page<IsmsCorrectiveAction>

    fun countByStatus(status: IsmsCorrectiveStatus): Long

    fun countByStatusNotAndDueDateLessThan(status: IsmsCorrectiveStatus, today: LocalDate): Long

    fun countByStatusNotAndSeverity(status: IsmsCorrectiveStatus, severity: com.secman.domain.IsmsSeverity): Long

    @Query(value = "SELECT c FROM IsmsCorrectiveAction c ORDER BY c.id ASC", countQuery = "SELECT COUNT(c) FROM IsmsCorrectiveAction c")
    fun findAllOrdered(pageable: Pageable): Page<IsmsCorrectiveAction>

    fun findByIdIn(ids: Collection<Long>): List<IsmsCorrectiveAction>
}

/**
 * Id/label projections of requirements for SoA linking. Projections, because a full
 * Requirement drags its norms and use cases along and the picker needs two columns.
 */
@Repository
interface IsmsRequirementLookupRepository : io.micronaut.data.repository.GenericRepository<com.secman.domain.Requirement, Long> {
    @Query("SELECT r.id, r.shortreq FROM Requirement r WHERE r.id IN :ids")
    fun findLabels(ids: Collection<Long>): List<Array<Any>>

    @Query("SELECT COUNT(r) FROM Requirement r WHERE r.id IN :ids")
    fun countExisting(ids: Collection<Long>): Long

    @Query(
        value = """
        SELECT r.id, r.shortreq FROM Requirement r
        WHERE r.isCurrent = true AND (:search IS NULL OR LOWER(r.shortreq) LIKE :search)
        ORDER BY r.id ASC
        """,
        countQuery = """
        SELECT COUNT(r) FROM Requirement r
        WHERE r.isCurrent = true AND (:search IS NULL OR LOWER(r.shortreq) LIKE :search)
        """
    )
    /** Paged id and label search for the requirement picker. */
    fun searchLabels(search: String?, pageable: Pageable): Page<Array<Any>>
}

/** Id/name projections of risks for treatment plans and SoA linking. */
@Repository
interface IsmsRiskLookupRepository : io.micronaut.data.repository.GenericRepository<com.secman.domain.Risk, Long> {
    @Query("SELECT r.id, r.name, r.riskLevel, r.status FROM Risk r WHERE r.id IN :ids")
    fun findSummaries(ids: Collection<Long>): List<Array<Any?>>

    @Query("SELECT COUNT(r) FROM Risk r WHERE r.id IN :ids")
    fun countExisting(ids: Collection<Long>): Long

    @Query(
        value = """
        SELECT r.id, r.name, r.riskLevel, r.status FROM Risk r
        WHERE (:search IS NULL OR LOWER(r.name) LIKE :search)
        ORDER BY r.id ASC
        """,
        countQuery = "SELECT COUNT(r) FROM Risk r WHERE (:search IS NULL OR LOWER(r.name) LIKE :search)"
    )
    fun searchSummaries(search: String?, pageable: Pageable): Page<Array<Any?>>
}
