package com.secman.service

import com.secman.domain.IsmsCorrectiveAction
import com.secman.domain.IsmsCorrectiveKind
import com.secman.domain.IsmsCorrectiveSource
import com.secman.domain.IsmsCorrectiveStatus
import com.secman.domain.IsmsCorrectiveStatus.ANALYSIS
import com.secman.domain.IsmsCorrectiveStatus.CLOSED
import com.secman.domain.IsmsCorrectiveStatus.IMPLEMENTATION
import com.secman.domain.IsmsCorrectiveStatus.OPEN
import com.secman.domain.IsmsCorrectiveStatus.VERIFICATION
import com.secman.dto.IsmsCorrectiveActionDto
import com.secman.dto.IsmsCorrectiveActionRequest
import com.secman.dto.IsmsPage
import com.secman.exception.IsmsNotFoundException
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsAuditFindingRepository
import com.secman.repository.IsmsControlRepository
import com.secman.repository.IsmsCorrectiveActionRepository
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.LocalDate

/**
 * Nonconformities, corrective actions and improvements (clauses 10.1, 10.2).
 *
 * Lifecycle OPEN -> ANALYSIS -> IMPLEMENTATION -> VERIFICATION -> CLOSED, with
 * VERIFICATION -> IMPLEMENTATION when the action proved ineffective. Effectiveness is verified
 * by someone other than the user who submitted the action for verification.
 */
