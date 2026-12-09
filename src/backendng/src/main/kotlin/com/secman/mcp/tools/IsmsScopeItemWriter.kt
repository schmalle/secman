package com.secman.mcp.tools

import com.secman.dto.IsmsComplianceRequest
import com.secman.dto.IsmsContextIssueRequest
import com.secman.dto.IsmsInterestedPartyRequest
import com.secman.dto.IsmsInterfaceRequest
import com.secman.dto.IsmsObjectiveRequest
import com.secman.dto.IsmsProcessRequest
import com.secman.dto.IsmsResponsibilityRequest
import com.secman.dto.IsmsScopeEntityRequest
import com.secman.dto.IsmsScopeExclusionRequest
import com.secman.dto.IsmsScopeReferenceRequest
import com.secman.dto.IsmsScopeReviewTriggerRequest
import com.secman.dto.IsmsScopeRevisionRequest
import com.secman.dto.IsmsScopeSystemCategoryRequest
import com.secman.exception.IsmsValidationException
import com.secman.service.IsmsContextService
import com.secman.service.IsmsPlanningService
import com.secman.service.IsmsScopeRegisterService
import io.micronaut.json.JsonMapper
import jakarta.inject.Singleton

/**
 * Maps a register kind to the same service call the REST controller makes, so a write over MCP
 * runs the same validation, limits, draft reset and logging as one from the UI. The item is parsed
 * into the explicit request DTO of its kind; nothing is deserialized into an arbitrary type.
 */
@Singleton
class IsmsScopeItemWriter(
    private val registers: IsmsScopeRegisterService,
    private val context: IsmsContextService,
    private val planning: IsmsPlanningService,
    private val jsonMapper: JsonMapper
) {
    /** How one kind is parsed, saved and (when it can be) deleted. */
    private class Handler(val type: Class<*>, val save: (Long?, Any, String) -> Any, val delete: ((Long, String) -> Unit)? = null)

    private val handlers: Map<String, Handler> = mapOf(
        "process" to Handler(IsmsProcessRequest::class.java, { id, r, a -> registers.saveProcess(id, r as IsmsProcessRequest, a) }, registers::deleteProcess),
        "exclusion" to Handler(IsmsScopeExclusionRequest::class.java, { id, r, a -> registers.saveExclusion(id, r as IsmsScopeExclusionRequest, a) }, registers::deleteExclusion),
        "interface" to Handler(IsmsInterfaceRequest::class.java, { id, r, a -> registers.saveInterface(id, r as IsmsInterfaceRequest, a) }, registers::deleteInterface),
        "compliance" to Handler(IsmsComplianceRequest::class.java, { id, r, a -> registers.saveCompliance(id, r as IsmsComplianceRequest, a) }, registers::deleteCompliance),
        "reference" to Handler(IsmsScopeReferenceRequest::class.java, { id, r, a -> registers.saveReference(id, r as IsmsScopeReferenceRequest, a) }, registers::deleteReference),
        "system_category" to Handler(IsmsScopeSystemCategoryRequest::class.java, { id, r, a -> registers.saveSystemCategory(id, r as IsmsScopeSystemCategoryRequest, a) }, registers::deleteSystemCategory),
        "entity" to Handler(IsmsScopeEntityRequest::class.java, { id, r, a -> registers.saveEntity(id, r as IsmsScopeEntityRequest, a) }, registers::deleteEntity),
        "review_trigger" to Handler(IsmsScopeReviewTriggerRequest::class.java, { id, r, a -> registers.saveReviewTrigger(id, r as IsmsScopeReviewTriggerRequest, a) }, registers::deleteReviewTrigger),
        "revision" to Handler(IsmsScopeRevisionRequest::class.java, { id, r, a -> registers.saveManualRevision(id, r as IsmsScopeRevisionRequest, a) }, registers::deleteManualRevision),
        "context_issue" to Handler(IsmsContextIssueRequest::class.java, { id, r, a -> context.saveIssue(id, r as IsmsContextIssueRequest, a) }),
        "interested_party" to Handler(IsmsInterestedPartyRequest::class.java, { id, r, a -> context.saveParty(id, r as IsmsInterestedPartyRequest, a) }),
        "responsibility" to Handler(IsmsResponsibilityRequest::class.java, { id, r, a -> context.saveResponsibility(id, r as IsmsResponsibilityRequest, a) }),
        "objective" to Handler(IsmsObjectiveRequest::class.java, { id, r, a -> planning.saveObjective(id, r as IsmsObjectiveRequest, a) })
    )

    /** The kinds the scope-item tools accept: every register that can also be deleted. */
    val scopeKinds: List<String> = handlers.filterValues { it.delete != null }.keys.toList()

    /** Creates ([id] null) or updates one row of [kind] from the [item] fields; returns the saved row. */
    fun upsert(kind: String, id: Long?, item: Map<String, Any?>, actor: String): Any {
        val handler = handler(kind)
        val request = try {
            jsonMapper.readValue(jsonMapper.writeValueAsString(item), handler.type) as Any
        } catch (e: Exception) {
            throw IsmsValidationException("The item does not match the fields of kind '$kind'")
        }
        return handler.save(id, request, actor)
    }

    /** Deletes one row of [kind]. */
    fun delete(kind: String, id: Long, actor: String) {
        val remove = handler(kind).delete ?: throw IsmsValidationException("Rows of kind '$kind' cannot be deleted here")
        remove(id, actor)
    }

    private fun handler(kind: String): Handler =
        handlers[kind] ?: throw IsmsValidationException("Unknown kind '$kind'")
}
