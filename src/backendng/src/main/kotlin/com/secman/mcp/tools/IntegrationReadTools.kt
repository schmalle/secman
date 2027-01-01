package com.secman.mcp.tools

import com.secman.domain.McpOperation
import com.secman.domain.McpPermission
import com.secman.dto.IntegrationFindingFilter
import com.secman.dto.IntegrationRunFilter
import com.secman.dto.PqcAssetFilter
import com.secman.dto.PqcVerdict
import com.secman.dto.WebComponentFilter
import com.secman.dto.WebExposureFilter
import com.secman.dto.mcp.McpExecutionContext
import com.secman.repository.UserRepository
import com.secman.service.IntegrationReadService
import com.secman.service.IntegrationRunValidator
import com.secman.service.PqcReadService
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import java.time.Instant

internal val emptySchema: Map<String, Any> = mapOf("type" to "object", "properties" to emptyMap<String, Any>())
internal val idSchema: Map<String, Any> = mapOf(
    "type" to "object",
    "required" to listOf("id"),
    "properties" to mapOf("id" to mapOf("type" to "integer", "minimum" to 1)),
)
internal val pageProperties = mapOf(
    "page" to mapOf("type" to "integer", "minimum" to 0),
    "size" to mapOf("type" to "integer", "minimum" to 1, "maximum" to 100),
)

internal fun delegatedAuthentication(users: UserRepository, context: McpExecutionContext): Authentication? {
    val user = users.findById(context.delegatedUserId!!).orElse(null) ?: return null
    return Authentication.build(
        user.username,
        user.roles.map { it.name },
        mapOf("userId" to user.id!!, "email" to user.email),
    )
}

internal fun integrationRead(
    users: UserRepository,
    context: McpExecutionContext,
    block: (Authentication) -> Any,
): McpToolResult {
    val auth = delegatedAuthentication(users, context)
        ?: return McpToolResult.error("FORBIDDEN", "Delegated user unavailable")
    return try {
        McpToolResult.success(block(auth))
    } catch (error: HttpStatusException) {
        McpToolResult.error(error.status.name, error.message ?: "Integration read rejected")
    }
}

internal fun page(arguments: Map<String, Any>): Pair<Int, Int> =
    ((arguments["page"] as? Number)?.toInt() ?: 0) to
        ((arguments["size"] as? Number)?.toInt() ?: 100)

internal fun id(arguments: Map<String, Any>, name: String = "id"): Long? =
    (arguments[name] as? Number)?.toLong()

/**
 * Rejects an argument whose JSON type differs from the tool's schema. Reading it as absent would drop a
 * filter or a recipient restriction and widen what the call touches. `confirm` is exempt: it counts only
 * when literally true, so any other value already keeps the call a dry run or refuses it.
 */
internal fun typeError(arguments: Map<String, Any>, schema: Map<String, Any>): McpToolResult? {
    val properties = schema["properties"] as? Map<*, *> ?: return null
    val wrong = arguments.entries.firstOrNull { (name, value) ->
        name != "confirm" && when ((properties[name] as? Map<*, *>)?.get("type")) {
            "integer" -> value !is Number || value.toDouble() % 1.0 != 0.0
            "boolean" -> value !is Boolean
            "string" -> value !is String
            else -> false
        }
    } ?: return null
    val expected = (properties[wrong.key] as Map<*, *>)["type"]
    return McpToolResult.error("VALIDATION_ERROR", "${wrong.key} must be of type $expected")
}

/** Exposes the aggregate health of integrations visible to the delegated user. */
@Singleton
class GetIntegrationSummaryTool(
    private val reads: IntegrationReadService,
    private val users: UserRepository,
) : McpTool {
    override val name = "get_integration_summary"
    override val description = "Get an asset-scoped health summary across registered security scanners."
    override val operation = McpOperation.READ
    override val inputSchema = emptySchema

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        requireDelegation(context)?.let { return it }
        if (!context.hasPermission(McpPermission.INTEGRATIONS_READ))
            return McpToolResult.error("FORBIDDEN", "Integration read permission required")
        return integrationRead(users, context, reads::summary)
    }
}

