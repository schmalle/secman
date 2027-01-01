package com.secman.mcp.tools

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.IntegrationAttachment
import com.secman.domain.McpOperation
import com.secman.domain.McpPermission
import com.secman.dto.DirectIntegrationRunRequest
import com.secman.dto.IntegrationPrivacyNotificationRequest
import com.secman.dto.IntegrationRunAck
import com.secman.dto.IntegrationScannerRequest
import com.secman.dto.IntegrationSubjectRequest
import com.secman.dto.PqcObservationFilter
import com.secman.dto.PqcSendRequest
import com.secman.dto.PrivacySummaryFilter
import com.secman.dto.mcp.McpExecutionContext
import com.secman.repository.UserRepository
import com.secman.service.IntegrationAdminService
import com.secman.service.IntegrationDirectRunService
import com.secman.service.IntegrationHealthNotifier
import com.secman.service.IntegrationPrivacyNotificationService
import com.secman.service.IntegrationReadService
import com.secman.service.IntegrationRunValidator
import com.secman.service.IntegrationScanTargetService
import com.secman.service.PqcOwnerMailService
import com.secman.service.PqcReadService
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import java.util.Base64

private val INTEGRATION_READERS = listOf("ADMIN", "VULN", "SECCHAMPION")

private val positiveId = mapOf("type" to "integer", "minimum" to 1)

private fun objectSchema(properties: Map<String, Any>, vararg required: String): Map<String, Any> =
    mapOf("type" to "object", "required" to required.toList(), "properties" to properties)

/**
 * Preamble shared by the integration tools: delegation, permission, then the delegated user's own roles
 * (an admin API key does not replace them). Object scope stays in the service behind [call].
 */
abstract class GuardedIntegrationTool(
    private val users: UserRepository,
    private val permission: McpPermission,
    private val roles: List<String> = emptyList(),
) : McpTool {
    final override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        requireDelegation(context)?.let { return it }
        if (!context.hasPermission(permission))
            return McpToolResult.error("FORBIDDEN", "${permission.name} permission required")
        if (roles.isNotEmpty())
            requireAnyUserRole(context, *roles.toTypedArray(), message = "Insufficient role to use this tool")
                ?.let { return it }
        typeError(arguments, inputSchema)?.let { return it }
        return integrationRead(users, context) { call(arguments, it) }
    }

    /** Failures are reported by throwing [HttpStatusException]. */
    protected abstract fun call(arguments: Map<String, Any>, auth: Authentication): Any

    protected fun invalid(message: String): Nothing = throw HttpStatusException(HttpStatus.BAD_REQUEST, message)

    protected fun requiredId(arguments: Map<String, Any>, name: String): Long =
        id(arguments, name) ?: invalid("$name is required")

    /** File as base64. Stored files are at most 1 MiB each, so one answer stays below 1.5 MB of text. */
    protected fun file(attachment: IntegrationAttachment): Map<String, Any> = mapOf(
        "fileName" to attachment.fileName, "contentType" to attachment.contentType,
        "sizeBytes" to attachment.content.size, "base64" to Base64.getEncoder().encodeToString(attachment.content),
    )
}

/** Scanner list of `GET /scanners`. */
@Singleton
class ListIntegrationScannersTool(private val reads: IntegrationReadService, users: UserRepository) :
    GuardedIntegrationTool(users, McpPermission.INTEGRATIONS_READ) {
    override val name = "list_integration_scanners"
    override val description = "List integration scanners that have subjects in the delegated user's asset scope."
    override val operation = McpOperation.READ
    override val inputSchema = emptySchema
    override fun call(arguments: Map<String, Any>, auth: Authentication): Any = reads.scanners(auth)
}

/** One subject of `GET /subjects/{id}`. */
@Singleton
class GetIntegrationSubjectTool(private val reads: IntegrationReadService, users: UserRepository) :
    GuardedIntegrationTool(users, McpPermission.INTEGRATIONS_READ) {
    override val name = "get_integration_subject"
    override val description = "Get one asset-scoped integration subject by its identifier."
    override val operation = McpOperation.READ
    override val inputSchema = idSchema
    override fun call(arguments: Map<String, Any>, auth: Authentication): Any =
        reads.subject(requiredId(arguments, "id"), auth)
}