@Singleton
open class IsmsCorrectiveActionService(
    private val repository: IsmsCorrectiveActionRepository,
    private val findingRepository: IsmsAuditFindingRepository,
    private val controlRepository: IsmsControlRepository
) {
    private val log = LoggerFactory.getLogger(IsmsCorrectiveActionService::class.java)

    companion object {
        /** Allowed transitions, target -> permitted current states. Mirrors docs/ISMS.md. */
        val TRANSITIONS: Map<IsmsCorrectiveStatus, Set<IsmsCorrectiveStatus>> = mapOf(
            ANALYSIS to setOf(OPEN),
            IMPLEMENTATION to setOf(ANALYSIS, VERIFICATION),
            VERIFICATION to setOf(IMPLEMENTATION),
            CLOSED to setOf(VERIFICATION)
        )
    }

    /** Pages corrective actions with optional status, kind and text filters. */
    @Transactional
    open fun list(
        status: IsmsCorrectiveStatus?,
        kind: IsmsCorrectiveKind?,
        search: String?,
        page: Int?,
        size: Int?
    ): IsmsPage<IsmsCorrectiveActionDto> {
        val result = repository.search(status, kind, IsmsInput.likePattern(search), IsmsInput.pageable(page, size))
        return IsmsPage.ofMapped(result, toDtos(result.content))
    }

    @Transactional
    open fun get(id: Long): IsmsCorrectiveActionDto = toDtos(listOf(find(id))).single()

    /** Creates an action in status OPEN; origin defaults to OTHER. */
    @Transactional
    open fun create(request: IsmsCorrectiveActionRequest, actor: String): IsmsCorrectiveActionDto {
        val action = IsmsCorrectiveAction()
        apply(action, request)
        val saved = repository.save(action)
        log.info("ISMS corrective action {} created by {}", saved.id, IsmsInput.forLog(actor))
        return get(saved.id!!)
    }

    /** Used by audits and management reviews, which supply the origin themselves. */
    @Transactional
    open fun createFrom(action: IsmsCorrectiveAction, actor: String): IsmsCorrectiveAction {
        val saved = repository.save(action)
        log.info("ISMS corrective action {} raised from {} by {}", saved.id, saved.source, IsmsInput.forLog(actor))
        return saved
    }

    /** A CLOSED action cannot be changed. */
    @Transactional
    open fun update(id: Long, request: IsmsCorrectiveActionRequest, actor: String): IsmsCorrectiveActionDto {
        val action = find(id)
        if (action.status == CLOSED) throw IsmsValidationException("A closed corrective action cannot be changed")
        apply(action, request)
        repository.update(action)
        log.info("ISMS corrective action {} updated by {}", id, IsmsInput.forLog(actor))
        return get(id)
    }

    /** Only OPEN actions can be deleted, and never one raised from an audit finding, which would orphan the audit's trail. */
    @Transactional
    open fun delete(id: Long, actor: String) {
        val action = find(id)
        if (action.status != OPEN) throw IsmsValidationException("Only open corrective actions can be deleted")
        if (findingRepository.existsByCorrectiveActionId(id)) {
            throw IsmsValidationException("A corrective action raised from an audit finding cannot be deleted")
        }
        repository.delete(action)
        log.info("ISMS corrective action {} deleted by {}", id, IsmsInput.forLog(actor))
    }

    /** Applies TRANSITIONS. Verification needs a described corrective action; closing needs an effectiveness note and a verifier other than the implementer (segregation of duties). */
    @Transactional
    open fun transition(id: Long, target: IsmsCorrectiveStatus?, note: String?, actor: String): IsmsCorrectiveActionDto {
        val action = find(id)
        val to = IsmsInput.present(target, "Target status")
        val from = action.status
        if (from !in TRANSITIONS[to].orEmpty()) {
            throw IsmsValidationException("A corrective action cannot move from $from to $to")
        }
        val cleanNote = IsmsInput.optional(note, "Note", IsmsInput.LONG_TEXT)
        when (to) {
            IMPLEMENTATION -> enterImplementation(action, from, cleanNote)
            VERIFICATION -> {
                if (action.correctiveAction.isNullOrBlank()) throw IsmsValidationException("Describe the corrective action before verification")
                action.implementedBy = actor
            }
            CLOSED -> close(action, cleanNote, actor)
            else -> Unit
        }
        action.status = to
        repository.update(action)
        log.info("ISMS corrective action {} moved {} -> {} by {} (outcome=success)", id, from, to, IsmsInput.forLog(actor))
        return get(id)
    }

    private fun enterImplementation(action: IsmsCorrectiveAction, from: IsmsCorrectiveStatus, note: String?) {
        if (from == VERIFICATION) {
            // Not effective: the action goes back for rework and needs a fresh verification later.
            action.implementedBy = null
            action.effectivenessNote = note
            return
        }
        if (action.kind == IsmsCorrectiveKind.NONCONFORMITY && action.rootCause.isNullOrBlank()) {
            throw IsmsValidationException("Record the root cause of the nonconformity before implementation")
        }
    }

    private fun close(action: IsmsCorrectiveAction, note: String?, actor: String) {
        if (note == null) throw IsmsValidationException("Describe how the effectiveness was verified")
        if (action.implementedBy.equals(actor, ignoreCase = true)) {
            throw IsmsValidationException("Effectiveness must be verified by someone other than the implementer")
        }
        action.verifiedBy = actor
        action.verifiedAt = Instant.now()
        action.effectivenessNote = note
    }

    /** Maps a page with one batched finding lookup and computes the overdue flag. */
    fun toDtos(actions: List<IsmsCorrectiveAction>): List<IsmsCorrectiveActionDto> {
        val ids = actions.mapNotNull { it.id }
        val findingByAction = if (ids.isEmpty()) emptyMap() else findingRepository.findByCorrectiveActionIdIn(ids)
            .associate { it.correctiveActionId!! to it.id!! }
        val today = LocalDate.now()
        return actions.map { a ->
            IsmsCorrectiveActionDto(
                id = a.id!!, refCode = a.refCode, kind = a.kind, source = a.source, severity = a.severity,
                title = a.title, description = a.description, rootCause = a.rootCause, correction = a.correction,
                correctiveAction = a.correctiveAction, owner = a.owner, dueDate = a.dueDate, status = a.status,
                overdue = a.status != CLOSED && a.dueDate?.isBefore(today) == true,
                implementedBy = a.implementedBy, verifiedBy = a.verifiedBy, verifiedAt = a.verifiedAt,
                effectivenessNote = a.effectivenessNote, auditFindingId = findingByAction[a.id],
                managementReviewId = a.managementReviewId, controlId = a.controlId,
                createdAt = a.createdAt, updatedAt = a.updatedAt
            )
        }
    }

    private fun apply(action: IsmsCorrectiveAction, request: IsmsCorrectiveActionRequest) {
        val controlId = request.controlId
        if (controlId != null && !controlRepository.existsById(controlId)) throw IsmsValidationException("The control does not exist")
        action.kind = IsmsInput.present(request.kind, "Kind")
        action.source = request.source ?: IsmsCorrectiveSource.OTHER
        // Severity grades nonconformities; an improvement has none.
        action.severity = if (action.kind == IsmsCorrectiveKind.NONCONFORMITY) request.severity else null
        action.title = IsmsInput.required(request.title, "Title")
        action.description = IsmsInput.optional(request.description, "Description", IsmsInput.LONG_TEXT)
        action.rootCause = IsmsInput.optional(request.rootCause, "Root cause", IsmsInput.LONG_TEXT)
        action.correction = IsmsInput.optional(request.correction, "Correction", IsmsInput.LONG_TEXT)
        action.correctiveAction = IsmsInput.optional(request.correctiveAction, "Corrective action", IsmsInput.LONG_TEXT)
        action.owner = IsmsInput.optional(request.owner, "Owner")
        action.dueDate = request.dueDate
        action.controlId = controlId
    }

    private fun find(id: Long): IsmsCorrectiveAction = repository.findById(id).orElseThrow { IsmsNotFoundException("Corrective action") }
}
