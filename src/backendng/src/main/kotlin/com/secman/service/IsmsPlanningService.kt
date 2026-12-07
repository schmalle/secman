package com.secman.service

import com.secman.domain.IsmsAwarenessActivity
import com.secman.domain.IsmsAwarenessKind
import com.secman.domain.IsmsKpiSource
import com.secman.domain.IsmsObjective
import com.secman.domain.IsmsObjectiveDirection
import com.secman.domain.IsmsRiskTreatment
import com.secman.domain.IsmsTrackStatus
import com.secman.domain.IsmsTreatmentOption
import com.secman.domain.IsmsTreatmentStatus
import com.secman.dto.IsmsAwarenessRequest
import com.secman.dto.IsmsObjectiveDto
import com.secman.dto.IsmsObjectiveRequest
import com.secman.dto.IsmsPage
import com.secman.dto.IsmsRiskTreatmentDto
import com.secman.dto.IsmsRiskTreatmentRequest
import com.secman.exception.IsmsNotFoundException
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsAwarenessActivityRepository
import com.secman.repository.IsmsControlRepository
import com.secman.repository.IsmsObjectiveRepository
import com.secman.repository.IsmsRiskLookupRepository
import com.secman.repository.IsmsRiskTreatmentRepository
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.slf4j.LoggerFactory
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate

/** ISMS planning and support: risk treatment (6.1.3), objectives (6.2), awareness (7.2, 7.3). */
@Singleton
open class IsmsPlanningService(
    private val treatmentRepository: IsmsRiskTreatmentRepository,
    private val objectiveRepository: IsmsObjectiveRepository,
    private val awarenessRepository: IsmsAwarenessActivityRepository,
    private val controlRepository: IsmsControlRepository,
    private val riskLookup: IsmsRiskLookupRepository,
    private val controlService: IsmsControlService,
    private val edrCoverageKpiService: EdrCoverageKpiService,
    private val awsCleanServerKpiService: AwsCleanServerKpiService
) {
    private val log = LoggerFactory.getLogger(IsmsPlanningService::class.java)
    private val byId = Sort.of(Sort.Order.asc("id"))

    companion object {
        const val DASHBOARD_OBJECTIVE_CAP = 1000
        val OPEN_TREATMENT = setOf(IsmsTreatmentStatus.PLANNED, IsmsTreatmentStatus.IN_PROGRESS)

        /** Compares a measured value to its target in the objective's direction; NO_DATA when nothing was measured. */
        fun trackStatus(measured: BigDecimal?, target: BigDecimal, direction: IsmsObjectiveDirection): IsmsTrackStatus {
            if (measured == null) return IsmsTrackStatus.NO_DATA
            val met = when (direction) {
                IsmsObjectiveDirection.AT_LEAST -> measured >= target
                IsmsObjectiveDirection.AT_MOST -> measured <= target
            }
            return if (met) IsmsTrackStatus.ON_TRACK else IsmsTrackStatus.OFF_TRACK
        }
    }

    // ---- Risk treatment --------------------------------------------------------------------

    @Transactional
    open fun listTreatments(status: IsmsTreatmentStatus?, page: Int?, size: Int?): IsmsPage<IsmsRiskTreatmentDto> {
        val pageable = IsmsInput.pageable(page, size, byId)
        val result = if (status == null) treatmentRepository.findAll(pageable) else treatmentRepository.findByStatus(status, pageable)
        return IsmsPage.ofMapped(result, toTreatmentDtos(result.content))
    }

    /** Creates or updates a treatment. Changing the option or risk voids a recorded acceptance, and an ACCEPT treatment cannot be COMPLETED without one. */
    @Transactional
    open fun saveTreatment(id: Long?, request: IsmsRiskTreatmentRequest, actor: String): IsmsRiskTreatmentDto {
        val treatment = if (id == null) IsmsRiskTreatment() else findTreatment(id)
        val riskId = IsmsInput.present(request.riskId, "Risk")
        if (riskLookup.countExisting(listOf(riskId)) == 0L) throw IsmsValidationException("The risk does not exist")
        val controlIds = IsmsInput.ids(request.controlIds, "control links")
        if (controlIds.isNotEmpty() && controlRepository.countByIdIn(controlIds) != controlIds.size.toLong()) {
            throw IsmsValidationException("A linked control does not exist")
        }
        val option = IsmsInput.present(request.option, "Treatment option")
        // An acceptance applies to one decision; switching the option voids it.
        if (option != treatment.option || riskId != treatment.riskId) {
            treatment.acceptedBy = null
            treatment.acceptedAt = null
        }
        val status = request.status ?: IsmsTreatmentStatus.PLANNED
        if (status == IsmsTreatmentStatus.COMPLETED && option == IsmsTreatmentOption.ACCEPT && treatment.acceptedBy == null) {
            throw IsmsValidationException("Record the risk owner's acceptance before completing an accept treatment")
        }
        treatment.riskId = riskId
        treatment.option = option
        treatment.description = IsmsInput.optional(request.description, "Description", IsmsInput.LONG_TEXT)
        treatment.owner = IsmsInput.optional(request.owner, "Owner")
        treatment.dueDate = request.dueDate
        treatment.status = status
        treatment.residualRiskLevel = request.residualRiskLevel
        treatment.controlIds.clear(); treatment.controlIds.addAll(controlIds)
        val saved = if (id == null) treatmentRepository.save(treatment) else treatmentRepository.update(treatment)
        log.info("ISMS risk treatment {} saved by {}", saved.id, IsmsInput.forLog(actor))
        return toTreatmentDtos(listOf(saved)).single()
    }

    /** Records the risk owner's acceptance; only an ACCEPT treatment that is not cancelled qualifies. */
    @Transactional
    open fun acceptTreatment(id: Long, actor: String): IsmsRiskTreatmentDto {
        val treatment = findTreatment(id)
        if (treatment.option != IsmsTreatmentOption.ACCEPT) throw IsmsValidationException("Only an accept treatment can be accepted")
        if (treatment.status == IsmsTreatmentStatus.CANCELLED) throw IsmsValidationException("A cancelled treatment cannot be accepted")
        treatment.acceptedBy = actor
        treatment.acceptedAt = Instant.now()
        treatmentRepository.update(treatment)
        log.info("ISMS risk treatment {} risk accepted by {} (outcome=success)", id, IsmsInput.forLog(actor))
        return toTreatmentDtos(listOf(treatment)).single()
    }

    /** Hard delete of the treatment; the risk itself is untouched. */
    @Transactional
    open fun deleteTreatment(id: Long, actor: String) {
        treatmentRepository.delete(findTreatment(id))
        log.info("ISMS risk treatment {} deleted by {}", id, IsmsInput.forLog(actor))
    }

    private fun toTreatmentDtos(treatments: List<IsmsRiskTreatment>): List<IsmsRiskTreatmentDto> {
        val risks = controlService.riskSummaries(treatments.map { it.riskId }.toSet())
        val today = LocalDate.now()
        return treatments.map { t ->
            val risk = risks[t.riskId]
            IsmsRiskTreatmentDto(
                id = t.id!!, riskId = t.riskId, riskName = risk?.name, riskLevel = risk?.riskLevel,
                option = t.option, description = t.description, owner = t.owner, dueDate = t.dueDate,
                status = t.status, residualRiskLevel = t.residualRiskLevel,
                acceptedBy = t.acceptedBy, acceptedAt = t.acceptedAt, controlIds = t.controlIds.sorted(),
                overdue = t.status in OPEN_TREATMENT && t.dueDate?.isBefore(today) == true,
                createdAt = t.createdAt, updatedAt = t.updatedAt
            )
        }
    }

    private fun findTreatment(id: Long) = treatmentRepository.findById(id).orElseThrow { IsmsNotFoundException("Risk treatment") }

    // ---- Objectives ------------------------------------------------------------------------

    @Transactional
    open fun listObjectives(page: Int?, size: Int?): IsmsPage<IsmsObjectiveDto> {
        val result = objectiveRepository.findAll(IsmsInput.pageable(page, size, byId))
        val kpis = KpiReadings()
        return IsmsPage.of(result) { toObjectiveDto(it, kpis) }
    }

    /** Creates or updates an objective; the current value is only stored for MANUAL objectives, others are read from a KPI cache. */
    @Transactional
    open fun saveObjective(id: Long?, request: IsmsObjectiveRequest, actor: String): IsmsObjectiveDto {
        val objective = if (id == null) IsmsObjective() else findObjective(id)
        objective.title = IsmsInput.required(request.title, "Title")
        objective.description = IsmsInput.optional(request.description, "Description", IsmsInput.LONG_TEXT)
        objective.metric = IsmsInput.optional(request.metric, "Metric")
        objective.targetValue = IsmsInput.present(request.targetValue, "Target value")
        objective.kpiSource = request.kpiSource ?: IsmsKpiSource.MANUAL
        objective.currentValue = if (objective.kpiSource == IsmsKpiSource.MANUAL) request.currentValue else null
        objective.unit = IsmsInput.optional(request.unit, "Unit", 40)
        objective.direction = request.direction ?: IsmsObjectiveDirection.AT_LEAST
        objective.owner = IsmsInput.optional(request.owner, "Owner")
        objective.dueDate = request.dueDate
        val saved = if (id == null) objectiveRepository.save(objective) else objectiveRepository.update(objective)
        log.info("ISMS objective {} saved by {}", saved.id, IsmsInput.forLog(actor))
        return toObjectiveDto(saved, KpiReadings())
    }

    /** Hard delete of the objective. */
    @Transactional
    open fun deleteObjective(id: Long, actor: String) {
        objectiveRepository.delete(findObjective(id))
        log.info("ISMS objective {} deleted by {}", id, IsmsInput.forLog(actor))
    }

    /**
     * Objectives for the dashboard in one bounded read. An ISMS carries tens of objectives, so
     * the cap is a guard against a runaway table, not a limit anyone is expected to reach.
     */
    @Transactional
    open fun dashboardObjectives(): List<IsmsObjectiveDto> {
        val result = objectiveRepository.findAll(Pageable.from(0, DASHBOARD_OBJECTIVE_CAP, byId))
        if (result.totalSize > DASHBOARD_OBJECTIVE_CAP) {
            log.warn("ISMS dashboard counts only the first {} of {} objectives", DASHBOARD_OBJECTIVE_CAP, result.totalSize)
        }
        val kpis = KpiReadings()
        return result.content.map { toObjectiveDto(it, kpis) }
    }

    private fun toObjectiveDto(o: IsmsObjective, kpis: KpiReadings): IsmsObjectiveDto {
        val measured = if (o.kpiSource == IsmsKpiSource.MANUAL) o.currentValue else kpis.value(o.kpiSource)
        return IsmsObjectiveDto(
            id = o.id!!, title = o.title, description = o.description, metric = o.metric,
            targetValue = o.targetValue, currentValue = o.currentValue, unit = o.unit,
            direction = o.direction, kpiSource = o.kpiSource, owner = o.owner, dueDate = o.dueDate,
            measuredValue = measured, trackStatus = trackStatus(measured, o.targetValue, o.direction),
            createdAt = o.createdAt, updatedAt = o.updatedAt
        )
    }

    /** Reads each KPI cache at most once per request; both services only ever read a cache row. */
    private inner class KpiReadings {
        private val cache = mutableMapOf<IsmsKpiSource, BigDecimal?>()

        /** Returns the cached KPI percentage, or null when the KPI is unavailable or cannot be read. */
        fun value(source: IsmsKpiSource): BigDecimal? = cache.getOrPut(source) {
            try {
                val percentage = when (source) {
                    IsmsKpiSource.EDR_COVERAGE -> edrCoverageKpiService.getKpi().let { if (it.available) it.percentage else null }
                    IsmsKpiSource.AWS_CLEAN_SERVER -> awsCleanServerKpiService.getKpi().let { if (it.available) it.percentage else null }
                    IsmsKpiSource.MANUAL -> null
                }
                percentage?.let { BigDecimal.valueOf(it).setScale(2, RoundingMode.HALF_UP) }
            } catch (e: Exception) {
                log.warn("ISMS objective KPI {} could not be read ({})", source, e.javaClass.simpleName)
                null
            }
        }
    }

    private fun findObjective(id: Long) = objectiveRepository.findById(id).orElseThrow { IsmsNotFoundException("Objective") }

    // ---- Awareness -------------------------------------------------------------------------

    @Transactional
    open fun listAwareness(page: Int?, size: Int?): IsmsPage<IsmsAwarenessActivity> =
        IsmsPage.of(awarenessRepository.findAll(IsmsInput.pageable(page, size, byId))) { it }

    /** Creates or updates an awareness activity; participant numbers cannot be negative and completed cannot exceed the target. */
    @Transactional
    open fun saveAwareness(id: Long?, request: IsmsAwarenessRequest, actor: String): IsmsAwarenessActivity {
        val activity = if (id == null) IsmsAwarenessActivity() else findAwareness(id)
        val target = request.participantsTarget
        val completed = request.participantsCompleted
        if ((target ?: 0) < 0 || (completed ?: 0) < 0) throw IsmsValidationException("Participant numbers cannot be negative")
        if (target != null && completed != null && completed > target) {
            throw IsmsValidationException("Completed participants cannot exceed the target")
        }
        activity.title = IsmsInput.required(request.title, "Title")
        activity.kind = request.kind ?: IsmsAwarenessKind.TRAINING
        activity.audience = IsmsInput.optional(request.audience, "Audience")
        activity.mandatory = request.mandatory ?: false
        activity.plannedOn = request.plannedOn
        activity.completedOn = request.completedOn
        activity.participantsTarget = target
        activity.participantsCompleted = completed
        activity.notes = IsmsInput.optional(request.notes, "Notes", IsmsInput.LONG_TEXT)
        val saved = if (id == null) awarenessRepository.save(activity) else awarenessRepository.update(activity)
        log.info("ISMS awareness activity {} saved by {}", saved.id, IsmsInput.forLog(actor))
        return saved
    }

    /** Hard delete of the activity. */
    @Transactional
    open fun deleteAwareness(id: Long, actor: String) {
        awarenessRepository.delete(findAwareness(id))
        log.info("ISMS awareness activity {} deleted by {}", id, IsmsInput.forLog(actor))
    }

    private fun findAwareness(id: Long) = awarenessRepository.findById(id).orElseThrow { IsmsNotFoundException("Awareness activity") }
}