/** Lets a client check the contract version before it submits. */
@Singleton
class GetIntegrationCapabilitiesTool(private val reads: IntegrationReadService, users: UserRepository) :
    GuardedIntegrationTool(users, McpPermission.INTEGRATIONS_READ) {
    override val name = "get_integration_capabilities"
    override val description = "Get the integration contract version, limits, sources and direct modes."
    override val operation = McpOperation.READ
    override val inputSchema = emptySchema
    override fun call(arguments: Map<String, Any>, auth: Authentication): Any = reads.capabilities()
}

/** Finding evidence, which run and finding reads only name. */
@Singleton
class GetIntegrationFindingAttachmentTool(private val reads: IntegrationReadService, users: UserRepository) :
    GuardedIntegrationTool(users, McpPermission.INTEGRATIONS_READ) {
    override val name = "get_integration_finding_attachment"
    override val description = "Download one finding attachment as base64 (up to 1 MiB of file content)."
    override val operation = McpOperation.READ
    override val inputSchema = objectSchema(
        mapOf("findingId" to positiveId, "attachmentId" to positiveId), "findingId", "attachmentId")
    override fun call(arguments: Map<String, Any>, auth: Authentication): Any =
        file(reads.attachment(requiredId(arguments, "findingId"), requiredId(arguments, "attachmentId"), auth))
}

/** Run screenshot, which the run detail only names. */
@Singleton
class GetIntegrationRunScreenshotTool(private val reads: IntegrationReadService, users: UserRepository) :
    GuardedIntegrationTool(users, McpPermission.INTEGRATIONS_READ) {
    override val name = "get_integration_run_screenshot"
    override val description = "Download one run screenshot as base64 (up to 1 MiB of file content)."
    override val operation = McpOperation.READ
    override val inputSchema = objectSchema(
        mapOf("runId" to positiveId, "screenshotId" to positiveId), "runId", "screenshotId")
    override fun call(arguments: Map<String, Any>, auth: Authentication): Any =
        file(reads.screenshot(requiredId(arguments, "runId"), requiredId(arguments, "screenshotId"), auth))
}

/** Worklist and health view of recurring checks. */
@Singleton
class ListScanTargetsTool(private val targets: IntegrationScanTargetService, users: UserRepository) :
    GuardedIntegrationTool(users, McpPermission.INTEGRATIONS_READ, INTEGRATION_READERS) {
    override val name = "list_scan_targets"
    override val description = "List web assets a recurring check should cover and how that check stands."
    override val operation = McpOperation.READ
    override val inputSchema = objectSchema(pageProperties + mapOf(
        "mode" to mapOf("type" to "string", "enum" to listOf("security", "security-extended", "visual", "pqc"),
            "default" to "pqc"),
        "state" to mapOf("type" to "string", "enum" to listOf("NEVER", "OK", "FAILING", "OVERDUE", "SKIPPED")),
        "awsIps" to mapOf("type" to "string", "enum" to listOf("include", "exclude", "only")),
        "includeUnscannable" to mapOf("type" to "boolean", "default" to false),
    ))
    override fun call(arguments: Map<String, Any>, auth: Authentication): Any {
        val (page, size) = page(arguments)
        return targets.targets(arguments["mode"] as? String ?: "pqc", arguments["state"] as? String, page, size, auth,
            arguments["awsIps"] as? String, arguments["includeUnscannable"] == true)
    }
}

/** Readiness totals of the PQC page. */
@Singleton
class GetPqcSummaryTool(private val reads: PqcReadService, users: UserRepository) :
    GuardedIntegrationTool(users, McpPermission.INTEGRATIONS_READ, INTEGRATION_READERS) {
    override val name = "get_pqc_summary"
    override val description = "Get asset-scoped post-quantum TLS readiness totals."
    override val operation = McpOperation.READ
    override val inputSchema = emptySchema
    override fun call(arguments: Map<String, Any>, auth: Authentication): Any = reads.summary(auth)
}

