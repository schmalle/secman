package com.secman.domain

import io.micronaut.serde.annotation.Serdeable

/*
 * Closed value sets of the ISMS workspace (docs/ISMS.md). Stored as VARCHAR names, so adding
 * a constant needs no migration; removing or renaming one does.
 */

@Serdeable
enum class IsmsScopeStatus { MISSING, DRAFT, APPROVED }

/** Whether a context issue originates inside or outside the organisation. */
@Serdeable
enum class IsmsIssueKind { INTERNAL, EXTERNAL }

/** Expected impact of a context issue on the ISMS. */
@Serdeable
enum class IsmsImpact { LOW, MEDIUM, HIGH }

/** Grouping of interested parties. */
@Serdeable
enum class IsmsPartyCategory { CUSTOMER, REGULATOR, EMPLOYEE, SUPPLIER, SHAREHOLDER, PARTNER, OTHER }

/** Kind of controlled document in the register. */
@Serdeable
enum class IsmsDocumentType { POLICY, PROCEDURE, STANDARD, GUIDELINE, RECORD, OTHER }

/** Confidentiality label of a controlled document. */
@Serdeable
enum class IsmsClassification { PUBLIC, INTERNAL, CONFIDENTIAL, RESTRICTED }

/** Document lifecycle: DRAFT, IN_REVIEW, APPROVED, RETIRED. */
@Serdeable
enum class IsmsDocumentStatus { DRAFT, IN_REVIEW, APPROVED, RETIRED }

/** Lifecycle step a user requests on a document; the service decides whether it is allowed from the current status. */
@Serdeable
enum class IsmsDocumentAction { SUBMIT, APPROVE, REJECT, REVISE, RETIRE }

/** The four ISO 27001:2022 Annex A themes. */
@Serdeable
enum class IsmsControlTheme { ORGANIZATIONAL, PEOPLE, PHYSICAL, TECHNOLOGICAL }

/** How far a control is implemented. */
@Serdeable
enum class IsmsImplementationStatus { NOT_STARTED, PLANNED, PARTIAL, IMPLEMENTED }

/** Risk treatment options; ACCEPT needs a recorded acceptance before COMPLETED. */
@Serdeable
enum class IsmsTreatmentOption { MITIGATE, ACCEPT, TRANSFER, AVOID }

/** Progress of a risk treatment. */
@Serdeable
enum class IsmsTreatmentStatus { PLANNED, IN_PROGRESS, COMPLETED, CANCELLED }

/** Residual risk level after a treatment. */
@Serdeable
enum class IsmsRiskLevel { LOW, MEDIUM, HIGH, CRITICAL }

/** Whether a measured value meets its target by being at least or at most the target. */
@Serdeable
enum class IsmsObjectiveDirection { AT_LEAST, AT_MOST }

/** Where an objective's measured value comes from: typed in by hand or read from a cached security KPI. */
@Serdeable
enum class IsmsKpiSource { MANUAL, EDR_COVERAGE, AWS_CLEAN_SERVER }

/** Result of comparing a measured value with its target; NO_DATA when nothing was measured. */
@Serdeable
enum class IsmsTrackStatus { ON_TRACK, OFF_TRACK, NO_DATA }

/** Kind of awareness activity. */
@Serdeable
enum class IsmsAwarenessKind { TRAINING, CAMPAIGN, PHISHING_SIMULATION, BRIEFING }

/** Audit lifecycle: PLANNED, IN_PROGRESS, REPORTED, CLOSED. */
@Serdeable
enum class IsmsAuditStatus { PLANNED, IN_PROGRESS, REPORTED, CLOSED }

/** Audit step a user requests: START, REPORT or CLOSE. */
@Serdeable
enum class IsmsAuditAction { START, REPORT, CLOSE }

/** Audit finding classification; only the two nonconformity types need a corrective action. */
@Serdeable
enum class IsmsFindingType {
    MAJOR_NC, MINOR_NC, OBSERVATION, OPPORTUNITY;

    val isNonconformity: Boolean get() = this == MAJOR_NC || this == MINOR_NC
}

/** A management review is editable while DRAFT and immutable once FINAL. */
@Serdeable
enum class IsmsReviewStatus { DRAFT, FINAL }

/** A nonconformity needs a root cause; an improvement does not. */
@Serdeable
enum class IsmsCorrectiveKind { NONCONFORMITY, IMPROVEMENT }

/** Where a corrective action originated. */
@Serdeable
enum class IsmsCorrectiveSource { AUDIT, MANAGEMENT_REVIEW, INCIDENT, MONITORING, COMPLAINT, OTHER }

/** Severity of a nonconformity; improvements carry none. */
@Serdeable
enum class IsmsSeverity { MAJOR, MINOR }

/** Corrective action workflow: OPEN, ANALYSIS, IMPLEMENTATION, VERIFICATION, CLOSED. */
@Serdeable
enum class IsmsCorrectiveStatus { OPEN, ANALYSIS, IMPLEMENTATION, VERIFICATION, CLOSED }
