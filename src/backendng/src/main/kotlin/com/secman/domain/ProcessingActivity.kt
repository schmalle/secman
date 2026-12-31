package com.secman.domain

import jakarta.persistence.CollectionTable
import jakarta.persistence.Column
import jakarta.persistence.ElementCollection
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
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

/** DRAFT can be deleted; once an entry has left DRAFT it is only ever retired, so its history survives. */
enum class ProcessingStatus { DRAFT, ACTIVE, RETIRED }

/** One record of processing activities of the controller, GDPR Art. 30(1). */
@Entity
@Table(name = "processing_activity")
class ProcessingActivity(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(nullable = false)
    var name: String = "",

    var department: String? = null,

    var contact: String? = null,

    @Column(name = "joint_controller", columnDefinition = "TEXT")
    var jointController: String? = null,

    @Column(columnDefinition = "TEXT")
    var purpose: String? = null,

    @Column(name = "legal_basis", columnDefinition = "TEXT")
    var legalBasis: String? = null,

    @Column(name = "data_subjects", columnDefinition = "TEXT")
    var dataSubjects: String? = null,

    @Column(name = "data_categories", columnDefinition = "TEXT")
    var dataCategories: String? = null,

    @Column(columnDefinition = "TEXT")
    var recipients: String? = null,

    @Column(name = "third_country_transfer", nullable = false)
    var thirdCountryTransfer: Boolean = false,

    @Column(name = "third_countries", columnDefinition = "TEXT")
    var thirdCountries: String? = null,

    @Column(name = "transfer_safeguards", columnDefinition = "TEXT")
    var transferSafeguards: String? = null,

    @Column(columnDefinition = "TEXT")
    var retention: String? = null,

    @Column(name = "security_measures", columnDefinition = "TEXT")
    var securityMeasures: String? = null,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: ProcessingStatus = ProcessingStatus.DRAFT,

    @Column(name = "next_review_on")
    var nextReviewOn: LocalDate? = null,

    /** Application Register ids; batched so a page of entries costs one extra select. */
    @ElementCollection
    @BatchSize(size = 200)
    @CollectionTable(name = "processing_activity_application", joinColumns = [JoinColumn(name = "activity_id")])
    @Column(name = "application_id", nullable = false)
    var applicationIds: MutableSet<Long> = mutableSetOf()
) : IsmsTimestamped()

/** One changed field of a [ProcessingActivity]; rows are only ever added. */
@Entity
@Table(name = "processing_activity_history")
class ProcessingActivityHistory(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(name = "activity_id", nullable = false, updatable = false)
    var activityId: Long = 0,

    @Column(name = "changed_at", nullable = false, updatable = false)
    var changedAt: Instant = Instant.now(),

    @Column(name = "changed_by", nullable = false, updatable = false)
    var changedBy: String = "",

    @Column(nullable = false, updatable = false, length = 60)
    var field: String = "",

    @Column(name = "old_value", updatable = false, columnDefinition = "MEDIUMTEXT")
    var oldValue: String? = null,

    @Column(name = "new_value", updatable = false, columnDefinition = "MEDIUMTEXT")
    var newValue: String? = null
)

/** The single row naming controller, representative and data protection officer, Art. 30(1)(a). */
@Entity
@Table(name = "processing_register_settings")
class ProcessingRegisterSettings(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(columnDefinition = "TEXT")
    var controller: String? = null,

    @Column(columnDefinition = "TEXT")
    var representative: String? = null,

    @Column(name = "data_protection_officer", columnDefinition = "TEXT")
    var dataProtectionOfficer: String? = null
) : IsmsTimestamped()
