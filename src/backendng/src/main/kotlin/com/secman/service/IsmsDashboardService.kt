package com.secman.service

import com.secman.domain.IsmsAuditStatus
import com.secman.domain.IsmsCorrectiveStatus
import com.secman.domain.IsmsDocumentStatus
import com.secman.domain.IsmsImplementationStatus
import com.secman.domain.IsmsReviewStatus
import com.secman.domain.IsmsSeverity
import com.secman.domain.IsmsTrackStatus
import com.secman.dto.IsmsDashboardDto
import com.secman.dto.IsmsDashboardDto.AuditSummary
import com.secman.dto.IsmsDashboardDto.AwarenessSummary
import com.secman.dto.IsmsDashboardDto.CorrectiveSummary
import com.secman.dto.IsmsDashboardDto.DocumentSummary
import com.secman.dto.IsmsDashboardDto.NextAudit
import com.secman.dto.IsmsDashboardDto.ObjectiveSummary
import com.secman.dto.IsmsDashboardDto.ScopeSummary
import com.secman.dto.IsmsDashboardDto.SoaSummary
import com.secman.dto.IsmsDashboardDto.TreatmentSummary
import com.secman.repository.IsmsAuditRepository
import com.secman.repository.IsmsAwarenessActivityRepository
import com.secman.repository.IsmsControlRepository
import com.secman.repository.IsmsCorrectiveActionRepository
import com.secman.repository.IsmsDocumentRepository
import com.secman.repository.IsmsManagementReviewRepository
import com.secman.repository.IsmsRiskTreatmentRepository
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import java.time.LocalDate

/**
 * Aggregate ISMS status. Every figure is a COUNT or AVG in the database; only objectives are
 * evaluated in code, because their track status depends on KPI cache reads.
 */
