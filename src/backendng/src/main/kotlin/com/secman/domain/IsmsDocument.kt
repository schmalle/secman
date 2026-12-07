package com.secman.domain

import jakarta.persistence.Basic
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Lob
import jakarta.persistence.PrePersist
import jakarta.persistence.PreUpdate
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant
import java.time.LocalDate

/**
 * A controlled ISMS document (clauses 5.2 and 7.5): policy, procedure, standard, guideline or
 * record. The lifecycle lives in IsmsDocumentService; never change [status] anywhere else.
 */
@Entity
@Table(name = "isms_document")
class IsmsDocument(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(name = "doc_code", nullable = false, unique = true, length = 40)
    var docCode: String = "",

    @Column(nullable = false)
    var title: String = "",

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(name = "doc_type", nullable = false, length = 20)
    var docType: IsmsDocumentType = IsmsDocumentType.POLICY,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var classification: IsmsClassification = IsmsClassification.INTERNAL,

    var owner: String? = null,

    @Column(columnDefinition = "TEXT")
    var description: String? = null,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: IsmsDocumentStatus = IsmsDocumentStatus.DRAFT,

    @Column(name = "current_version", length = 40)
    var currentVersion: String? = null,

    @Column(name = "review_interval_months", nullable = false)
    var reviewIntervalMonths: Int = 12,

    @Column(name = "last_reviewed_on")
    var lastReviewedOn: LocalDate? = null,

    @Column(name = "next_review_on")
    var nextReviewOn: LocalDate? = null,

    @Column(name = "submitted_by")
    var submittedBy: String? = null,

    @Column(name = "approved_by")
    var approvedBy: String? = null,

    @Column(name = "approved_at")
    var approvedAt: Instant? = null,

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

/** Metadata of one uploaded revision. The bytes are in [IsmsDocumentFile]. */
@Entity
@Table(name = "isms_document_version")
class IsmsDocumentVersion(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(name = "document_id", nullable = false)
    var documentId: Long = 0,

    @Column(name = "version_label", nullable = false, length = 40)
    var versionLabel: String = "",

    @Column(nullable = false)
    var filename: String = "",

    @Column(name = "content_type", nullable = false, length = 120)
    var contentType: String = "",

    @Column(name = "size_bytes", nullable = false)
    var sizeBytes: Long = 0,

    @Column(nullable = false, length = 64)
    var sha256: String = "",

    @Column(name = "change_note", length = 1000)
    var changeNote: String? = null,

    @Column(name = "uploaded_by", nullable = false)
    var uploadedBy: String = "",

    @Column(name = "uploaded_at", nullable = false)
    var uploadedAt: Instant = Instant.now()
)

/**
 * Uploaded bytes, in a side table: `@Basic(fetch = LAZY)` on a `@Lob` is inert without bytecode
 * enhancement, so a blob column on the version row would be loaded by every version listing.
 */
@Entity
@Table(name = "isms_document_file")
class IsmsDocumentFile(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(name = "version_id", nullable = false, unique = true)
    var versionId: Long = 0,

    @Lob
    @Basic(fetch = FetchType.LAZY)
    @Column(nullable = false, columnDefinition = "LONGBLOB")
    var content: ByteArray = ByteArray(0)
)
