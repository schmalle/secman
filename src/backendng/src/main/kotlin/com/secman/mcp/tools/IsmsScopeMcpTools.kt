package com.secman.mcp.tools

import com.secman.domain.IsmsClassification
import com.secman.domain.IsmsScopeSectionKey
import com.secman.domain.McpOperation
import com.secman.dto.IsmsAiScopeRequest
import com.secman.dto.IsmsScopeMetaRequest
import com.secman.dto.IsmsScopeRequest
import com.secman.dto.IsmsScopeSectionRequest
import com.secman.dto.mcp.McpExecutionContext
import com.secman.exception.IsmsValidationException
import com.secman.service.IsmsAiScopeService
import com.secman.service.IsmsContextService
import com.secman.service.IsmsScopeDocumentService
import com.secman.service.IsmsScopeRegisterService
import io.micronaut.json.JsonMapper
import jakarta.inject.Singleton

/*
 * MCP tools for the ISMS scope document (docs/ISMS.md, "Scope document"). Reads need ISMS_READ,
 * writes ISMS_WRITE and the single approval tool ISMS_APPROVE (see McpToolPermissions). Every
 * execute() also requires delegation and an ADMIN, SECCHAMPION or ISMS_MANAGER delegated user, and
 * every write goes through the same service call as the UI, so limits, validation, the draft reset
 * and the segregation of duties are identical on both channels.
 */

private val OBJECT = "object"

/** Delegation first, then the ISMS role check shared with the read tools; the caller of every tool here is a named user. */
private fun scopeGuard(context: McpExecutionContext): McpToolResult.Error? =
    requireDelegation(context) ?: IsmsToolSupport.guard(context)

/** Reads the scope document as data: scope, meta, chapters, registers and readiness findings. */
@Singleton
class GetIsmsScopeDocumentTool(
    private val documentService: IsmsScopeDocumentService,
    private val jsonMapper: JsonMapper
) : McpTool {
    override val name = "get_isms_scope_document"
    override val description = "The ISMS scope document (clause 4.3) as data: scope statement, cover details, chapter texts, " +
        "processes, exclusions, interfaces, obligations, references, system categories, entities, review triggers, " +
        "version history and the completeness findings (BLOCKER stops approval)."
    override val operation = McpOperation.READ
    override val inputSchema = mapOf("type" to OBJECT, "properties" to emptyMap<String, Any>())

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        scopeGuard(context)?.let { return it }
        return IsmsToolSupport.run(name) { McpToolResult.success(IsmsToolSupport.plain(jsonMapper, documentService.overview())) }
    }
}

/** Reads the escaped HTML preview of the draft document together with its findings. */
@Singleton
class PreviewIsmsScopeDocumentTool(
    private val documentService: IsmsScopeDocumentService,
    private val jsonMapper: JsonMapper
) : McpTool {
    override val name = "preview_isms_scope_document"
    override val description = "Preview of the scope document as escaped HTML plus the completeness findings and whether it can be approved. Changes nothing."
    override val operation = McpOperation.READ
    override val inputSchema = mapOf("type" to OBJECT, "properties" to emptyMap<String, Any>())

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        scopeGuard(context)?.let { return it }
        return IsmsToolSupport.run(name) { McpToolResult.success(IsmsToolSupport.plain(jsonMapper, documentService.preview())) }
    }
}

