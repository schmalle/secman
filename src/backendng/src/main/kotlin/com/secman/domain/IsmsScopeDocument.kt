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
import jakarta.persistence.Table
import org.hibernate.annotations.BatchSize
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant
import java.time.LocalDate

/*
 * Registers behind the ISMS scope document (ISO/IEC 27001:2022 clause 4.3, docs/ISMS.md). Ids are
 * IDENTITY per CLAUDE.md Hard Principle 3. Links to other records are plain ids so loading a
 * register never drags another entity graph along; the migration cascades or nulls them.
 */

/** A register row the user can put in order. */
interface IsmsOrdered {
    var sortOrder: Int

    /** The database id, null until the row is saved; a function so entities keep their own `id` property. */
    fun rowId(): Long?
}

/** The free-text chapters of the scope document; closed set, so a request value never names a column. */
@Serdeable
enum class IsmsScopeSectionKey { PURPOSE, PHYSICAL_SECURITY, PROCESS_NOTE, SOA_NOTE, COMPLIANCE_INTRO, REVIEW_INTRO, ORG_INTRO }

/** How an obligation reaches the ISMS. TO_CONFIRM is an open item until a person decides. */
@Serdeable
enum class IsmsObligationKind { LEGAL, REGULATORY, CONTRACTUAL, STANDARD, INTERNAL }

/** Whether an obligation is met inside the ISMS, only at an interface, or still undecided. */
@Serdeable
enum class IsmsObligationApplicability { IN_SCOPE, INTERFACE_ONLY, TO_CONFIRM }

/** A legal entity or a location inside the organisational boundary (clause 4.3 a). */
@Serdeable
enum class IsmsEntityKind { LEGAL_ENTITY, LOCATION }

/** Where a revision row came from: written by an approval, or typed in for an older version. */
@Serdeable
enum class IsmsRevisionSource { APPROVAL, MANUAL }

/** Free-text chapter of the scope document, one row per [IsmsScopeSectionKey]. */
@Entity
@Table(name = "isms_scope_section")
class IsmsScopeSection(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(name = "section_key", nullable = false, length = 30)
    var sectionKey: IsmsScopeSectionKey = IsmsScopeSectionKey.PURPOSE,

    @Column(columnDefinition = "TEXT")
    var body: String? = null,

    @Column(name = "updated_by")
    var updatedBy: String? = null,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now()
)

/** The single row of document metadata: cover sheet fields and the names substituted into the text. */
@Entity
@Table(name = "isms_scope_meta")
class IsmsScopeMeta(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(length = 1000)
    var authors: String? = null,

    @Column(name = "owner_unit")
    var ownerUnit: String? = null,

    @Column(name = "approving_body")
    var approvingBody: String? = null,

    @Column(name = "review_cycle")
    var reviewCycle: String? = null,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var classification: IsmsClassification = IsmsClassification.INTERNAL,

    @Column(name = "organisation_name")
    var organisationName: String? = null,

    @Column(name = "isms_unit_name")
    var ismsUnitName: String? = null,

    @Column(name = "updated_by")
    var updatedBy: String? = null,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now()
)

/** A process inside the ISMS (clause 4.3 c): area, name, purpose and owner. */
@Entity
@Table(name = "isms_process")
class IsmsProcess(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(nullable = false, length = 100)
    var area: String = "",

    @Column(nullable = false)
    var name: String = "",

    @Column(columnDefinition = "TEXT")
    var purpose: String? = null,

    var owner: String? = null,

    @Column(name = "in_scope", nullable = false)
    var inScope: Boolean = true,

    @Column(name = "sort_order", nullable = false)
    override var sortOrder: Int = 0,

    @ElementCollection(fetch = FetchType.LAZY)
    @BatchSize(size = 100)
    @CollectionTable(name = "isms_process_objective", joinColumns = [JoinColumn(name = "process_id")])
    @Column(name = "objective_id", nullable = false)
    var objectiveIds: MutableSet<Long> = mutableSetOf()
) : IsmsTimestamped(), IsmsOrdered {
    override fun rowId(): Long? = id
}

/** A deliberate exclusion from the scope (clause 4.3), with the controls it affects. */
@Entity
@Table(name = "isms_scope_exclusion")
class IsmsScopeExclusion(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(nullable = false)
    var item: String = "",

    @Column(nullable = false, columnDefinition = "TEXT")
    var justification: String = "",

    @Column(name = "sort_order", nullable = false)
    override var sortOrder: Int = 0,

    @ElementCollection(fetch = FetchType.LAZY)
    @BatchSize(size = 100)
    @CollectionTable(name = "isms_scope_exclusion_control", joinColumns = [JoinColumn(name = "exclusion_id")])
    @Column(name = "control_id", nullable = false)
    var controlIds: MutableSet<Long> = mutableSetOf()
) : IsmsTimestamped(), IsmsOrdered {
    override fun rowId(): Long? = id
}