/** Lists integration findings after applying the delegated user's asset scope. */
@Singleton
class ListIntegrationFindingsTool(
    private val reads: IntegrationReadService,
    private val users: UserRepository,
) : McpTool {
    override val name = "list_integration_findings"
    override val description = "List asset-scoped scanner findings with bounded filters for security-work triage."
    override val operation = McpOperation.READ
    override val inputSchema: Map<String, Any> = mapOf(
        "type" to "object",
        "properties" to pageProperties + mapOf(
            "scannerId" to mapOf("type" to "integer", "minimum" to 1),
            "subjectId" to mapOf("type" to "integer", "minimum" to 1),
            "githubRepositoryId" to mapOf("type" to "integer", "minimum" to 1),
            "source" to mapOf("type" to "string"),
            "owner" to mapOf("type" to "string", "maxLength" to 255),
            "severity" to mapOf("type" to "string", "enum" to listOf("CRITICAL", "HIGH", "MEDIUM", "LOW", "INFO")),
            "state" to mapOf("type" to "string", "enum" to listOf("OPEN", "RESOLVED")),
            "search" to mapOf("type" to "string", "maxLength" to 200),
            "includeHistorical" to mapOf("type" to "boolean", "default" to false),
            "assetId" to mapOf("type" to "integer", "minimum" to 1),
            "ruleId" to mapOf("type" to "string", "maxLength" to 200),
            "cwe" to mapOf("type" to "string", "pattern" to "^CWE-[0-9]{1,6}$"),
            "owasp" to mapOf("type" to "string", "maxLength" to 100),
            "validation" to mapOf("type" to "string", "enum" to IntegrationRunValidator.VALIDATION_STATES.sorted()),
            "suppressed" to mapOf("type" to "boolean"),
        ),
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        requireDelegation(context)?.let { return it }
        if (!context.hasPermission(McpPermission.INTEGRATIONS_READ))
            return McpToolResult.error("FORBIDDEN", "Integration read permission required")
        typeError(arguments, inputSchema)?.let { return it }
        val (page, size) = page(arguments)
        val filter = IntegrationFindingFilter(
            scannerId = id(arguments, "scannerId"),
            subjectId = id(arguments, "subjectId"),
            githubRepositoryId = id(arguments, "githubRepositoryId"),
            source = arguments["source"] as? String,
            owner = arguments["owner"] as? String,
            severity = arguments["severity"] as? String,
            state = arguments["state"] as? String,
            search = arguments["search"] as? String,
            includeHistorical = arguments["includeHistorical"] as? Boolean ?: false,
            assetId = id(arguments, "assetId"),
            ruleId = arguments["ruleId"] as? String,
            cwe = arguments["cwe"] as? String,
            owasp = arguments["owasp"] as? String,
            validation = arguments["validation"] as? String,
            suppressed = arguments["suppressed"] as? Boolean,
        )
        return integrationRead(users, context) { reads.findings(page, size, filter, it) }
    }
}

/** Resolves one integration finding without bypassing delegated asset access. */
@Singleton
class GetIntegrationFindingTool(
    private val reads: IntegrationReadService,
    private val users: UserRepository,
) : McpTool {
    override val name = "get_integration_finding"
    override val description = "Get one asset-scoped scanner finding by its SecMan identifier."
    override val operation = McpOperation.READ
    override val inputSchema = idSchema

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        requireDelegation(context)?.let { return it }
        if (!context.hasPermission(McpPermission.INTEGRATIONS_READ))
            return McpToolResult.error("FORBIDDEN", "Integration read permission required")
        val findingId = id(arguments) ?: return McpToolResult.error("VALIDATION_ERROR", "id is required")
        return integrationRead(users, context) { reads.finding(findingId, it) }
    }
}

