package com.secman.domain

import jakarta.persistence.CollectionTable
import jakarta.persistence.Column
import jakarta.persistence.ElementCollection
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.Table
import org.hibernate.annotations.BatchSize
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant
import java.time.LocalDate

/**
 * One row of the Statement of Applicability: an Annex A:2022 control, seeded by
 * IsmsControlSeeder and never created or deleted through the API.
 *
 * Links to requirements, risks and documents are plain id collections rather than entity
 * relations, so loading the SoA never drags the Requirement or Risk graphs along. The
 * migration declares ON DELETE CASCADE on the link tables, so deleting a linked row
 * elsewhere drops the link instead of failing.
 */
@Entity
@Table(name = "isms_control")
class IsmsControl(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(name = "control_ref", nullable = false, unique = true, length = 10)
    var controlRef: String = "",

    /** Major * 100 + minor, so 5.10 sorts after 5.9. */
    @Column(name = "sort_order", nullable = false)
    var sortOrder: Int = 0,

    @Column(nullable = false)
    var title: String = "",

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var theme: IsmsControlTheme = IsmsControlTheme.ORGANIZATIONAL,

    @Column(nullable = false)
    var applicable: Boolean = true,

    @Column(columnDefinition = "TEXT")
    var justification: String? = null,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(name = "implementation_status", nullable = false, length = 20)
    var implementationStatus: IsmsImplementationStatus = IsmsImplementationStatus.NOT_STARTED,

    var owner: String? = null,

    @Column(columnDefinition = "TEXT")
    var evidence: String? = null,

    @Column(name = "last_reviewed_on")
    var lastReviewedOn: LocalDate? = null,

    @Column(name = "updated_by")
    var updatedBy: String? = null,

    @Column(name = "updated_at")
    var updatedAt: Instant? = null,

    @ElementCollection(fetch = FetchType.LAZY)
    @BatchSize(size = 100)
    @CollectionTable(name = "isms_control_requirement", joinColumns = [JoinColumn(name = "control_id")])
    @Column(name = "requirement_id", nullable = false)
    var requirementIds: MutableSet<Long> = mutableSetOf(),

    @ElementCollection(fetch = FetchType.LAZY)
    @BatchSize(size = 100)
    @CollectionTable(name = "isms_control_risk", joinColumns = [JoinColumn(name = "control_id")])
    @Column(name = "risk_id", nullable = false)
    var riskIds: MutableSet<Long> = mutableSetOf(),

    @ElementCollection(fetch = FetchType.LAZY)
    @BatchSize(size = 100)
    @CollectionTable(name = "isms_control_document", joinColumns = [JoinColumn(name = "control_id")])
    @Column(name = "document_id", nullable = false)
    var documentIds: MutableSet<Long> = mutableSetOf()
)
