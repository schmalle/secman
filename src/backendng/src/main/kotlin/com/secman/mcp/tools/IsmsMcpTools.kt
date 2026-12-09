package com.secman.mcp.tools

import com.secman.domain.IsmsAuditStatus
import com.secman.domain.IsmsControlTheme
import com.secman.domain.IsmsCorrectiveKind
import com.secman.domain.IsmsCorrectiveStatus
import com.secman.domain.IsmsDocumentStatus
import com.secman.domain.IsmsImplementationStatus
import com.secman.domain.McpOperation
import com.secman.dto.mcp.McpExecutionContext
import com.secman.exception.IsmsNotFoundException
import com.secman.exception.IsmsValidationException
import com.secman.service.IsmsAuditService
import com.secman.service.IsmsControlService
import com.secman.service.IsmsCorrectiveActionService
import com.secman.service.IsmsDashboardService
import com.secman.service.IsmsDocumentService
import com.secman.service.IsmsInput
import io.micronaut.json.JsonMapper
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory

/*
 * Read-only MCP tools of the ISMS workspace (docs/ISMS.md). Permission ISMS_READ gates them in
 * McpToolPermissions; each execute() additionally requires delegation and an ADMIN, SECCHAMPION
 * or ISMS_MANAGER delegated user, matching the REST controllers' @Secured.
 */

private val ismsToolLog = LoggerFactory.getLogger("com.secman.mcp.tools.IsmsMcpTools")

/** Shared guard and argument parsing for the ISMS tools. */
internal object IsmsToolSupport {
    fun guard(context: McpExecutionContext): McpToolResult.Error? =
        requireDelegation(context) ?: requireAnyUserRole(
            context, "ADMIN", "SECCHAMPION", "ISMS_MANAGER",
            message = "ADMIN, SECCHAMPION or ISMS_MANAGER role required for ISMS tools"
        )

    /** Parses an optional enum argument; an unknown value is a caller error, not "no filter". */
    inline fun <reified E : Enum<E>> enumArg(arguments: Map<String, Any>, name: String): Result<E?> {
        val raw = (arguments[name] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return Result.success(null)
        val value = enumValues<E>().firstOrNull { it.name.equals(raw, ignoreCase = true) }
            ?: return Result.failure(IllegalArgumentException("Invalid $name. Allowed: ${enumValues<E>().joinToString { it.name }}"))
        return Result.success(value)
    }

    fun intArg(arguments: Map<String, Any>, name: String): Int? = (arguments[name] as? Number)?.toInt()

    fun boolArg(arguments: Map<String, Any>, name: String): Boolean? = arguments[name] as? Boolean

    /** DTOs become plain maps, so the MCP transport serializes them like every other tool result. */
    fun plain(jsonMapper: JsonMapper, value: Any): Any =
        jsonMapper.readValue(jsonMapper.writeValueAsString(value), Any::class.java) ?: emptyMap<String, Any>()

    /** Executes a tool body; any failure is logged by class name only and returned as a generic error so no internals reach the caller. */
    fun run(name: String, block: () -> McpToolResult): McpToolResult = try {
        block()
    } catch (e: Exception) {
        ismsToolLog.warn("ISMS MCP tool {} failed ({})", name, e.javaClass.simpleName)
        McpToolResult.error("EXECUTION_ERROR", "The ISMS tool failed")
    }

    /**
     * Like [run] for the tools that change data: validation and not-found messages are written for
     * the caller (they name fields, never internals) and are passed on; anything else stays generic.
     */
    fun runWrite(name: String, block: () -> McpToolResult): McpToolResult = try {
        block()
    } catch (e: IsmsValidationException) {
        McpToolResult.error("VALIDATION_ERROR", e.message ?: "Invalid input")
    } catch (e: IsmsNotFoundException) {
        McpToolResult.error("NOT_FOUND", e.message ?: "Not found")
    } catch (e: Exception) {
        ismsToolLog.warn("ISMS MCP tool {} failed ({})", name, e.javaClass.simpleName)
        McpToolResult.error("EXECUTION_ERROR", "The ISMS tool failed")
    }

    /** The delegated user as the actor name the services record; guard() has already proven a delegation exists. */
    fun actor(context: McpExecutionContext): String = context.delegatedUsername ?: context.delegatedUserEmail ?: "mcp"

    /** One audit line per write: actor, tool, target and outcome. */
    fun audit(tool: String, actor: String, target: String, outcome: String) {
        ismsToolLog.info("ISMS MCP {} by {} target={} outcome={}", tool, IsmsInput.forLog(actor), IsmsInput.forLog(target), outcome)
    }

    val PAGING = mapOf(
        "page" to mapOf("type" to "integer", "description" to "0-based page, default 0"),
        "size" to mapOf("type" to "integer", "description" to "Page size, default 50, max 200")
    )
}

/** Read-only MCP tool returning the ISMS dashboard figures. */
@Singleton
class GetIsmsDashboardTool(
    private val dashboardService: IsmsDashboardService,
    private val jsonMapper: JsonMapper
) : McpTool {
    override val name = "get_isms_dashboard"
    override val description = "ISMS (ISO 27001:2022) status: scope, Statement of Applicability coverage, documents, " +
        "corrective actions, audits, objectives, awareness, risk treatments and overdue items."
    override val operation = McpOperation.READ
    override val inputSchema = mapOf("type" to "object", "properties" to emptyMap<String, Any>())

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        IsmsToolSupport.guard(context)?.let { return it }
        return IsmsToolSupport.run(name) { McpToolResult.success(IsmsToolSupport.plain(jsonMapper, dashboardService.dashboard())) }
    }
}

