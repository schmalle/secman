package com.secman.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.secman.domain.IsmsAuditAction
import com.secman.domain.IsmsAuditStatus
import com.secman.domain.IsmsAwarenessKind
import com.secman.domain.IsmsClassification
import com.secman.domain.IsmsControlTheme
import com.secman.domain.IsmsCorrectiveKind
import com.secman.domain.IsmsCorrectiveSource
import com.secman.domain.IsmsCorrectiveStatus
import com.secman.domain.IsmsDocumentAction
import com.secman.domain.IsmsDocumentStatus
import com.secman.domain.IsmsDocumentType
import com.secman.domain.IsmsFindingType
import com.secman.domain.IsmsImpact
import com.secman.domain.IsmsImplementationStatus
import com.secman.domain.IsmsIssueKind
import com.secman.domain.IsmsKpiSource
import com.secman.domain.IsmsObjectiveDirection
import com.secman.domain.IsmsPartyCategory
import com.secman.domain.IsmsReviewStatus
import com.secman.domain.IsmsRiskLevel
import com.secman.domain.IsmsSeverity
import com.secman.domain.IsmsTrackStatus
import com.secman.domain.IsmsTreatmentOption
import com.secman.domain.IsmsTreatmentStatus
import io.micronaut.data.model.Page
import io.micronaut.serde.annotation.Serdeable
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

/*
 * Request and response shapes of /api/isms (docs/ISMS.md). Requests are separate from the
 * entities so a client can never mass-assign ids, status, approval or audit fields.
 */

@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsPage<T>(val items: List<T>, val total: Long, val page: Int, val size: Int) {
    companion object {
        fun <E : Any, T> of(page: Page<E>, map: (E) -> T): IsmsPage<T> =
            IsmsPage(page.content.map(map), page.totalSize, page.pageNumber, page.size)

        fun <E : Any, T> ofMapped(page: Page<E>, items: List<T>): IsmsPage<T> =
            IsmsPage(items, page.totalSize, page.pageNumber, page.size)
    }
}

/** Id and label of a record offered in a picker. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsLookupItem(val id: Long, val label: String)

/** Read-only view of a risk shown next to controls and treatments. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsRiskSummary(val id: Long, val name: String, val riskLevel: Int?, val status: String?)

// ---- Context & scope -------------------------------------------------------------------

@Serdeable
data class IsmsScopeRequest(
    val scopeStatement: String? = null,
    val boundaries: String? = null,
    val exclusions: String? = null,
    val version: String? = null
)

/** Request body for creating or updating a context issue. */
@Serdeable
data class IsmsContextIssueRequest(
    val kind: IsmsIssueKind? = null,
    val title: String? = null,
    val description: String? = null,
    val impact: IsmsImpact? = null,
    val treatment: String? = null
)

/** Request body for creating or updating an interested party. */
@Serdeable
data class IsmsInterestedPartyRequest(
    val name: String? = null,
    val category: IsmsPartyCategory? = null,
    val requirements: String? = null,
    val addressedBy: String? = null,
    val inScope: Boolean? = null
)

/** Request body for creating or updating a responsibility. */
@Serdeable
data class IsmsResponsibilityRequest(
    val roleName: String? = null,
    val responsibilities: String? = null,
    val assignee: String? = null,
    val deputy: String? = null
)

// ---- Documents -------------------------------------------------------------------------

@Serdeable
data class IsmsDocumentRequest(
    val docCode: String? = null,
    val title: String? = null,
    val docType: IsmsDocumentType? = null,
    val classification: IsmsClassification? = null,
    val owner: String? = null,
    val description: String? = null,
    val reviewIntervalMonths: Int? = null
)

/** Request body naming the lifecycle action to apply to a document. */
@Serdeable
data class IsmsDocumentTransitionRequest(val action: IsmsDocumentAction? = null)

