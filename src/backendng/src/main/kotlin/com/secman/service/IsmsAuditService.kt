package com.secman.service

import com.secman.domain.IsmsAudit
import com.secman.domain.IsmsAuditAction
import com.secman.domain.IsmsAuditFinding
import com.secman.domain.IsmsAuditStatus
import com.secman.domain.IsmsCorrectiveAction
import com.secman.domain.IsmsCorrectiveKind
import com.secman.domain.IsmsCorrectiveSource
import com.secman.domain.IsmsFindingType
import com.secman.domain.IsmsSeverity
import com.secman.dto.IsmsAuditDto
import com.secman.dto.IsmsAuditRequest
import com.secman.dto.IsmsCorrectiveActionDto
import com.secman.dto.IsmsFindingDto
import com.secman.dto.IsmsFindingRequest
import com.secman.dto.IsmsPage
import com.secman.exception.IsmsNotFoundException
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsAuditFindingRepository
import com.secman.repository.IsmsAuditRepository
import com.secman.repository.IsmsControlRepository
import com.secman.repository.IsmsCorrectiveActionRepository
import io.micronaut.data.model.Sort
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.slf4j.LoggerFactory
import java.time.LocalDate

/**
 * Internal audit programme (clause 9.2): audits PLANNED -> IN_PROGRESS -> REPORTED -> CLOSED,
 * their findings, and corrective actions raised from findings.
 */
