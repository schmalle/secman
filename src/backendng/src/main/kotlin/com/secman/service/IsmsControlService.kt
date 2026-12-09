package com.secman.service

import com.secman.domain.IsmsControl
import com.secman.domain.IsmsControlTheme
import com.secman.domain.IsmsImplementationStatus
import com.secman.dto.IsmsControlDto
import com.secman.dto.IsmsControlLinks
import com.secman.dto.IsmsControlRequest
import com.secman.dto.IsmsLookupItem
import com.secman.dto.IsmsPage
import com.secman.dto.IsmsRiskSummary
import com.secman.exception.IsmsNotFoundException
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsControlRepository
import com.secman.repository.IsmsDocumentRepository
import com.secman.repository.IsmsRequirementLookupRepository
import com.secman.repository.IsmsRiskLookupRepository
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.slf4j.LoggerFactory
import java.time.Instant

/**
 * Statement of Applicability (clause 6.1.3): the Annex A controls with applicability,
 * implementation status and links to requirements, risks and ISMS documents.
 */
@Singleton
open class IsmsControlService(
    private val controlRepository: IsmsControlRepository,
    private val documentRepository: IsmsDocumentRepository,
    private val requirementLookup: IsmsRequirementLookupRepository,
    private val riskLookup: IsmsRiskLookupRepository
) {
    private val log = LoggerFactory.getLogger(IsmsControlService::class.java)

    /** Bounded by the seeded catalogue (93 rows), so the SoA is returned whole. */
    @Transactional
    open fun list(
        theme: IsmsControlTheme?,
        status: IsmsImplementationStatus?,
        applicable: Boolean?,
        search: String?
    ): List<IsmsControlDto> =
        controlRepository.search(theme, status, applicable, IsmsInput.likePattern(search)).map { toDto(it) }

    /** Returns one control with its linked requirements, risks and documents resolved. */
    @Transactional
    open fun get(id: Long): IsmsControlDto {
        val control = find(id)
        return toDto(control, links(control))
    }

    /** Updates a control's applicability and links. Excluding a control needs a justification, and every linked id must exist. */
    @Transactional
    open fun update(id: Long, request: IsmsControlRequest, actor: String): IsmsControlDto {
        val control = find(id)
        val applicable = request.applicable ?: true
        val justification = IsmsInput.optional(request.justification, "Justification", IsmsInput.LONG_TEXT)
        // 6.1.3 d) requires the justification for excluding a control.
        if (!applicable && justification == null) {
            throw IsmsValidationException("A justification is required when a control is not applicable")
        }
        val requirementIds = IsmsInput.ids(request.requirementIds, "requirement links")
        val riskIds = IsmsInput.ids(request.riskIds, "risk links")
        val documentIds = IsmsInput.ids(request.documentIds, "document links")
        requireAllExist(requirementIds, "requirement") { requirementLookup.countExisting(it) }
        requireAllExist(riskIds, "risk") { riskLookup.countExisting(it) }
        requireAllExist(documentIds, "document") { documentRepository.findByIdIn(it).size.toLong() }

        control.applicable = applicable
        control.justification = justification
        control.implementationStatus = request.implementationStatus ?: IsmsImplementationStatus.NOT_STARTED
        control.owner = IsmsInput.optional(request.owner, "Owner")
        control.evidence = IsmsInput.optional(request.evidence, "Evidence", IsmsInput.LONG_TEXT)
        control.lastReviewedOn = request.lastReviewedOn
        control.requirementIds.clear(); control.requirementIds.addAll(requirementIds)
        control.riskIds.clear(); control.riskIds.addAll(riskIds)
        control.documentIds.clear(); control.documentIds.addAll(documentIds)
        control.updatedBy = actor
        control.updatedAt = Instant.now()
        controlRepository.update(control)
        log.info("ISMS control {} updated by {} (outcome=success)", control.controlRef, IsmsInput.forLog(actor))
        return get(id)
    }

    // ---- Pickers --------------------------------------------------------------------------

    @Transactional
    open fun searchRequirements(search: String?, page: Int?, size: Int?): IsmsPage<IsmsLookupItem> {
        val result = requirementLookup.searchLabels(IsmsInput.likePattern(search), IsmsInput.pageable(page, size))
        return IsmsPage.of(result) { IsmsLookupItem((it[0] as Number).toLong(), it[1].toString()) }
    }

    /** Paged risk picker for treatments and control links. */
    @Transactional
    open fun searchRisks(search: String?, page: Int?, size: Int?): IsmsPage<IsmsRiskSummary> {
        val result = riskLookup.searchSummaries(IsmsInput.likePattern(search), IsmsInput.pageable(page, size))
        return IsmsPage.of(result, ::toRiskSummary)
    }

    fun riskSummaries(ids: Collection<Long>): Map<Long, IsmsRiskSummary> =
        if (ids.isEmpty()) emptyMap() else riskLookup.findSummaries(ids).map(::toRiskSummary).associateBy { it.id }

    private fun toRiskSummary(row: Array<Any?>) = IsmsRiskSummary(
        id = (row[0] as Number).toLong(),
        name = row[1]?.toString().orEmpty(),
        riskLevel = (row[2] as Number?)?.toInt(),
        status = row[3]?.toString()
    )

    // ---- Mapping ---------------------------------------------------------------------------

    fun toDto(c: IsmsControl, links: IsmsControlLinks? = null) = IsmsControlDto(
        id = c.id!!, controlRef = c.controlRef, title = c.title, theme = c.theme,
        applicable = c.applicable, justification = c.justification,
        implementationStatus = c.implementationStatus, owner = c.owner, evidence = c.evidence,
        lastReviewedOn = c.lastReviewedOn,
        requirementIds = c.requirementIds.sorted(), riskIds = c.riskIds.sorted(), documentIds = c.documentIds.sorted(),
        updatedBy = c.updatedBy, updatedAt = c.updatedAt, links = links
    )

    private fun links(c: IsmsControl): IsmsControlLinks {
        val requirements = if (c.requirementIds.isEmpty()) emptyList() else requirementLookup.findLabels(c.requirementIds)
            .map { IsmsLookupItem((it[0] as Number).toLong(), it[1].toString()) }
        val risks = riskSummaries(c.riskIds).values.map { IsmsLookupItem(it.id, it.name) }
        val documents = if (c.documentIds.isEmpty()) emptyList() else documentRepository.findByIdIn(c.documentIds)
            .map { IsmsLookupItem(it.id!!, "${it.docCode} ${it.title}") }
        return IsmsControlLinks(requirements.sortedBy { it.id }, risks.sortedBy { it.id }, documents.sortedBy { it.id })
    }

    private fun requireAllExist(ids: Set<Long>, kind: String, count: (Set<Long>) -> Long) {
        if (ids.isNotEmpty() && count(ids) != ids.size.toLong()) {
            throw IsmsValidationException("A linked $kind does not exist")
        }
    }

    private fun find(id: Long): IsmsControl = controlRepository.findById(id).orElseThrow { IsmsNotFoundException("Control") }
}