/** Document register row, including computed review dates and overdue flag. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsDocumentDto(
    val id: Long,
    val docCode: String,
    val title: String,
    val docType: IsmsDocumentType,
    val classification: IsmsClassification,
    val owner: String?,
    val description: String?,
    val status: IsmsDocumentStatus,
    val currentVersion: String?,
    val reviewIntervalMonths: Int,
    val lastReviewedOn: LocalDate?,
    val nextReviewOn: LocalDate?,
    val reviewOverdue: Boolean,
    val submittedBy: String?,
    val approvedBy: String?,
    val approvedAt: Instant?,
    val versionCount: Long,
    val createdAt: Instant?,
    val updatedAt: Instant?
)

/** Metadata of one uploaded version; the file bytes are served only by the download endpoint. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsDocumentVersionDto(
    val id: Long,
    val versionLabel: String,
    val filename: String,
    val contentType: String,
    val sizeBytes: Long,
    val sha256: String,
    val changeNote: String?,
    val uploadedBy: String,
    val uploadedAt: Instant
)

// ---- Statement of Applicability ---------------------------------------------------------

@Serdeable
data class IsmsControlRequest(
    val applicable: Boolean? = null,
    val justification: String? = null,
    val implementationStatus: IsmsImplementationStatus? = null,
    val owner: String? = null,
    val evidence: String? = null,
    val lastReviewedOn: LocalDate? = null,
    val requirementIds: List<Long>? = null,
    val riskIds: List<Long>? = null,
    val documentIds: List<Long>? = null
)

/** One Statement of Applicability row. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsControlDto(
    val id: Long,
    val controlRef: String,
    val title: String,
    val theme: IsmsControlTheme,
    val applicable: Boolean,
    val justification: String?,
    val implementationStatus: IsmsImplementationStatus,
    val owner: String?,
    val evidence: String?,
    val lastReviewedOn: LocalDate?,
    val requirementIds: List<Long>,
    val riskIds: List<Long>,
    val documentIds: List<Long>,
    val updatedBy: String?,
    val updatedAt: Instant?,
    val links: IsmsControlLinks? = null
)

/** Resolved labels of the requirements, risks and documents linked to a control. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsControlLinks(
    val requirements: List<IsmsLookupItem>,
    val risks: List<IsmsLookupItem>,
    val documents: List<IsmsLookupItem>
)

// ---- Risk treatment, objectives, awareness ------------------------------------------------

@Serdeable
data class IsmsRiskTreatmentRequest(
    val riskId: Long? = null,
    val option: IsmsTreatmentOption? = null,
    val description: String? = null,
    val owner: String? = null,
    val dueDate: LocalDate? = null,
    val status: IsmsTreatmentStatus? = null,
    val residualRiskLevel: IsmsRiskLevel? = null,
    val controlIds: List<Long>? = null
)

/** Risk treatment with the resolved risk and a computed overdue flag. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsRiskTreatmentDto(
    val id: Long,
    val riskId: Long,
    val riskName: String?,
    val riskLevel: Int?,
    val option: IsmsTreatmentOption,
    val description: String?,
    val owner: String?,
    val dueDate: LocalDate?,
    val status: IsmsTreatmentStatus,
    val residualRiskLevel: IsmsRiskLevel?,
    val acceptedBy: String?,
    val acceptedAt: Instant?,
    val controlIds: List<Long>,
    val overdue: Boolean,
    val createdAt: Instant?,
    val updatedAt: Instant?
)

/** Request body for creating or updating an objective. */
@Serdeable
data class IsmsObjectiveRequest(
    val title: String? = null,
    val description: String? = null,
    val metric: String? = null,
    val targetValue: BigDecimal? = null,
    val currentValue: BigDecimal? = null,
    val unit: String? = null,
    val direction: IsmsObjectiveDirection? = null,
    val kpiSource: IsmsKpiSource? = null,
    val owner: String? = null,
    val dueDate: LocalDate? = null
)

