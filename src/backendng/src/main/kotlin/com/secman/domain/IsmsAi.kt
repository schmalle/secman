package com.secman.domain

import io.micronaut.serde.annotation.Serdeable
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant

/** What an AI job does. */
@Serdeable
enum class IsmsAiJobKind { GENERATE, GENERATE_ALL, REVIEW }

/** Job lifecycle: QUEUED -> RUNNING -> SUCCEEDED or FAILED. */
@Serdeable
enum class IsmsAiJobStatus {
    QUEUED, RUNNING, SUCCEEDED, FAILED;

    val active: Boolean get() = this == QUEUED || this == RUNNING
}

/** Overall judgement of a document review. */
@Serdeable
enum class IsmsAiVerdict { ADEQUATE, NEEDS_IMPROVEMENT, INADEQUATE }

/** Weight of one review gap. */
@Serdeable
enum class IsmsAiGapSeverity { HIGH, MEDIUM, LOW }

/**
 * One asynchronous AI run. [progressJson] holds the per-item results of a GENERATE_ALL run; the
 * detail of a failure stays in the server log and only a generic [error] is stored.
 */
@Entity
@Table(name = "isms_ai_job")
class IsmsAiJob(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var kind: IsmsAiJobKind = IsmsAiJobKind.GENERATE,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: IsmsAiJobStatus = IsmsAiJobStatus.QUEUED,

    @Column(name = "document_id")
    var documentId: Long? = null,

    @Column(name = "version_id")
    var versionId: Long? = null,

    @Column(name = "catalogue_code", length = 60)
    var catalogueCode: String? = null,

    @Column(length = 120)
    var model: String? = null,

    @Column(name = "requested_by", nullable = false)
    var requestedBy: String = "",

    @Column(name = "progress_total", nullable = false)
    var progressTotal: Int = 0,

    @Column(name = "progress_done", nullable = false)
    var progressDone: Int = 0,

    @Column(name = "progress_json", columnDefinition = "TEXT")
    var progressJson: String? = null,

    @Column(name = "result_version_id")
    var resultVersionId: Long? = null,

    @Column(name = "result_review_id")
    var resultReviewId: Long? = null,

    @Column(length = 500)
    var error: String? = null,

    @Column(name = "started_at")
    var startedAt: Instant? = null,

    @Column(name = "finished_at")
    var finishedAt: Instant? = null
) : IsmsTimestamped()

/**
 * The stored result of one AI review of one document version. Strengths, gaps and control
 * references are JSON text: they are always read and written as a unit with the review.
 */
@Entity
@Table(name = "isms_document_ai_review")
class IsmsDocumentAiReview(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,

    @Column(name = "document_id", nullable = false)
    var documentId: Long = 0,

    @Column(name = "version_id", nullable = false)
    var versionId: Long = 0,

    @Column(name = "version_label", nullable = false, length = 40)
    var versionLabel: String = "",

    @Column(nullable = false, length = 120)
    var model: String = "",

    @Column(nullable = false)
    var score: Int = 0,

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var verdict: IsmsAiVerdict = IsmsAiVerdict.NEEDS_IMPROVEMENT,

    @Column(nullable = false, columnDefinition = "TEXT")
    var summary: String = "",

    @Column(name = "strengths_json", nullable = false, columnDefinition = "TEXT")
    var strengthsJson: String = "[]",

    @Column(name = "gaps_json", nullable = false, columnDefinition = "TEXT")
    var gapsJson: String = "[]",

    @Column(name = "control_refs_json", nullable = false, columnDefinition = "TEXT")
    var controlRefsJson: String = "[]",

    @Column(name = "requested_by", nullable = false)
    var requestedBy: String = ""
) : IsmsTimestamped()