/** Lists historical integration runs visible to the delegated user. */
@Singleton
class ListIntegrationRunsTool(
    private val reads: IntegrationReadService,
    private val users: UserRepository,
) : McpTool {
    override val name = "list_integration_runs"
    override val description = "List asset-scoped scanner runs for operational and regression analysis."
    override val operation = McpOperation.READ
    override val inputSchema: Map<String, Any> = mapOf(
        "type" to "object",
        "properties" to pageProperties + mapOf(
            "scannerId" to mapOf("type" to "integer", "minimum" to 1),
            "subjectId" to mapOf("type" to "integer", "minimum" to 1),
            "assetId" to mapOf("type" to "integer", "minimum" to 1),
            "status" to mapOf("type" to "string", "enum" to IntegrationRunValidator.STATUSES.sorted()),
            "since" to mapOf("type" to "string", "format" to "date-time"),
        ),
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        requireDelegation(context)?.let { return it }
        if (!context.hasPermission(McpPermission.INTEGRATIONS_READ))
            return McpToolResult.error("FORBIDDEN", "Integration read permission required")
        typeError(arguments, inputSchema)?.let { return it }
        val (page, size) = page(arguments)
        val since = (arguments["since"] as? String)?.let {
            runCatching { Instant.parse(it) }.getOrNull()
                ?: return McpToolResult.error("VALIDATION_ERROR", "since must be an ISO-8601 instant")
        }
        val filter = IntegrationRunFilter(id(arguments, "scannerId"), id(arguments, "subjectId"),
            id(arguments, "assetId"), arguments["status"] as? String, since)
        return integrationRead(users, context) { reads.runs(page, size, filter, it) }
    }
}

/** Resolves one integration run together with its authorized finding snapshot. */
@Singleton
class GetIntegrationRunTool(
    private val reads: IntegrationReadService,
    private val users: UserRepository,
) : McpTool {
    override val name = "get_integration_run"
    override val description = "Get one asset-scoped scanner run with its historical finding snapshot."
    override val operation = McpOperation.READ
    override val inputSchema = idSchema

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        requireDelegation(context)?.let { return it }
        if (!context.hasPermission(McpPermission.INTEGRATIONS_READ))
            return McpToolResult.error("FORBIDDEN", "Integration read permission required")
        val runId = id(arguments) ?: return McpToolResult.error("VALIDATION_ERROR", "id is required")
        return integrationRead(users, context) { reads.run(runId, it) }
    }
}

/** Summarizes external exposure and current web components within delegated asset scope. */
@Singleton
class GetWebExposureSummaryTool(
    private val reads: IntegrationReadService,
    private val users: UserRepository,
) : McpTool {
    override val name = "get_web_exposure_summary"
    override val description = "Get asset-scoped external exposure and software component totals."
    override val operation = McpOperation.READ
    override val inputSchema = emptySchema

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        requireDelegation(context)?.let { return it }
        requireAnyRole(context, "ADMIN", "VULN", "SECCHAMPION")?.let { return it }
        if (!context.hasPermission(McpPermission.INTEGRATIONS_READ))
            return McpToolResult.error("FORBIDDEN", "Integration read permission required")
        return integrationRead(users, context, reads::webExposureSummary)
    }
}

/** Lists current reachability observations within delegated asset scope. */
@Singleton
class ListWebExposuresTool(
    private val reads: IntegrationReadService,
    private val users: UserRepository,
) : McpTool {
    override val name = "list_web_exposures"
    override val description = "List asset-scoped external web reachability observations."
    override val operation = McpOperation.READ
    override val inputSchema: Map<String, Any> = mapOf(
        "type" to "object",
        "properties" to pageProperties + mapOf(
            "reachability" to mapOf(
                "type" to "string",
                "enum" to listOf("REACHABLE", "UNREACHABLE", "UNKNOWN")
            ),
            "assetId" to mapOf("type" to "integer", "minimum" to 1),
        ),
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        requireDelegation(context)?.let { return it }
        requireAnyRole(context, "ADMIN", "VULN", "SECCHAMPION")?.let { return it }
        if (!context.hasPermission(McpPermission.INTEGRATIONS_READ))
            return McpToolResult.error("FORBIDDEN", "Integration read permission required")
        typeError(arguments, inputSchema)?.let { return it }
        val (page, size) = page(arguments)
        return integrationRead(users, context) {
            reads.webExposures(
                page, size, WebExposureFilter(arguments["reachability"] as? String, id(arguments, "assetId")), it
            )
        }
    }
}