/** Objective with its measured value and track status. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsObjectiveDto(
    val id: Long,
    val title: String,
    val description: String?,
    val metric: String?,
    val targetValue: BigDecimal?,
    val currentValue: BigDecimal?,
    val unit: String?,
    val direction: IsmsObjectiveDirection,
    val kpiSource: IsmsKpiSource,
    val owner: String?,
    val dueDate: LocalDate?,
    val measuredValue: BigDecimal?,
    val trackStatus: IsmsTrackStatus,
    val createdAt: Instant?,
    val updatedAt: Instant?
)

/** Request body for creating or updating an awareness activity. */
@Serdeable
data class IsmsAwarenessRequest(
    val title: String? = null,
    val kind: IsmsAwarenessKind? = null,
    val audience: String? = null,
    val mandatory: Boolean? = null,
    val plannedOn: LocalDate? = null,
    val completedOn: LocalDate? = null,
    val participantsTarget: Int? = null,
    val participantsCompleted: Int? = null,
    val notes: String? = null
)

// ---- Audits, reviews, corrective actions --------------------------------------------------

@Serdeable
data class IsmsAuditRequest(
    val title: String? = null,
    val scope: String? = null,
    val criteria: String? = null,
    val leadAuditor: String? = null,
    val plannedStart: LocalDate? = null,
    val plannedEnd: LocalDate? = null
)

/** Request body for an audit transition; the conclusion is required when reporting. */
@Serdeable
data class IsmsAuditTransitionRequest(val action: IsmsAuditAction? = null, val conclusion: String? = null)

/** Audit with finding counts and the number of nonconformities still without a corrective action. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsAuditDto(
    val id: Long,
    val title: String,
    val scope: String?,
    val criteria: String?,
    val leadAuditor: String?,
    val plannedStart: LocalDate?,
    val plannedEnd: LocalDate?,
    val actualEnd: LocalDate?,
    val status: IsmsAuditStatus,
    val conclusion: String?,
    val findingCount: Long,
    val openNonconformities: Long,
    val createdAt: Instant?,
    val updatedAt: Instant?
)

/** Request body for creating or updating an audit finding. */
@Serdeable
data class IsmsFindingRequest(
    val findingType: IsmsFindingType? = null,
    val clause: String? = null,
    val controlId: Long? = null,
    val description: String? = null
)

/** Audit finding with the resolved control and corrective action references. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsFindingDto(
    val id: Long,
    val auditId: Long,
    val findingType: IsmsFindingType,
    val clause: String?,
    val controlId: Long?,
    val controlRef: String?,
    val description: String,
    val correctiveActionId: Long?,
    val correctiveActionRef: String?
)

/** Request body for creating or updating a management review. */
@Serdeable
data class IsmsReviewRequest(
    val title: String? = null,
    val reviewDate: LocalDate? = null,
    val attendees: String? = null,
    val discussion: String? = null,
    val decisions: String? = null
)

/** Request body for an improvement action decided in a management review. */
@Serdeable
data class IsmsReviewActionRequest(
    val title: String? = null,
    val description: String? = null,
    val owner: String? = null,
    val dueDate: LocalDate? = null
)

/** Management review including its inputs snapshot. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsReviewDto(
    val id: Long,
    val title: String,
    val reviewDate: LocalDate,
    val attendees: String?,
    val inputsSnapshot: String?,
    val discussion: String?,
    val decisions: String?,
    val status: IsmsReviewStatus,
    val finalizedBy: String?,
    val finalizedAt: Instant?,
    val createdAt: Instant?,
    val updatedAt: Instant?
)

/** Request body for creating or updating a corrective action. */
@Serdeable
data class IsmsCorrectiveActionRequest(
    val kind: IsmsCorrectiveKind? = null,
    val source: IsmsCorrectiveSource? = null,
    val severity: IsmsSeverity? = null,
    val title: String? = null,
    val description: String? = null,
    val rootCause: String? = null,
    val correction: String? = null,
    val correctiveAction: String? = null,
    val owner: String? = null,
    val dueDate: LocalDate? = null,
    val controlId: Long? = null
)

