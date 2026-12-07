package com.secman.domain

import io.micronaut.serde.annotation.Serdeable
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
import jakarta.persistence.PrePersist
import jakarta.persistence.PreUpdate
import jakarta.persistence.Table
import org.hibernate.annotations.BatchSize
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

/*
 * ISMS planning and support: risk treatment (6.1.3, 8.3), objectives (6.2) and
 * competence/awareness (7.2, 7.3).
 */

/** A treatment plan for an existing [Risk]. Referenced by id so the Risk graph stays unloaded. */
@Entity
@Table(name = "isms_risk_treatment")
class IsmsRiskTreatment(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(name = "risk_id", nullable = false)
    var riskId: Long = 0,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(name = "treatment_option", nullable = false, length = 20)
    var option: IsmsTreatmentOption = IsmsTreatmentOption.MITIGATE,

    @Column(columnDefinition = "TEXT")
    var description: String? = null,

    var owner: String? = null,

    @Column(name = "due_date")
    var dueDate: LocalDate? = null,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: IsmsTreatmentStatus = IsmsTreatmentStatus.PLANNED,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(name = "residual_risk_level", length = 20)
    var residualRiskLevel: IsmsRiskLevel? = null,

    @Column(name = "accepted_by")
    var acceptedBy: String? = null,

    @Column(name = "accepted_at")
    var acceptedAt: Instant? = null,

    @ElementCollection(fetch = FetchType.LAZY)
    @BatchSize(size = 100)
    @CollectionTable(name = "isms_risk_treatment_control", joinColumns = [JoinColumn(name = "treatment_id")])
    @Column(name = "control_id", nullable = false)
    var controlIds: MutableSet<Long> = mutableSetOf(),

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

/** A measurable information security objective (clause 6.2) with a target. */
@Entity
@Table(name = "isms_objective")
class IsmsObjective(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(nullable = false)
    var title: String = "",

    @Column(columnDefinition = "TEXT")
    var description: String? = null,

    var metric: String? = null,

    @Column(name = "target_value", nullable = false, precision = 12, scale = 2)
    var targetValue: BigDecimal = BigDecimal.ZERO,

    /** Manually maintained value; ignored when [kpiSource] reads a KPI cache. */
    @Column(name = "current_value", precision = 12, scale = 2)
    var currentValue: BigDecimal? = null,

    @Column(length = 40)
    var unit: String? = null,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var direction: IsmsObjectiveDirection = IsmsObjectiveDirection.AT_LEAST,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(name = "kpi_source", nullable = false, length = 30)
    var kpiSource: IsmsKpiSource = IsmsKpiSource.MANUAL,

    var owner: String? = null,

    @Column(name = "due_date")
    var dueDate: LocalDate? = null,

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

/** A training, campaign or briefing that supports awareness (clause 7.3). */
@Entity
@Table(name = "isms_awareness_activity")
@Serdeable
class IsmsAwarenessActivity(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(nullable = false)
    var title: String = "",

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    var kind: IsmsAwarenessKind = IsmsAwarenessKind.TRAINING,

    var audience: String? = null,

    @Column(nullable = false)
    var mandatory: Boolean = false,

    @Column(name = "planned_on")
    var plannedOn: LocalDate? = null,

    @Column(name = "completed_on")
    var completedOn: LocalDate? = null,

    @Column(name = "participants_target")
    var participantsTarget: Int? = null,

    @Column(name = "participants_completed")
    var participantsCompleted: Int? = null,

    @Column(columnDefinition = "TEXT")
    var notes: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant? = null,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant? = null
) {
    /** Null when no target is set, so "no data" is not shown as 0 %. */
    val completionPercent: Double?
        get() {
            val target = participantsTarget ?: return null
            if (target <= 0) return null
            return ((participantsCompleted ?: 0) * 1000L / target) / 10.0
        }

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