/** Lists detected JavaScript, CSS and web-server components within delegated asset scope. */
@Singleton
class ListWebComponentsTool(
    private val reads: IntegrationReadService,
    private val users: UserRepository,
) : McpTool {
    override val name = "list_web_components"
    override val description = "List asset-scoped web software components with bounded filters."
    override val operation = McpOperation.READ
    override val inputSchema: Map<String, Any> = mapOf(
        "type" to "object",
        "properties" to pageProperties + mapOf(
            "category" to mapOf(
                "type" to "string",
                "enum" to listOf("JAVASCRIPT_LIBRARY", "CSS_LIBRARY", "WEB_SERVER")
            ),
            "state" to mapOf("type" to "string", "enum" to listOf("OPEN", "RESOLVED")),
            "search" to mapOf("type" to "string", "maxLength" to 200),
            "includeHistorical" to mapOf("type" to "boolean", "default" to false),
            "assetId" to mapOf("type" to "integer", "minimum" to 1),
        ),
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        requireDelegation(context)?.let { return it }
        requireAnyRole(context, "ADMIN", "VULN", "SECCHAMPION")?.let { return it }
        if (!context.hasPermission(McpPermission.INTEGRATIONS_READ))
            return McpToolResult.error("FORBIDDEN", "Integration read permission required")
        typeError(arguments, inputSchema)?.let { return it }
        val (page, size) = page(arguments)
        return integrationRead(users, context) {
            reads.webComponents(
                page,
                size,
                WebComponentFilter(
                    arguments["category"] as? String,
                    (arguments["state"] as? String) ?: "OPEN",
                    arguments["search"] as? String,
                    id(arguments, "assetId"),
                    arguments["includeHistorical"] as? Boolean ?: false,
                ),
                it,
            )
        }
    }
}

/** Lists scanned assets with their post-quantum readiness verdict within delegated asset scope. */
@Singleton
class ListPqcAssetsTool(
    private val reads: PqcReadService,
    private val users: UserRepository,
) : McpTool {
    override val name = "list_pqc_assets"
    override val description = "List asset-scoped post-quantum TLS readiness, one row per scanned asset. " +
        "Covers the TLS key exchange only."
    override val operation = McpOperation.READ
    override val inputSchema: Map<String, Any> = mapOf(
        "type" to "object",
        "properties" to pageProperties + mapOf(
            "verdict" to mapOf("type" to "string", "enum" to PqcVerdict.entries.map { it.name }),
            "search" to mapOf("type" to "string", "maxLength" to 200),
        ),
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        requireDelegation(context)?.let { return it }
        requireAnyRole(context, "ADMIN", "VULN", "SECCHAMPION")?.let { return it }
        if (!context.hasPermission(McpPermission.INTEGRATIONS_READ))
            return McpToolResult.error("FORBIDDEN", "Integration read permission required")
        typeError(arguments, inputSchema)?.let { return it }
        val (page, size) = page(arguments)
        val filter = PqcAssetFilter(arguments["verdict"] as? String, arguments["search"] as? String)
        return integrationRead(users, context) { auth ->
            val result = reads.assets(page, size, filter, auth)
            // The MCP serializer has no java.time support, so the timestamp travels as ISO-8601 text.
            mapOf(
                "content" to result.content.map {
                    mapOf("assetId" to it.assetId, "assetName" to it.assetName, "owner" to it.owner,
                        "cloudAccountId" to it.cloudAccountId, "verdict" to it.verdict,
                        "endpointCount" to it.endpointCount, "affectedEndpointCount" to it.affectedEndpointCount,
                        "lastObservedAt" to it.lastObservedAt.toString(), "current" to it.current)
                },
                "page" to result.page, "size" to result.size,
                "totalElements" to result.totalElements, "totalPages" to result.totalPages,
            )
        }
    }
}
