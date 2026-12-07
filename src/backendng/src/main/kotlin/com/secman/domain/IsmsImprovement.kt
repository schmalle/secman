package com.secman.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.PrePersist
import jakarta.persistence.PreUpdate
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant
import java.time.LocalDate

/*
 * ISMS performance evaluation and improvement: internal audits (9.2), management review (9.3)
 * and nonconformity / corrective action (10.1, 10.2). Status fields change only through the
 * owning service, which enforces the transition tables in docs/ISMS.md.
 */

@Entity
@Table(name = "isms_audit")
class IsmsAudit(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(nullable = false)
    var title: String = "",

    @Column(columnDefinition = "TEXT")
    var scope: String? = null,

    @Column(columnDefinition = "TEXT")
    var criteria: String? = null,

    @Column(name = "lead_auditor")
    var leadAuditor: String? = null,

    @Column(name = "planned_start")
    var plannedStart: LocalDate? = null,

    @Column(name = "planned_end")
    var plannedEnd: LocalDate? = null,

    @Column(name = "actual_end")
    var actualEnd: LocalDate? = null,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: IsmsAuditStatus = IsmsAuditStatus.PLANNED,

    @Column(columnDefinition = "TEXT")
    var conclusion: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant? = null,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant? = null
) {
    /** Stamps both timestamps on first insert, so callers never set them. */
    @PrePersist
    fun onCreate() {
        createdAt = Instant.now()
        updatedAt = createdAt
    }

    @PreUpdate
    fun onUpdate() {
        updatedAt = Instant.now()
    }
}

/** A finding recorded during an audit; may link to a control and to the corrective action raised from it. */
@Entity
@Table(name = "isms_audit_finding")
class IsmsAuditFinding(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(name = "audit_id", nullable = false)
    var auditId: Long = 0,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(name = "finding_type", nullable = false, length = 20)
    var findingType: IsmsFindingType = IsmsFindingType.OBSERVATION,

    /** Management-system clause such as "9.2", when the finding is not about an Annex A control. */
    @Column(length = 20)
    var clause: String? = null,

    @Column(name = "control_id")
    var controlId: Long? = null,

    @Column(nullable = false, columnDefinition = "TEXT")
    var description: String = "",

    @Column(name = "corrective_action_id")
    var correctiveActionId: Long? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant? = null,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant? = null
) {
    /** Stamps both timestamps on first insert, so callers never set them. */
    @PrePersist
    fun onCreate() {
        createdAt = Instant.now()
        updatedAt = createdAt
    }

    @PreUpdate
    fun onUpdate() {
        updatedAt = Instant.now()
    }
}

/** A management review (clause 9.3) with a snapshot of its inputs; editable only while DRAFT. */
@Entity
@Table(name = "isms_management_review")
class IsmsManagementReview(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(nullable = false)
    var title: String = "",

    @Column(name = "review_date", nullable = false)
    var reviewDate: LocalDate = LocalDate.now(),

    @Column(columnDefinition = "TEXT")
    var attendees: String? = null,

    /** Dashboard JSON frozen at creation, so the record shows what management actually saw. */
    @Column(name = "inputs_snapshot", columnDefinition = "MEDIUMTEXT")
    var inputsSnapshot: String? = null,

    @Column(columnDefinition = "TEXT")
    var discussion: String? = null,

    @Column(columnDefinition = "TEXT")
    var decisions: String? = null,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: IsmsReviewStatus = IsmsReviewStatus.DRAFT,

    @Column(name = "finalized_by")
    var finalizedBy: String? = null,

    @Column(name = "finalized_at")
    var finalizedAt: Instant? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant? = null,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant? = null
) {
    /** Stamps both timestamps on first insert, so callers never set them. */
    @PrePersist
    fun onCreate() {
        createdAt = Instant.now()
        updatedAt = createdAt
    }

    @PreUpdate
    fun onUpdate() {
        updatedAt = Instant.now()
    }
}

/** A nonconformity correction or improvement action (clause 10.2) with its verification trail. */
@Entity
@Table(name = "isms_corrective_action")
class IsmsCorrectiveAction(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var kind: IsmsCorrectiveKind = IsmsCorrectiveKind.NONCONFORMITY,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    var source: IsmsCorrectiveSource = IsmsCorrectiveSource.OTHER,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    var severity: IsmsSeverity? = null,

    @Column(nullable = false)
    var title: String = "",

    @Column(columnDefinition = "TEXT")
    var description: String? = null,

    @Column(name = "root_cause", columnDefinition = "TEXT")
    var rootCause: String? = null,

    /** Immediate fix of the symptom (10.2 a), as opposed to [correctiveAction] on the cause. */
    @Column(columnDefinition = "TEXT")
    var correction: String? = null,

    @Column(name = "corrective_action", columnDefinition = "TEXT")
    var correctiveAction: String? = null,

    var owner: String? = null,

    @Column(name = "due_date")
    var dueDate: LocalDate? = null,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: IsmsCorrectiveStatus = IsmsCorrectiveStatus.OPEN,

    @Column(name = "implemented_by")
    var implementedBy: String? = null,

    @Column(name = "verified_by")
    var verifiedBy: String? = null,

    @Column(name = "verified_at")
    var verifiedAt: Instant? = null,

    @Column(name = "effectiveness_note", columnDefinition = "TEXT")
    var effectivenessNote: String? = null,

    @Column(name = "management_review_id")
    var managementReviewId: Long? = null,

    @Column(name = "control_id")
    var controlId: Long? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant? = null,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant? = null
) {
    val refCode: String get() = "CAPA-" + (id?.toString()?.padStart(4, '0') ?: "new")

    /** Stamps both timestamps on first insert, so callers never set them. */
    @PrePersist
    fun onCreate() {
        createdAt = Instant.now()
        updatedAt = createdAt
    }

    @PreUpdate
    fun onUpdate() {
        updatedAt = Instant.now()
    }
}
