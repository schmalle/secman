package com.secman.domain

import io.micronaut.serde.annotation.Serdeable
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

/*
 * ISMS clause 4 (context, interested parties, scope) and 5.3 (roles). Ids are IDENTITY per
 * CLAUDE.md Hard Principle 3: a bare @GeneratedValue fights the AUTO_INCREMENT column.
 */

/** The single ISMS scope statement (clause 4.3). The service keeps at most one row. */
@Entity
@Table(name = "isms_scope")
@Serdeable
class IsmsScope(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(name = "scope_statement", columnDefinition = "TEXT")
    var scopeStatement: String? = null,

    @Column(columnDefinition = "TEXT")
    var boundaries: String? = null,

    @Column(columnDefinition = "TEXT")
    var exclusions: String? = null,

    @Column(length = 50)
    var version: String? = null,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: IsmsScopeStatus = IsmsScopeStatus.DRAFT,

    @Column(name = "approved_by")
    var approvedBy: String? = null,

    @Column(name = "approved_at")
    var approvedAt: Instant? = null,

    @Column(name = "updated_by")
    var updatedBy: String? = null,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now()
)

/** An internal or external issue relevant to the ISMS (clause 4.1). */
@Entity
@Table(name = "isms_context_issue")
@Serdeable
class IsmsContextIssue(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var kind: IsmsIssueKind = IsmsIssueKind.INTERNAL,

    @Column(nullable = false)
    var title: String = "",

    @Column(columnDefinition = "TEXT")
    var description: String? = null,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var impact: IsmsImpact = IsmsImpact.MEDIUM,

    @Column(columnDefinition = "TEXT")
    var treatment: String? = null,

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

/** An interested party and the requirements it places on the ISMS (clause 4.2). */
@Entity
@Table(name = "isms_interested_party")
@Serdeable
class IsmsInterestedParty(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(nullable = false)
    var name: String = "",

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var category: IsmsPartyCategory = IsmsPartyCategory.OTHER,

    @Column(columnDefinition = "TEXT")
    var requirements: String? = null,

    @Column(name = "addressed_by", columnDefinition = "TEXT")
    var addressedBy: String? = null,

    @Column(name = "in_scope", nullable = false)
    var inScope: Boolean = true,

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

/** A role with its ISMS responsibilities, assignee and deputy (clause 5.3). */
@Entity
@Table(name = "isms_responsibility")
@Serdeable
class IsmsResponsibility(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(name = "role_name", nullable = false)
    var roleName: String = "",

    @Column(columnDefinition = "TEXT")
    var responsibilities: String? = null,

    var assignee: String? = null,

    var deputy: String? = null,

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