/** Per-endpoint rows of the PQC page. */
@Singleton
class ListPqcObservationsTool(private val reads: PqcReadService, users: UserRepository) :
    GuardedIntegrationTool(users, McpPermission.INTEGRATIONS_READ, INTEGRATION_READERS) {
    override val name = "list_pqc_observations"
    override val description = "List the latest post-quantum TLS observation per asset endpoint."
    override val operation = McpOperation.READ
    override val inputSchema = objectSchema(pageProperties + mapOf(
        "status" to mapOf("type" to "string", "enum" to listOf(
            "PQ_PREFERRED", "PQ_SUPPORTED", "CLASSICAL_ONLY", "NO_TLS13", "INCONCLUSIVE")),
        "search" to mapOf("type" to "string", "maxLength" to 200),
        "assetId" to positiveId,
    ))
    override fun call(arguments: Map<String, Any>, auth: Authentication): Any {
        val (page, size) = page(arguments)
        val filter = PqcObservationFilter(arguments["status"] as? String, arguments["search"] as? String,
            id(arguments, "assetId"))
        return reads.observations(page, size, filter, auth)
    }
}

/** Readiness over time from the status periods. */
@Singleton
class GetPqcTrendTool(private val reads: PqcReadService, users: UserRepository) :
    GuardedIntegrationTool(users, McpPermission.INTEGRATIONS_READ, INTEGRATION_READERS) {
    override val name = "get_pqc_trend"
    override val description = "Get assets by post-quantum readiness verdict per week, oldest week first."
    override val operation = McpOperation.READ
    override val inputSchema = objectSchema(mapOf(
        "weeks" to mapOf("type" to "integer", "minimum" to 1, "maximum" to 104, "default" to 12),
        "assetId" to positiveId,
    ))
    override fun call(arguments: Map<String, Any>, auth: Authentication): Any =
        reads.trend((arguments["weeks"] as? Number)?.toInt() ?: 12, id(arguments, "assetId"), auth)
}

/** Stored personal-data counts; tables and file locations are never stored. */
@Singleton
class ListPrivacySummariesTool(private val reads: IntegrationReadService, users: UserRepository) :
    GuardedIntegrationTool(users, McpPermission.INTEGRATIONS_READ, INTEGRATION_READERS) {
    override val name = "list_privacy_summaries"
    override val description = "List the latest personal-data summary per source repository: counts only."
    override val operation = McpOperation.READ
    override val inputSchema = objectSchema(pageProperties + mapOf(
        "category" to mapOf("type" to "string", "maxLength" to 50),
        "potential" to mapOf("type" to "boolean"),
        "assetId" to positiveId,
    ))
    override fun call(arguments: Map<String, Any>, auth: Authentication): Any {
        val (page, size) = page(arguments)
        val filter = PrivacySummaryFilter(arguments["category"] as? String, arguments["potential"] as? Boolean,
            id(arguments, "assetId"))
        return reads.privacySummaries(page, size, filter, auth)
    }
}

private val ADMIN_ONLY = listOf("ADMIN")

private val inventoryIds = mapOf("assetId" to positiveId, "githubRepositoryId" to positiveId)

private val scannerProperties = mapOf(
    "name" to mapOf("type" to "string", "maxLength" to 200),
    "source" to mapOf("type" to "string", "enum" to IntegrationRunValidator.SOURCES.sorted()),
    "serviceUserId" to positiveId,
    "staleAfterHours" to mapOf("type" to "integer", "minimum" to 1, "maximum" to 8760, "default" to 24),
    "enabled" to mapOf("type" to "boolean", "default" to true),
)

/** An update must repeat the stored source, which may be a retired one. */
private val scannerUpdateProperties = scannerProperties + ("source" to mapOf("type" to "string",
    "enum" to (IntegrationRunValidator.SOURCES + IntegrationRunValidator.RETIRED_SOURCES).sorted()))