@Singleton
open class IsmsDashboardService(
    private val contextService: IsmsContextService,
    private val controlRepository: IsmsControlRepository,
    private val documentRepository: IsmsDocumentRepository,
    private val correctiveRepository: IsmsCorrectiveActionRepository,
    private val auditRepository: IsmsAuditRepository,
    private val awarenessRepository: IsmsAwarenessActivityRepository,
    private val treatmentRepository: IsmsRiskTreatmentRepository,
    private val reviewRepository: IsmsManagementReviewRepository,
    private val planningService: IsmsPlanningService
) {

    /** Aggregates counts for the ISMS dashboard from bounded count queries. */
    @Transactional
    open fun dashboard(): IsmsDashboardDto {
        val today = LocalDate.now()
        val scope = contextService.getScope()
        val documents = documentSummary(today)
        val corrective = correctiveSummary(today)
        val treatments = treatmentSummary(today)
        return IsmsDashboardDto(
            scope = ScopeSummary(scope.status.name, scope.approvedAt),
            soa = soaSummary(),
            documents = documents,
            correctiveActions = corrective,
            audits = auditSummary(),
            objectives = objectiveSummary(),
            awareness = AwarenessSummary(
                total = awarenessRepository.count(),
                completed = awarenessRepository.countByCompletedOnIsNotNull(),
                averageCompletionPercent = awarenessRepository.averageCompletionPercent()?.let(::oneDecimal)
            ),
            riskTreatments = treatments,
            lastManagementReview = reviewRepository.findFirstByStatusOrderByReviewDateDesc(IsmsReviewStatus.FINAL)
                .map { it.reviewDate }.orElse(null),
            overdueItems = documents.reviewOverdue + corrective.overdue + treatments.overdue
        )
    }

    /** Counts used by the daily overdue notifier, without the rest of the dashboard. */
    @Transactional
    open fun overdueCount(): Long {
        val today = LocalDate.now()
        return documentRepository.countReviewOverdue(today) +
            correctiveRepository.countByStatusNotAndDueDateLessThan(IsmsCorrectiveStatus.CLOSED, today) +
            treatmentRepository.countByStatusInAndDueDateLessThan(IsmsPlanningService.OPEN_TREATMENT, today)
    }

    private fun soaSummary(): SoaSummary {
        val total = controlRepository.count()
        val applicable = controlRepository.countByApplicable(true)
        fun count(status: IsmsImplementationStatus) = controlRepository.countByApplicableAndImplementationStatus(true, status)
        val implemented = count(IsmsImplementationStatus.IMPLEMENTED)
        val partial = count(IsmsImplementationStatus.PARTIAL)
        return SoaSummary(
            total = total, applicable = applicable, notApplicable = total - applicable,
            implemented = implemented, partial = partial,
            planned = count(IsmsImplementationStatus.PLANNED),
            notStarted = count(IsmsImplementationStatus.NOT_STARTED),
            implementationPercent = if (applicable == 0L) 0.0 else oneDecimal(implemented * 100.0 / applicable)
        )
    }

    private fun documentSummary(today: LocalDate) = DocumentSummary(
        total = documentRepository.count(),
        draft = documentRepository.countByStatus(IsmsDocumentStatus.DRAFT),
        inReview = documentRepository.countByStatus(IsmsDocumentStatus.IN_REVIEW),
        approved = documentRepository.countByStatus(IsmsDocumentStatus.APPROVED),
        retired = documentRepository.countByStatus(IsmsDocumentStatus.RETIRED),
        reviewOverdue = documentRepository.countReviewOverdue(today)
    )

    private fun correctiveSummary(today: LocalDate): CorrectiveSummary {
        val byStatus = IsmsCorrectiveStatus.entries.associate { it.name to correctiveRepository.countByStatus(it) }
        return CorrectiveSummary(
            open = byStatus.filterKeys { it != IsmsCorrectiveStatus.CLOSED.name }.values.sum(),
            overdue = correctiveRepository.countByStatusNotAndDueDateLessThan(IsmsCorrectiveStatus.CLOSED, today),
            majorOpen = correctiveRepository.countByStatusNotAndSeverity(IsmsCorrectiveStatus.CLOSED, IsmsSeverity.MAJOR),
            byStatus = byStatus
        )
    }

    private fun auditSummary(): AuditSummary {
        val next = auditRepository.findFirstByStatusOrderByPlannedStartAsc(IsmsAuditStatus.PLANNED)
            .map { NextAudit(it.id!!, it.title, it.plannedStart) }.orElse(null)
        return AuditSummary(
            planned = auditRepository.countByStatus(IsmsAuditStatus.PLANNED),
            inProgress = auditRepository.countByStatus(IsmsAuditStatus.IN_PROGRESS),
            reported = auditRepository.countByStatus(IsmsAuditStatus.REPORTED),
            closed = auditRepository.countByStatus(IsmsAuditStatus.CLOSED),
            nextPlanned = next
        )
    }

    private fun objectiveSummary(): ObjectiveSummary {
        val objectives = planningService.dashboardObjectives()
        val byTrack = objectives.groupingBy { it.trackStatus }.eachCount()
        return ObjectiveSummary(
            total = objectives.size.toLong(),
            onTrack = (byTrack[IsmsTrackStatus.ON_TRACK] ?: 0).toLong(),
            offTrack = (byTrack[IsmsTrackStatus.OFF_TRACK] ?: 0).toLong(),
            noData = (byTrack[IsmsTrackStatus.NO_DATA] ?: 0).toLong()
        )
    }

    private fun treatmentSummary(today: LocalDate) = TreatmentSummary(
        open = treatmentRepository.countByStatusIn(IsmsPlanningService.OPEN_TREATMENT),
        overdue = treatmentRepository.countByStatusInAndDueDateLessThan(IsmsPlanningService.OPEN_TREATMENT, today),
        pendingAcceptance = treatmentRepository.countPendingAcceptance()
    )

    private fun oneDecimal(value: Double): Double = Math.round(value * 10) / 10.0
}