@Singleton
open class IsmsAuditService(
    private val auditRepository: IsmsAuditRepository,
    private val findingRepository: IsmsAuditFindingRepository,
    private val controlRepository: IsmsControlRepository,
    private val correctiveRepository: IsmsCorrectiveActionRepository,
    private val correctiveService: IsmsCorrectiveActionService
) {
    private val log = LoggerFactory.getLogger(IsmsAuditService::class.java)
    private val newestFirst = Sort.of(Sort.Order.desc("id"))

    /** Pages audits, optionally filtered by status. */
    @Transactional
    open fun list(status: IsmsAuditStatus?, page: Int?, size: Int?): IsmsPage<IsmsAuditDto> {
        val pageable = IsmsInput.pageable(page, size, newestFirst)
        val result = if (status == null) auditRepository.findAll(pageable) else auditRepository.findByStatus(status, pageable)
        return IsmsPage.ofMapped(result, toDtos(result.content))
    }

    @Transactional
    open fun get(id: Long): IsmsAuditDto = toDtos(listOf(find(id))).single()

    /** Creates or updates an audit; a CLOSED audit is immutable and the planned end cannot precede the start. */
    @Transactional
    open fun save(id: Long?, request: IsmsAuditRequest, actor: String): IsmsAuditDto {
        val audit = if (id == null) IsmsAudit() else find(id)
        if (audit.status == IsmsAuditStatus.CLOSED) throw IsmsValidationException("A closed audit cannot be changed")
        val start = request.plannedStart
        val end = request.plannedEnd
        if (start != null && end != null && end.isBefore(start)) throw IsmsValidationException("The planned end is before the planned start")
        audit.title = IsmsInput.required(request.title, "Title")
        audit.scope = IsmsInput.optional(request.scope, "Scope", IsmsInput.LONG_TEXT)
        audit.criteria = IsmsInput.optional(request.criteria, "Criteria", IsmsInput.LONG_TEXT)
        audit.leadAuditor = IsmsInput.optional(request.leadAuditor, "Lead auditor")
        audit.plannedStart = start
        audit.plannedEnd = end
        val saved = if (id == null) auditRepository.save(audit) else auditRepository.update(audit)
        log.info("ISMS audit {} saved by {}", saved.id, IsmsInput.forLog(actor))
        return get(saved.id!!)
    }

    /** Only a PLANNED audit may be deleted; later states are part of the audit record. */
    @Transactional
    open fun delete(id: Long, actor: String) {
        val audit = find(id)
        if (audit.status != IsmsAuditStatus.PLANNED) throw IsmsValidationException("Only planned audits can be deleted")
        auditRepository.delete(audit)
        log.info("ISMS audit {} deleted by {}", id, IsmsInput.forLog(actor))
    }

    /** Moves an audit one step along its lifecycle. REPORT needs a conclusion; CLOSE is refused while any nonconformity has no corrective action. */
    @Transactional
    open fun transition(id: Long, action: IsmsAuditAction?, conclusion: String?, actor: String): IsmsAuditDto {
        val audit = find(id)
        val requested = IsmsInput.present(action, "Action")
        when (requested) {
            IsmsAuditAction.START -> {
                expect(audit, IsmsAuditStatus.PLANNED)
                audit.status = IsmsAuditStatus.IN_PROGRESS
            }
            IsmsAuditAction.REPORT -> {
                expect(audit, IsmsAuditStatus.IN_PROGRESS)
                audit.conclusion = IsmsInput.required(conclusion ?: audit.conclusion, "Conclusion", IsmsInput.LONG_TEXT)
                audit.actualEnd = LocalDate.now()
                audit.status = IsmsAuditStatus.REPORTED
            }
            IsmsAuditAction.CLOSE -> {
                expect(audit, IsmsAuditStatus.REPORTED)
                if (findingRepository.countNonconformitiesWithoutAction(id) > 0) {
                    throw IsmsValidationException("Raise a corrective action for every nonconformity before closing the audit")
                }
                audit.status = IsmsAuditStatus.CLOSED
            }
        }
        auditRepository.update(audit)
        log.info("ISMS audit {} {} by {} (outcome=success)", id, requested, IsmsInput.forLog(actor))
        return get(id)
    }

    // ---- Findings --------------------------------------------------------------------------

    @Transactional
    open fun listFindings(auditId: Long): List<IsmsFindingDto> {
        find(auditId)
        return toFindingDtos(findingRepository.findByAuditIdOrderByIdAsc(auditId))
    }

    /** Findings can only be changed while the audit is IN_PROGRESS. */
    @Transactional
    open fun saveFinding(auditId: Long, findingId: Long?, request: IsmsFindingRequest, actor: String): IsmsFindingDto {
        expect(find(auditId), IsmsAuditStatus.IN_PROGRESS)
        val finding = if (findingId == null) IsmsAuditFinding(auditId = auditId) else findFinding(auditId, findingId)
        val controlId = request.controlId
        if (controlId != null && !controlRepository.existsById(controlId)) throw IsmsValidationException("The control does not exist")
        finding.findingType = IsmsInput.present(request.findingType, "Finding type")
        finding.clause = IsmsInput.optional(request.clause, "Clause", 20)
        finding.controlId = controlId
        finding.description = IsmsInput.required(request.description, "Description", IsmsInput.LONG_TEXT)
        val saved = if (findingId == null) findingRepository.save(finding) else findingRepository.update(finding)
        log.info("ISMS audit {} finding {} saved by {}", auditId, saved.id, IsmsInput.forLog(actor))
        return toFindingDtos(listOf(saved)).single()
    }

    /** Refused once a corrective action was raised from the finding, so the action keeps its origin. */
    @Transactional
    open fun deleteFinding(auditId: Long, findingId: Long, actor: String) {
        expect(find(auditId), IsmsAuditStatus.IN_PROGRESS)
        val finding = findFinding(auditId, findingId)
        if (finding.correctiveActionId != null) throw IsmsValidationException("A finding with a corrective action cannot be deleted")
        findingRepository.delete(finding)
        log.info("ISMS audit {} finding {} deleted by {}", auditId, findingId, IsmsInput.forLog(actor))
    }

    /** Creates the corrective action for a finding exactly once and links it back; nonconformities map to NONCONFORMITY with matching severity. */
    @Transactional
    open fun raiseAction(auditId: Long, findingId: Long, actor: String): IsmsCorrectiveActionDto {
        val audit = find(auditId)
        expect(audit, IsmsAuditStatus.IN_PROGRESS, IsmsAuditStatus.REPORTED)
        val finding = findFinding(auditId, findingId)
        if (finding.correctiveActionId != null) throw IsmsValidationException("This finding already has a corrective action")
        val type = finding.findingType
        val action = correctiveService.createFrom(
            IsmsCorrectiveAction(
                kind = if (type.isNonconformity) IsmsCorrectiveKind.NONCONFORMITY else IsmsCorrectiveKind.IMPROVEMENT,
                source = IsmsCorrectiveSource.AUDIT,
                severity = when (type) {
                    IsmsFindingType.MAJOR_NC -> IsmsSeverity.MAJOR
                    IsmsFindingType.MINOR_NC -> IsmsSeverity.MINOR
                    else -> null
                },
                title = "${audit.title}: ${type.name.replace('_', ' ').lowercase()}".take(IsmsInput.SHORT_TEXT),
                description = finding.description,
                controlId = finding.controlId
            ),
            actor
        )
        finding.correctiveActionId = action.id
        findingRepository.update(finding)
        return correctiveService.get(action.id!!)
    }

    // ---- Mapping ---------------------------------------------------------------------------

    private fun toDtos(audits: List<IsmsAudit>): List<IsmsAuditDto> {
        val ids = audits.mapNotNull { it.id }
        val counts = groupCounts(ids) { findingRepository.countByAuditIds(it) }
        val open = groupCounts(ids) { findingRepository.countOpenNonconformitiesByAuditIds(it) }
        return audits.map { a ->
            IsmsAuditDto(
                id = a.id!!, title = a.title, scope = a.scope, criteria = a.criteria, leadAuditor = a.leadAuditor,
                plannedStart = a.plannedStart, plannedEnd = a.plannedEnd, actualEnd = a.actualEnd,
                status = a.status, conclusion = a.conclusion,
                findingCount = counts[a.id] ?: 0, openNonconformities = open[a.id] ?: 0,
                createdAt = a.createdAt, updatedAt = a.updatedAt
            )
        }
    }

    /** Resolves control and action references with batched lookups instead of one query per finding. */
    fun toFindingDtos(findings: List<IsmsAuditFinding>): List<IsmsFindingDto> {
        val controls = findings.mapNotNull { it.controlId }.toSet()
            .let { if (it.isEmpty()) emptyMap() else controlRepository.findByIdIn(it).associate { c -> c.id!! to c.controlRef } }
        val actionIds = findings.mapNotNull { it.correctiveActionId }.toSet()
        val actions = if (actionIds.isEmpty()) emptyMap() else correctiveRepository.findByIdIn(actionIds)
            .associate { it.id!! to it.refCode }
        return findings.map { f ->
            IsmsFindingDto(
                id = f.id!!, auditId = f.auditId, findingType = f.findingType, clause = f.clause,
                controlId = f.controlId, controlRef = f.controlId?.let { controls[it] },
                description = f.description, correctiveActionId = f.correctiveActionId,
                correctiveActionRef = f.correctiveActionId?.let { actions[it] }
            )
        }
    }

    private fun groupCounts(ids: List<Long>, query: (List<Long>) -> List<Array<Any>>): Map<Long, Long> =
        if (ids.isEmpty()) emptyMap() else query(ids).associate { (it[0] as Number).toLong() to (it[1] as Number).toLong() }

    private fun expect(audit: IsmsAudit, vararg allowed: IsmsAuditStatus) {
        if (audit.status !in allowed) throw IsmsValidationException("This action is not allowed while the audit is ${audit.status}")
    }

    private fun find(id: Long): IsmsAudit = auditRepository.findById(id).orElseThrow { IsmsNotFoundException("Audit") }

    private fun findFinding(auditId: Long, findingId: Long): IsmsAuditFinding =
        findingRepository.findByIdAndAuditId(findingId, auditId).orElseThrow { IsmsNotFoundException("Finding") }
}