private fun subjectRequest(arguments: Map<String, Any>) =
    IntegrationSubjectRequest(id(arguments, "assetId"), id(arguments, "githubRepositoryId"))

/** Preview of the inventory record a binding would use. */
@Singleton
class GetIntegrationBindingTargetTool(private val reads: IntegrationReadService, users: UserRepository) :
    GuardedIntegrationTool(users, McpPermission.INTEGRATIONS_WRITE, ADMIN_ONLY) {
    override val name = "get_integration_binding_target"
    override val description = "Look up the asset or GitHub repository a subject would be bound to. ADMIN only."
    override val operation = McpOperation.READ
    override val inputSchema: Map<String, Any> = mapOf("type" to "object", "properties" to inventoryIds)
    override fun call(arguments: Map<String, Any>, auth: Authentication): Any =
        reads.bindingTarget(subjectRequest(arguments), auth)
}

/** Shared parsing of the two scanner configuration tools. */
abstract class ScannerConfigurationTool(
    private val admin: IntegrationAdminService,
    private val mapper: ObjectMapper,
    users: UserRepository,
) : GuardedIntegrationTool(users, McpPermission.INTEGRATIONS_WRITE, ADMIN_ONLY) {
    override val operation = McpOperation.WRITE

    /** Creates when [scannerId] is null, otherwise replaces that scanner. */
    protected fun save(scannerId: Long?, arguments: Map<String, Any>, auth: Authentication): Any {
        val request = try {
            mapper.convertValue(arguments - "id", IntegrationScannerRequest::class.java)
        } catch (_: IllegalArgumentException) {
            invalid("Invalid scanner configuration")
        }
        return admin.saveScanner(scannerId, request, auth)
    }
}

/** Registers a scanner. */
@Singleton
class CreateIntegrationScannerTool(admin: IntegrationAdminService, mapper: ObjectMapper, users: UserRepository) :
    ScannerConfigurationTool(admin, mapper, users) {
    override val name = "create_integration_scanner"
    override val description = "Register an integration scanner. ADMIN only."
    override val inputSchema: Map<String, Any> = mapOf(
        "type" to "object", "required" to listOf("name", "source", "serviceUserId"), "properties" to scannerProperties)
    override fun call(arguments: Map<String, Any>, auth: Authentication): Any = save(null, arguments, auth)
}

/** Changes or disables a scanner. */
@Singleton
class UpdateIntegrationScannerTool(admin: IntegrationAdminService, mapper: ObjectMapper, users: UserRepository) :
    ScannerConfigurationTool(admin, mapper, users) {
    override val name = "update_integration_scanner"
    override val description = "Replace a scanner's configuration; the source cannot change. ADMIN only."
    override val inputSchema: Map<String, Any> = mapOf(
        "type" to "object", "required" to listOf("id", "name", "source", "serviceUserId"),
        "properties" to mapOf("id" to positiveId) + scannerUpdateProperties)
    override fun call(arguments: Map<String, Any>, auth: Authentication): Any =
        save(requiredId(arguments, "id"), arguments, auth)
}

/** Gives a registered scanner something to check. */
@Singleton
class BindIntegrationSubjectTool(
    private val admin: IntegrationAdminService,
    private val reads: IntegrationReadService,
    users: UserRepository,
) : GuardedIntegrationTool(users, McpPermission.INTEGRATIONS_WRITE, ADMIN_ONLY) {
    override val name = "bind_integration_subject"
    override val description = "Bind one asset or GitHub repository to a registered scanner. ADMIN only."
    override val operation = McpOperation.WRITE
    override val inputSchema: Map<String, Any> = mapOf(
        "type" to "object", "required" to listOf("scannerId"),
        "properties" to mapOf("scannerId" to positiveId) + inventoryIds)
    override fun call(arguments: Map<String, Any>, auth: Authentication): Any =
        reads.subject(admin.bind(requiredId(arguments, "scannerId"), subjectRequest(arguments), auth), auth)
}

