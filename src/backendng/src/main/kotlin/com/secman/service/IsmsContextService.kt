package com.secman.service

import com.secman.domain.IsmsContextIssue
import com.secman.domain.IsmsImpact
import com.secman.domain.IsmsInterestedParty
import com.secman.domain.IsmsIssueKind
import com.secman.domain.IsmsResponsibility
import com.secman.domain.IsmsScope
import com.secman.domain.IsmsScopeStatus
import com.secman.dto.IsmsContextIssueRequest
import com.secman.dto.IsmsInterestedPartyRequest
import com.secman.dto.IsmsPage
import com.secman.dto.IsmsResponsibilityRequest
import com.secman.dto.IsmsScopeRequest
import com.secman.exception.IsmsNotFoundException
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsContextIssueRepository
import com.secman.repository.IsmsInterestedPartyRepository
import com.secman.repository.IsmsResponsibilityRepository
import com.secman.repository.IsmsScopeRepository
import com.secman.service.IsmsInput.LONG_TEXT
import io.micronaut.data.model.Sort
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.slf4j.LoggerFactory
import java.time.Instant

/** ISMS clause 4 (scope, issues, interested parties) and 5.3 (roles and responsibilities). */
@Singleton
open class IsmsContextService(
    private val scopeRepository: IsmsScopeRepository,
    private val issueRepository: IsmsContextIssueRepository,
    private val partyRepository: IsmsInterestedPartyRepository,
    private val responsibilityRepository: IsmsResponsibilityRepository,
    private val scopeDocumentService: IsmsScopeDocumentService,
    private val draftMarker: IsmsScopeDraftMarker
) {
    private val log = LoggerFactory.getLogger(IsmsContextService::class.java)
    /** The user's order first; ties (and rows never reordered) fall back to creation order. */
    private val byOrder = Sort.of(Sort.Order.asc("sortOrder"), Sort.Order.asc("id"))

    // ---- Scope -------------------------------------------------------------------------

    /** The scope, or an unsaved placeholder with status MISSING. */
    @Transactional
    open fun getScope(): IsmsScope =
        scopeRepository.findAllOrdered().firstOrNull() ?: IsmsScope(status = IsmsScopeStatus.MISSING)

    /** Creates or updates the single scope record; every edit drops the earlier approval. */
    @Transactional
    open fun saveScope(request: IsmsScopeRequest, actor: String): IsmsScope {
        val statement = IsmsInput.optional(request.scopeStatement, "Scope statement", LONG_TEXT)
        val boundaries = IsmsInput.optional(request.boundaries, "Boundaries", LONG_TEXT)
        val exclusions = IsmsInput.optional(request.exclusions, "Exclusions", LONG_TEXT)
        val version = IsmsInput.optional(request.version, "Version", 50)
        // Any edit invalidates the earlier approval: the marker resets the status and names the editor.
        val saved = draftMarker.edit(actor) {
            it.scopeStatement = statement
            it.boundaries = boundaries
            it.exclusions = exclusions
            it.version = version
        }
        log.info("ISMS scope saved by {} (outcome=success)", IsmsInput.forLog(actor))
        return saved
    }

    /** Approval needs a scope statement, records who approved and when, and files the scope document. */
    @Transactional
    open fun approveScope(actor: String): IsmsScope {
        val scope = scopeRepository.findAllOrdered().firstOrNull() ?: throw IsmsNotFoundException("Scope")
        if (scope.scopeStatement.isNullOrBlank()) throw IsmsValidationException("A scope statement is required before approval")
        scope.status = IsmsScopeStatus.APPROVED
        scope.approvedBy = actor
        scope.approvedAt = Instant.now()
        scopeDocumentService.publish(scope, actor)
        log.info("ISMS scope approved by {} (outcome=success)", IsmsInput.forLog(actor))
        return scopeRepository.update(scope)
    }

    // ---- Context issues ------------------------------------------------------------------

    @Transactional
    open fun listIssues(kind: IsmsIssueKind?, page: Int?, size: Int?): IsmsPage<IsmsContextIssue> {
        val pageable = IsmsInput.pageable(page, size, byOrder)
        val result = if (kind == null) issueRepository.findAll(pageable) else issueRepository.findByKind(kind, pageable)
        return IsmsPage.of(result) { it }
    }

    /** Creates or updates a context issue; kind is required, impact defaults to MEDIUM. */
    @Transactional
    open fun saveIssue(id: Long?, request: IsmsContextIssueRequest, actor: String): IsmsContextIssue {
        val issue = if (id == null) IsmsContextIssue(sortOrder = IsmsInput.nextOrder(issueRepository)) else findIssue(id)
        issue.kind = IsmsInput.present(request.kind, "Kind")
        issue.title = IsmsInput.required(request.title, "Title")
        issue.description = IsmsInput.optional(request.description, "Description", LONG_TEXT)
        issue.impact = request.impact ?: IsmsImpact.MEDIUM
        issue.treatment = IsmsInput.optional(request.treatment, "Treatment", LONG_TEXT)
        val saved = if (id == null) issueRepository.save(issue) else issueRepository.update(issue)
        log.info("ISMS context issue {} saved by {}", saved.id, IsmsInput.forLog(actor))
        return saved
    }

    /** Hard delete; context issues are not referenced elsewhere. */
    @Transactional
    open fun deleteIssue(id: Long, actor: String) {
        issueRepository.delete(findIssue(id))
        log.info("ISMS context issue {} deleted by {}", id, IsmsInput.forLog(actor))
    }

    private fun findIssue(id: Long) = issueRepository.findById(id).orElseThrow { IsmsNotFoundException("Context issue") }

    // ---- Interested parties ----------------------------------------------------------------

    @Transactional
    open fun listParties(page: Int?, size: Int?): IsmsPage<IsmsInterestedParty> =
        IsmsPage.of(partyRepository.findAll(IsmsInput.pageable(page, size, byOrder))) { it }

    /** Creates or updates an interested party; it defaults to in scope. */
    @Transactional
    open fun saveParty(id: Long?, request: IsmsInterestedPartyRequest, actor: String): IsmsInterestedParty {
        val party = if (id == null) IsmsInterestedParty(sortOrder = IsmsInput.nextOrder(partyRepository)) else findParty(id)
        party.name = IsmsInput.required(request.name, "Name")
        party.category = IsmsInput.present(request.category, "Category")
        party.requirements = IsmsInput.optional(request.requirements, "Requirements", LONG_TEXT)
        party.addressedBy = IsmsInput.optional(request.addressedBy, "Addressed by", LONG_TEXT)
        party.inScope = request.inScope ?: true
        val saved = if (id == null) partyRepository.save(party) else partyRepository.update(party)
        log.info("ISMS interested party {} saved by {}", saved.id, IsmsInput.forLog(actor))
        return saved
    }

    /** Hard delete; interested parties are not referenced elsewhere. */
    @Transactional
    open fun deleteParty(id: Long, actor: String) {
        partyRepository.delete(findParty(id))
        log.info("ISMS interested party {} deleted by {}", id, IsmsInput.forLog(actor))
    }

    private fun findParty(id: Long) = partyRepository.findById(id).orElseThrow { IsmsNotFoundException("Interested party") }

    // ---- Roles and responsibilities -------------------------------------------------------

    @Transactional
    open fun listResponsibilities(page: Int?, size: Int?): IsmsPage<IsmsResponsibility> =
        IsmsPage.of(responsibilityRepository.findAll(IsmsInput.pageable(page, size, byOrder))) { it }

    /** Creates or updates a role responsibility entry. */
    @Transactional
    open fun saveResponsibility(id: Long?, request: IsmsResponsibilityRequest, actor: String): IsmsResponsibility {
        val entry = if (id == null) IsmsResponsibility(sortOrder = IsmsInput.nextOrder(responsibilityRepository)) else findResponsibility(id)
        entry.roleName = IsmsInput.required(request.roleName, "Role name")
        entry.responsibilities = IsmsInput.optional(request.responsibilities, "Responsibilities", LONG_TEXT)
        entry.assignee = IsmsInput.optional(request.assignee, "Assignee")
        entry.deputy = IsmsInput.optional(request.deputy, "Deputy")
        val saved = if (id == null) responsibilityRepository.save(entry) else responsibilityRepository.update(entry)
        log.info("ISMS responsibility {} saved by {}", saved.id, IsmsInput.forLog(actor))
        return saved
    }

    /** Hard delete; responsibilities are not referenced elsewhere. */
    @Transactional
    open fun deleteResponsibility(id: Long, actor: String) {
        responsibilityRepository.delete(findResponsibility(id))
        log.info("ISMS responsibility {} deleted by {}", id, IsmsInput.forLog(actor))
    }

    private fun findResponsibility(id: Long) =
        responsibilityRepository.findById(id).orElseThrow { IsmsNotFoundException("Responsibility") }
}