/** Updates the scope record, cover details and chapter texts; omitted fields keep their value. */
@Singleton
class UpdateIsmsScopeTool(
    private val contextService: IsmsContextService,
    private val registers: IsmsScopeRegisterService,
    private val jsonMapper: JsonMapper
) : McpTool {
    override val name = "update_isms_scope"
    override val description = "Edit the ISMS scope: scopeStatement, boundaries, exclusions (legacy free text), version, " +
        "cover details in `meta` and chapter texts in `sections` (keys: ${IsmsScopeSectionKey.entries.joinToString { it.name }}). " +
        "Only the fields you send change. Any edit puts the scope back to DRAFT and makes you its last editor."
    override val operation = McpOperation.WRITE
    override val inputSchema = mapOf(
        "type" to OBJECT,
        "properties" to mapOf(
            "scopeStatement" to mapOf("type" to "string"), "boundaries" to mapOf("type" to "string"),
            "exclusions" to mapOf("type" to "string"), "version" to mapOf("type" to "string"),
            "meta" to mapOf("type" to OBJECT, "description" to "authors, ownerUnit, approvingBody, reviewCycle, classification (${IsmsClassification.entries.joinToString { it.name }}), organisationName, ismsUnitName"),
            "sections" to mapOf("type" to OBJECT, "description" to "Map of chapter key to text")
        )
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        scopeGuard(context)?.let { return it }
        val actor = IsmsToolSupport.actor(context)
        return IsmsToolSupport.runWrite(name) {
            val changed = mutableListOf<String>()
            if (listOf("scopeStatement", "boundaries", "exclusions", "version").any { it in arguments }) {
                saveScope(arguments, actor)
                changed += "scope"
            }
            (arguments["meta"] as? Map<*, *>)?.let { saveMeta(it, actor); changed += "meta" }
            (arguments["sections"] as? Map<*, *>)?.let { changed += saveSections(it, actor) }
            IsmsToolSupport.audit(name, actor, changed.joinToString(","), "success")
            McpToolResult.success(mapOf("changed" to changed, "status" to "DRAFT"))
        }
    }

    private fun saveScope(arguments: Map<String, Any>, actor: String) {
        val current = contextService.getScope()
        fun pick(key: String, existing: String?) = if (key in arguments) arguments[key] as? String else existing
        contextService.saveScope(
            IsmsScopeRequest(pick("scopeStatement", current.scopeStatement), pick("boundaries", current.boundaries), pick("exclusions", current.exclusions), pick("version", current.version)),
            actor
        )
    }

    private fun saveMeta(meta: Map<*, *>, actor: String) {
        val current = registers.getMeta()
        fun pick(key: String, existing: String?) = if (key in meta) meta[key] as? String else existing
        val classification = (meta["classification"] as? String)?.let { raw ->
            IsmsClassification.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
                ?: throw IsmsValidationException("Invalid classification. Allowed: ${IsmsClassification.entries.joinToString { it.name }}")
        } ?: current.classification
        registers.saveMeta(
            IsmsScopeMetaRequest(
                pick("authors", current.authors), pick("ownerUnit", current.ownerUnit), pick("approvingBody", current.approvingBody),
                pick("reviewCycle", current.reviewCycle), classification, pick("organisationName", current.organisationName), pick("ismsUnitName", current.ismsUnitName)
            ),
            actor
        )
    }

    private fun saveSections(sections: Map<*, *>, actor: String): List<String> = sections.entries.map { (rawKey, body) ->
        val key = IsmsScopeSectionKey.entries.firstOrNull { it.name.equals(rawKey as? String, ignoreCase = true) }
            ?: throw IsmsValidationException("Unknown chapter key. Allowed: ${IsmsScopeSectionKey.entries.joinToString { it.name }}")
        registers.saveSection(key, IsmsScopeSectionRequest(body as? String), actor)
        "section:${key.name}"
    }
}