/** MCP form of `POST /direct-runs`, with the same role gate. */
@Singleton
class SubmitDirectIntegrationRunTool(
    private val direct: IntegrationDirectRunService,
    private val health: IntegrationHealthNotifier,
    private val mapper: ObjectMapper,
    users: UserRepository,
) : GuardedIntegrationTool(users, McpPermission.INTEGRATIONS_WRITE, listOf("ADMIN", "VULN")) {
    override val name = "submit_direct_integration_run"
    override val description = "Submit one web or source check of a URL without registering a scanner. " +
        "ADMIN callers may create the asset."
    override val operation = McpOperation.WRITE
    override val inputSchema: Map<String, Any> = IntegrationToolSchema.directRun

    override fun call(arguments: Map<String, Any>, auth: Authentication): Any {
        val request = try {
            mapper.convertValue(arguments, DirectIntegrationRunRequest::class.java)
        } catch (_: IllegalArgumentException) {
            invalid("Invalid integration run")
        }
        return direct.submit(request, auth).also {
            health.completed(IntegrationRunAck(it.runId, it.scannerId, it.subjectId, it.status, it.accepted,
                it.resolved, it.replayed))
        }
    }
}

/** Sends mail, so the caller must say so with `confirm`. */
@Singleton
class SendIntegrationPrivacyNotificationTool(
    private val privacy: IntegrationPrivacyNotificationService,
    private val mapper: ObjectMapper,
    users: UserRepository,
) : GuardedIntegrationTool(users, McpPermission.INTEGRATIONS_WRITE) {
    override val name = "send_integration_privacy_notification"
    override val description = "Mail a source scanner's personal-data inventory to privacy contacts. " +
        "Sends mail; refused unless confirm is true."
    override val operation = McpOperation.WRITE
    override val inputSchema: Map<String, Any> = mapOf(
        "type" to "object",
        "required" to listOf("scannerId", "subjectId", "recipients", "inventory", "confirm"),
        "properties" to mapOf(
            "scannerId" to positiveId, "subjectId" to positiveId, "confirm" to mapOf("type" to "boolean"),
            "recipients" to mapOf("type" to "array", "items" to mapOf("type" to "string")),
            "revision" to mapOf("type" to "string"), "scanStatus" to mapOf("type" to "string"),
            "inventory" to mapOf("type" to "object", "required" to listOf("traces")),
            "locations" to mapOf("type" to "array", "items" to mapOf(
                "type" to "object", "required" to listOf("file", "rule", "category", "severity"))),
            "tables" to mapOf("type" to "array", "items" to mapOf("type" to "string")),
        ),
    )

    override fun call(arguments: Map<String, Any>, auth: Authentication): Any {
        if (arguments["confirm"] != true) invalid("This tool sends mail; repeat the call with confirm: true")
        val request = try {
            mapper.convertValue(arguments - "confirm", IntegrationPrivacyNotificationRequest::class.java)
        } catch (_: IllegalArgumentException) {
            invalid("Invalid privacy notification")
        }
        return privacy.send(request, auth)
    }
}

/** Owner mail; a dry run by default and never forced. */
@Singleton
class SendPqcOwnerNotificationsTool(private val mail: PqcOwnerMailService, users: UserRepository) :
    GuardedIntegrationTool(users, McpPermission.NOTIFICATIONS_SEND, ADMIN_ONLY) {
    override val name = "send_pqc_owner_notifications"
    override val description = "Mail owners their post-quantum readiness status. Dry run unless confirm is true. " +
        "ADMIN only."
    override val operation = McpOperation.WRITE
    override val inputSchema: Map<String, Any> = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "confirm" to mapOf("type" to "boolean", "default" to false),
            "onlyEmail" to mapOf("type" to "string", "maxLength" to 255),
        ),
    )

    override fun call(arguments: Map<String, Any>, auth: Authentication): Any = mail.send(
        PqcSendRequest(dryRun = arguments["confirm"] != true, onlyEmail = arguments["onlyEmail"] as? String),
        auth.name,
    )
}