/** Read-only MCP tool listing Statement of Applicability controls with optional filters. */
@Singleton
class GetIsmsStatementOfApplicabilityTool(
    private val controlService: IsmsControlService,
    private val jsonMapper: JsonMapper
) : McpTool {
    override val name = "get_isms_statement_of_applicability"
    override val description = "The ISMS Statement of Applicability: Annex A:2022 controls with applicability, " +
        "justification, implementation status, owner and linked requirement/risk/document ids."
    override val operation = McpOperation.READ
    override val inputSchema = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "theme" to mapOf("type" to "string", "enum" to IsmsControlTheme.entries.map { it.name }),
            "status" to mapOf("type" to "string", "enum" to IsmsImplementationStatus.entries.map { it.name }),
            "applicable" to mapOf("type" to "boolean")
        )
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        IsmsToolSupport.guard(context)?.let { return it }
        val theme = IsmsToolSupport.enumArg<IsmsControlTheme>(arguments, "theme")
        val status = IsmsToolSupport.enumArg<IsmsImplementationStatus>(arguments, "status")
        (theme.exceptionOrNull() ?: status.exceptionOrNull())?.let { return McpToolResult.error("VALIDATION_ERROR", it.message!!) }
        return IsmsToolSupport.run(name) {
            val controls = controlService.list(theme.getOrNull(), status.getOrNull(), IsmsToolSupport.boolArg(arguments, "applicable"), null)
            McpToolResult.success(mapOf("controls" to IsmsToolSupport.plain(jsonMapper, controls), "total" to controls.size))
        }
    }
}

/** Read-only MCP tool listing the document register; metadata only, never file contents. */
@Singleton
class ListIsmsDocumentsTool(
    private val documentService: IsmsDocumentService,
    private val jsonMapper: JsonMapper
) : McpTool {
    override val name = "list_isms_documents"
    override val description = "The ISMS document register (policies, procedures, standards) with status, " +
        "current version and review dates. Metadata only; no file contents."
    override val operation = McpOperation.READ
    override val inputSchema = mapOf(
        "type" to "object",
        "properties" to mapOf("status" to mapOf("type" to "string", "enum" to IsmsDocumentStatus.entries.map { it.name })) +
            IsmsToolSupport.PAGING
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        IsmsToolSupport.guard(context)?.let { return it }
        val status = IsmsToolSupport.enumArg<IsmsDocumentStatus>(arguments, "status")
        status.exceptionOrNull()?.let { return McpToolResult.error("VALIDATION_ERROR", it.message!!) }
        return IsmsToolSupport.run(name) {
            val page = documentService.list(
                status.getOrNull(), null, null,
                IsmsToolSupport.intArg(arguments, "page"), IsmsToolSupport.intArg(arguments, "size")
            )
            McpToolResult.success(IsmsToolSupport.plain(jsonMapper, page))
        }
    }
}

/** Read-only MCP tool listing corrective actions with optional filters. */
@Singleton
class ListIsmsCorrectiveActionsTool(
    private val correctiveService: IsmsCorrectiveActionService,
    private val jsonMapper: JsonMapper
) : McpTool {
    override val name = "list_isms_corrective_actions"
    override val description = "The ISMS nonconformity and corrective action (CAPA) register with lifecycle status, " +
        "owner, due date and overdue flag."
    override val operation = McpOperation.READ
    override val inputSchema = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "status" to mapOf("type" to "string", "enum" to IsmsCorrectiveStatus.entries.map { it.name }),
            "kind" to mapOf("type" to "string", "enum" to IsmsCorrectiveKind.entries.map { it.name })
        ) + IsmsToolSupport.PAGING
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        IsmsToolSupport.guard(context)?.let { return it }
        val status = IsmsToolSupport.enumArg<IsmsCorrectiveStatus>(arguments, "status")
        val kind = IsmsToolSupport.enumArg<IsmsCorrectiveKind>(arguments, "kind")
        (status.exceptionOrNull() ?: kind.exceptionOrNull())?.let { return McpToolResult.error("VALIDATION_ERROR", it.message!!) }
        return IsmsToolSupport.run(name) {
            val page = correctiveService.list(
                status.getOrNull(), kind.getOrNull(), null,
                IsmsToolSupport.intArg(arguments, "page"), IsmsToolSupport.intArg(arguments, "size")
            )
            McpToolResult.success(IsmsToolSupport.plain(jsonMapper, page))
        }
    }
}

/** Read-only MCP tool listing audits. */
@Singleton
class ListIsmsAuditsTool(
    private val auditService: IsmsAuditService,
    private val jsonMapper: JsonMapper
) : McpTool {
    override val name = "list_isms_audits"
    override val description = "The ISMS internal audit programme with status, dates, finding counts and open nonconformities."
    override val operation = McpOperation.READ
    override val inputSchema = mapOf(
        "type" to "object",
        "properties" to mapOf("status" to mapOf("type" to "string", "enum" to IsmsAuditStatus.entries.map { it.name })) +
            IsmsToolSupport.PAGING
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        IsmsToolSupport.guard(context)?.let { return it }
        val status = IsmsToolSupport.enumArg<IsmsAuditStatus>(arguments, "status")
        status.exceptionOrNull()?.let { return McpToolResult.error("VALIDATION_ERROR", it.message!!) }
        return IsmsToolSupport.run(name) {
            val page = auditService.list(status.getOrNull(), IsmsToolSupport.intArg(arguments, "page"), IsmsToolSupport.intArg(arguments, "size"))
            McpToolResult.success(IsmsToolSupport.plain(jsonMapper, page))
        }
    }
}