/** An interface or dependency on a party outside the scope (clause 4.3 b). */
@Entity
@Table(name = "isms_interface")
class IsmsInterface(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(nullable = false)
    var name: String = "",

    @Column(columnDefinition = "TEXT")
    var description: String? = null,

    @Column(columnDefinition = "TEXT")
    var responsibility: String? = null,

    @Column(name = "party_id")
    var partyId: Long? = null,

    @Column(name = "document_id")
    var documentId: Long? = null,

    @Column(name = "sort_order", nullable = false)
    override var sortOrder: Int = 0
) : IsmsTimestamped(), IsmsOrdered {
    override fun rowId(): Long? = id
}

/** A legal, regulatory, contractual or standard obligation (clause 4.2 c). */
@Entity
@Table(name = "isms_compliance_obligation")
class IsmsComplianceObligation(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(nullable = false)
    var name: String = "",

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var kind: IsmsObligationKind = IsmsObligationKind.LEGAL,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var applicability: IsmsObligationApplicability = IsmsObligationApplicability.TO_CONFIRM,

    @Column(columnDefinition = "TEXT")
    var note: String? = null,

    @Column(name = "party_id")
    var partyId: Long? = null,

    @Column(name = "sort_order", nullable = false)
    override var sortOrder: Int = 0
) : IsmsTimestamped(), IsmsOrdered {
    override fun rowId(): Long? = id
}

/** A reference document: a register document, or an external title such as a standard. */
@Entity
@Table(name = "isms_scope_reference")
class IsmsScopeReference(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(name = "document_id")
    var documentId: Long? = null,

    @Column(name = "external_title")
    var externalTitle: String? = null,

    @Column(name = "external_version", length = 100)
    var externalVersion: String? = null,

    @Column(columnDefinition = "TEXT")
    var content: String? = null,

    @Column(name = "sort_order", nullable = false)
    override var sortOrder: Int = 0
) : IsmsTimestamped(), IsmsOrdered {
    override fun rowId(): Long? = id
}

/** A category of systems or services in scope (chapter 4.4). */
@Entity
@Table(name = "isms_scope_system_category")
class IsmsScopeSystemCategory(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(nullable = false)
    var name: String = "",

    @Column(columnDefinition = "TEXT")
    var description: String? = null,

    @Column(name = "sort_order", nullable = false)
    override var sortOrder: Int = 0
) : IsmsTimestamped(), IsmsOrdered {
    override fun rowId(): Long? = id
}

/** A legal entity or location inside the organisational boundary (chapter 4.2). */
@Entity
@Table(name = "isms_scope_entity")
class IsmsScopeEntity(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(nullable = false)
    var name: String = "",

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var kind: IsmsEntityKind = IsmsEntityKind.LEGAL_ENTITY,

    @Column(columnDefinition = "TEXT")
    var note: String? = null,

    @Column(name = "sort_order", nullable = false)
    override var sortOrder: Int = 0
) : IsmsTimestamped(), IsmsOrdered {
    override fun rowId(): Long? = id
}

/** An event that makes the scope document be reviewed ahead of its cycle (chapter 9). */
@Entity
@Table(name = "isms_scope_review_trigger")
class IsmsScopeReviewTrigger(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(name = "trigger_text", nullable = false, columnDefinition = "TEXT")
    var triggerText: String = "",

    @Column(name = "sort_order", nullable = false)
    override var sortOrder: Int = 0
) : IsmsTimestamped(), IsmsOrdered {
    override fun rowId(): Long? = id
}

/** One line of the revision history; APPROVAL rows are written by approving, MANUAL rows record older versions. */
@Entity
@Table(name = "isms_scope_revision")
class IsmsScopeRevision(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(nullable = false, length = 50)
    var version: String = "",

    @Column(name = "revision_date", nullable = false)
    var revisionDate: LocalDate = LocalDate.now(),

    var decision: String? = null,

    @Column(name = "decision_comment", columnDefinition = "TEXT")
    var decisionComment: String? = null,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var source: IsmsRevisionSource = IsmsRevisionSource.MANUAL,

    @Column(name = "document_version_id")
    var documentVersionId: Long? = null,

    @Column(name = "created_by")
    var createdBy: String? = null
) : IsmsTimestamped()