/** Creates or updates one scope register row. */
@Singleton
class UpsertIsmsScopeItemTool(private val writer: IsmsScopeItemWriter, private val jsonMapper: JsonMapper) : McpTool {
    override val name = "upsert_isms_scope_item"
    override val description = "Create (no id) or update (with id) one row of a scope register. kind: ${writer.scopeKinds.joinToString()}. " +
        "`item` holds the fields of that kind as in the REST API (for example process: area, name, purpose, owner, inScope). Puts the scope back to DRAFT."
    override val operation = McpOperation.WRITE
    override val inputSchema = mapOf(
        "type" to OBJECT,
        "properties" to mapOf(
            "kind" to mapOf("type" to "string", "enum" to writer.scopeKinds),
            "id" to mapOf("type" to "integer"), "item" to mapOf("type" to OBJECT)
        ),
        "required" to listOf("kind", "item")
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult =
        IsmsItemCalls.upsert(name, writer, jsonMapper, arguments, context, writer.scopeKinds)
}

/** Deletes one scope register row. */
@Singleton
class DeleteIsmsScopeItemTool(private val writer: IsmsScopeItemWriter) : McpTool {
    override val name = "delete_isms_scope_item"
    override val description = "Delete one row of a scope register (kind: ${writer.scopeKinds.joinToString()}). Revisions can only be deleted when entered manually."
    override val operation = McpOperation.DELETE
    override val inputSchema = mapOf(
        "type" to OBJECT,
        "properties" to mapOf("kind" to mapOf("type" to "string", "enum" to writer.scopeKinds), "id" to mapOf("type" to "integer")),
        "required" to listOf("kind", "id")
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        scopeGuard(context)?.let { return it }
        val actor = IsmsToolSupport.actor(context)
        val kind = (arguments["kind"] as? String)?.trim().orEmpty()
        val rowId = IsmsToolSupport.intArg(arguments, "id")?.toLong()
            ?: return McpToolResult.error("VALIDATION_ERROR", "id is required")
        if (kind !in writer.scopeKinds) return McpToolResult.error("VALIDATION_ERROR", "Unknown kind. Allowed: ${writer.scopeKinds.joinToString()}")
        return IsmsToolSupport.runWrite(name) {
            writer.delete(kind, rowId, actor)
            IsmsToolSupport.audit(name, actor, "$kind:$rowId", "success")
            McpToolResult.success(mapOf("deleted" to true, "kind" to kind, "id" to rowId))
        }
    }
}

/** Shared body of the upsert tools: guard, parse the id and item, save, audit. */
internal object IsmsItemCalls {
    fun upsert(
        tool: String, writer: IsmsScopeItemWriter, jsonMapper: JsonMapper,
        arguments: Map<String, Any>, context: McpExecutionContext, allowed: List<String>, fixedKind: String? = null
    ): McpToolResult {
        scopeGuard(context)?.let { return it }
        val actor = IsmsToolSupport.actor(context)
        val kind = fixedKind ?: (arguments["kind"] as? String)?.trim().orEmpty()
        if (kind !in allowed) return McpToolResult.error("VALIDATION_ERROR", "Unknown kind. Allowed: ${allowed.joinToString()}")
        val item = (arguments["item"] as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value }
            ?: return McpToolResult.error("VALIDATION_ERROR", "item is required")
        val rowId = IsmsToolSupport.intArg(arguments, "id")?.toLong()
        return IsmsToolSupport.runWrite(tool) {
            val saved = writer.upsert(kind, rowId, item, actor)
            IsmsToolSupport.audit(tool, actor, "$kind:${rowId ?: "new"}", "success")
            McpToolResult.success(IsmsToolSupport.plain(jsonMapper, saved))
        }
    }
}

/** Creates or updates one context issue (clause 4.1). */
@Singleton
class UpsertIsmsContextIssueTool(private val writer: IsmsScopeItemWriter, private val jsonMapper: JsonMapper) : McpTool {
    override val name = "upsert_isms_context_issue"
    override val description = "Create (no id) or update (with id) an internal or external issue of the ISMS context. item: kind (INTERNAL|EXTERNAL), title, description, impact, treatment."
    override val operation = McpOperation.WRITE
    override val inputSchema = IsmsItemSchemas.fixed()

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult =
        IsmsItemCalls.upsert(name, writer, jsonMapper, arguments, context, listOf("context_issue"), "context_issue")
}

/** Creates or updates one interested party (clause 4.2). */
@Singleton
class UpsertIsmsInterestedPartyTool(private val writer: IsmsScopeItemWriter, private val jsonMapper: JsonMapper) : McpTool {
    override val name = "upsert_isms_interested_party"
    override val description = "Create (no id) or update (with id) an interested party. item: name, category, requirements, addressedBy, inScope."
    override val operation = McpOperation.WRITE
    override val inputSchema = IsmsItemSchemas.fixed()

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult =
        IsmsItemCalls.upsert(name, writer, jsonMapper, arguments, context, listOf("interested_party"), "interested_party")
}

/** Creates or updates one role and its responsibilities (clause 5.3). */
@Singleton
class UpsertIsmsResponsibilityTool(private val writer: IsmsScopeItemWriter, private val jsonMapper: JsonMapper) : McpTool {
    override val name = "upsert_isms_responsibility"
    override val description = "Create (no id) or update (with id) an ISMS role. item: roleName, responsibilities, assignee, deputy."
    override val operation = McpOperation.WRITE
    override val inputSchema = IsmsItemSchemas.fixed()

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult =
        IsmsItemCalls.upsert(name, writer, jsonMapper, arguments, context, listOf("responsibility"), "responsibility")
}

/** Creates or updates one security objective (clause 6.2); the target may stay empty while it is pending. */
@Singleton
class UpsertIsmsObjectiveTool(private val writer: IsmsScopeItemWriter, private val jsonMapper: JsonMapper) : McpTool {
    override val name = "upsert_isms_objective"
    override val description = "Create (no id) or update (with id) a security objective. item: title, description, metric, targetValue (empty = target pending), currentValue, unit, direction, kpiSource, owner, dueDate."
    override val operation = McpOperation.WRITE
    override val inputSchema = IsmsItemSchemas.fixed()

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult =
        IsmsItemCalls.upsert(name, writer, jsonMapper, arguments, context, listOf("objective"), "objective")
}

/** The input schema shared by the tools whose kind is fixed. */
internal object IsmsItemSchemas {
    fun fixed(): Map<String, Any> = mapOf(
        "type" to OBJECT,
        "properties" to mapOf("id" to mapOf("type" to "integer"), "item" to mapOf("type" to OBJECT)),
        "required" to listOf("item")
    )
}

/** Approves the scope document: the same completeness blockers and two-person rule as the UI. */
@Singleton
class ApproveIsmsScopeDocumentTool(
    private val contextService: IsmsContextService,
    private val jsonMapper: JsonMapper
) : McpTool {
    override val name = "approve_isms_scope_document"
    override val description = "Approve the ISMS scope document. Refused while the completeness check has a BLOCKER. " +
        "The approver must differ from the last editor for the filed document to become APPROVED; otherwise it stays IN_REVIEW. " +
        "Requires confirm=true. Optional decision and comment are recorded in the version history."
    override val operation = McpOperation.WRITE
    override val inputSchema = mapOf(
        "type" to OBJECT,
        "properties" to mapOf(
            "confirm" to mapOf("type" to "boolean", "description" to "Must be true"),
            "decision" to mapOf("type" to "string"), "comment" to mapOf("type" to "string")
        ),
        "required" to listOf("confirm")
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        scopeGuard(context)?.let { return it }
        if (IsmsToolSupport.boolArg(arguments, "confirm") != true) {
            return McpToolResult.error("CONFIRMATION_REQUIRED", "Set confirm=true to approve the scope document")
        }
        val actor = IsmsToolSupport.actor(context)
        return IsmsToolSupport.runWrite(name) {
            val scope = contextService.approveScope(actor, arguments["decision"] as? String, arguments["comment"] as? String, "MCP")
            IsmsToolSupport.audit(name, actor, "scope:${scope.version}", "success")
            McpToolResult.success(IsmsToolSupport.plain(jsonMapper, scope))
        }
    }
}

/** Asks the AI helper for proposals (processes, exclusions or obligations); stores nothing. */
@Singleton
class SuggestIsmsScopeItemsTool(
    private val helpers: IsmsAiScopeService,
    private val jsonMapper: JsonMapper
) : McpTool {
    override val name = "suggest_isms_scope_items"
    override val description = "Ask the AI helper for proposals for the scope document. kind: processes, exclusions or compliance; " +
        "description: what the organisation does (max 4000 characters, sent to the AI service). Nothing is stored; add what you accept with upsert_isms_scope_item. " +
        "Refused while AI is disabled or the document is classified CONFIDENTIAL/RESTRICTED."
    override val operation = McpOperation.WRITE
    override val inputSchema = mapOf(
        "type" to OBJECT,
        "properties" to mapOf(
            "kind" to mapOf("type" to "string", "enum" to listOf("processes", "exclusions", "compliance")),
            "description" to mapOf("type" to "string")
        ),
        "required" to listOf("kind", "description")
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        scopeGuard(context)?.let { return it }
        val actor = IsmsToolSupport.actor(context)
        val request = IsmsAiScopeRequest(arguments["description"] as? String)
        return IsmsToolSupport.runWrite(name) {
            val answer: Any = when ((arguments["kind"] as? String)?.trim()?.lowercase()) {
                "processes" -> helpers.suggestProcesses(request, actor)
                "exclusions" -> helpers.suggestExclusions(request, actor)
                "compliance" -> helpers.suggestCompliance(request, actor)
                else -> return@runWrite McpToolResult.error("VALIDATION_ERROR", "kind must be processes, exclusions or compliance")
            }
            IsmsToolSupport.audit(name, actor, arguments["kind"].toString(), "success")
            McpToolResult.success(IsmsToolSupport.plain(jsonMapper, answer))
        }
    }
}