/** Request body naming the target status and an optional note for a corrective action. */
@Serdeable
data class IsmsCorrectiveTransitionRequest(val to: IsmsCorrectiveStatus? = null, val note: String? = null)

/** Corrective action with its verification trail and a computed overdue flag. */
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsCorrectiveActionDto(
    val id: Long,
    val refCode: String,
    val kind: IsmsCorrectiveKind,
    val source: IsmsCorrectiveSource,
    val severity: IsmsSeverity?,
    val title: String,
    val description: String?,
    val rootCause: String?,
    val correction: String?,
    val correctiveAction: String?,
    val owner: String?,
    val dueDate: LocalDate?,
    val status: IsmsCorrectiveStatus,
    val overdue: Boolean,
    val implementedBy: String?,
    val verifiedBy: String?,
    val verifiedAt: Instant?,
    val effectivenessNote: String?,
    val auditFindingId: Long?,
    val managementReviewId: Long?,
    val controlId: Long?,
    val createdAt: Instant?,
    val updatedAt: Instant?
)

// ---- Dashboard ----------------------------------------------------------------------------

@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class IsmsDashboardDto(
    val scope: ScopeSummary,
    val soa: SoaSummary,
    val documents: DocumentSummary,
    val correctiveActions: CorrectiveSummary,
    val audits: AuditSummary,
    val objectives: ObjectiveSummary,
    val awareness: AwarenessSummary,
    val riskTreatments: TreatmentSummary,
    val lastManagementReview: LocalDate?,
    val overdueItems: Long
) {
    /** Scope status shown on the dashboard. */
    @Serdeable
    @JsonInclude(JsonInclude.Include.ALWAYS)
    data class ScopeSummary(val status: String, val approvedAt: Instant?)

    /** Statement of Applicability progress counts. */
    @Serdeable
    @JsonInclude(JsonInclude.Include.ALWAYS)
    data class SoaSummary(
        val total: Long, val applicable: Long, val notApplicable: Long, val implemented: Long,
        val partial: Long, val planned: Long, val notStarted: Long, val implementationPercent: Double
    )

    /** Document register counts for the dashboard. */
    @Serdeable
    @JsonInclude(JsonInclude.Include.ALWAYS)
    data class DocumentSummary(
        val total: Long, val draft: Long, val inReview: Long, val approved: Long, val retired: Long, val reviewOverdue: Long
    )

    /** Corrective action counts for the dashboard. */
    @Serdeable
    @JsonInclude(JsonInclude.Include.ALWAYS)
    data class CorrectiveSummary(val open: Long, val overdue: Long, val majorOpen: Long, val byStatus: Map<String, Long>)

    /** The earliest planned audit. */
    @Serdeable
    @JsonInclude(JsonInclude.Include.ALWAYS)
    data class NextAudit(val id: Long, val title: String, val plannedStart: LocalDate?)

    /** Audit counts for the dashboard. */
    @Serdeable
    @JsonInclude(JsonInclude.Include.ALWAYS)
    data class AuditSummary(
        val planned: Long, val inProgress: Long, val reported: Long, val closed: Long, val nextPlanned: NextAudit?
    )

    /** Objective counts by track status. */
    @Serdeable
    @JsonInclude(JsonInclude.Include.ALWAYS)
    data class ObjectiveSummary(val total: Long, val onTrack: Long, val offTrack: Long, val noData: Long)

    /** Awareness activity completion figures. */
    @Serdeable
    @JsonInclude(JsonInclude.Include.ALWAYS)
    data class AwarenessSummary(val total: Long, val completed: Long, val averageCompletionPercent: Double?)

    /** Risk treatment counts for the dashboard. */
    @Serdeable
    @JsonInclude(JsonInclude.Include.ALWAYS)
    data class TreatmentSummary(val open: Long, val overdue: Long, val pendingAcceptance: Long)
}
