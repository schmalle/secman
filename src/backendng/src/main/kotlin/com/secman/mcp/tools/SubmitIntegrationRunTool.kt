package com.secman.mcp.tools

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.McpOperation
import com.secman.domain.McpPermission
import com.secman.dto.IntegrationRunRequest
import com.secman.dto.mcp.McpExecutionContext
import com.secman.repository.UserRepository
import com.secman.service.IntegrationDirectRunService
import com.secman.service.IntegrationScanService
import com.secman.service.IntegrationHealthNotifier
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton

@Singleton
class SubmitIntegrationRunTool(
    private val service: IntegrationScanService,
    private val mapper: ObjectMapper,
    private val users: UserRepository,
    private val health: IntegrationHealthNotifier
) : McpTool {
    override val name = "submit_integration_run"
    override val description = "Submit one atomic terminal snapshot for a registered subject assigned to the delegated service user."
    override val operation = McpOperation.WRITE
    override val inputSchema: Map<String, Any> = IntegrationToolSchema.run

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        requireDelegation(context)?.let { return it }
        if (!context.hasPermission(McpPermission.INTEGRATIONS_WRITE)) return McpToolResult.error("FORBIDDEN", "Integration write permission required")
        val user = users.findById(context.delegatedUserId!!).orElse(null)
            ?: return McpToolResult.error("FORBIDDEN", "Delegated user unavailable")
        val body = try { mapper.convertValue(arguments, IntegrationRunRequest::class.java) }
        catch (_: IllegalArgumentException) { return McpToolResult.error("VALIDATION_ERROR", "Invalid integration run") }
        return try {
            val auth = Authentication.build(user.username, user.roles.map { it.name },
                mapOf("userId" to user.id!!, "email" to user.email))
            McpToolResult.success(service.submit(body, auth).also(health::completed))
        } catch (e: HttpStatusException) {
            McpToolResult.error(e.status.name, e.message ?: "Integration submission rejected")
        }
    }
}

internal object IntegrationToolSchema {
    private fun text() = mapOf("type" to listOf("string", "null"))
    private fun flag() = mapOf("type" to listOf("boolean", "null"))
    private fun number() = mapOf("type" to listOf("integer", "null"))
    private val string = mapOf("type" to "string")
    private val dateTime = mapOf("type" to "string", "format" to "date-time")

    private val attachment = mapOf(
        "type" to "object", "required" to listOf("fileName", "contentType", "base64"),
        "properties" to listOf("fileName", "contentType", "base64").associateWith { string }
    )

    private val inventory = mapOf("type" to "object", "properties" to mapOf(
        "completeCoverage" to mapOf("type" to "boolean"),
        "exposure" to mapOf("type" to listOf("object", "null"), "properties" to mapOf(
            "configuredUrl" to text(), "effectiveUrl" to text(),
            "reachability" to mapOf("type" to "string", "enum" to listOf("REACHABLE", "UNREACHABLE", "UNKNOWN")),
            "httpStatus" to number(), "redirectCount" to mapOf("type" to "integer"), "vantagePoint" to text()
        )),
        "components" to mapOf("type" to "array", "maxItems" to 500, "items" to mapOf(
            "type" to "object", "properties" to (
                listOf("componentKey", "category", "name", "version", "evidenceType", "evidence", "sourceUrl")
                    .associateWith { text() } + mapOf("confidence" to mapOf("type" to "number"))
            )
        ))
    ))

    private val finding = mapOf(
        "type" to "object", "required" to listOf("externalId", "severity", "title"),
        "properties" to (listOf("externalId", "title", "description", "recommendation", "evidence", "filePath",
            "lineRange", "url", "engine", "model", "commitSha", "issueUrl", "fixPrUrl", "ruleId", "cwe", "owasp")
            .associateWith { text() } + mapOf(
            "severity" to mapOf("type" to "string", "enum" to listOf("CRITICAL", "HIGH", "MEDIUM", "LOW", "INFO")),
            "confidence" to mapOf("type" to listOf("number", "null"), "minimum" to 0, "maximum" to 1),
            "legacyIds" to mapOf("type" to "array", "items" to string),
            "validation" to text(), "suppressed" to flag(),
            "detectedBy" to mapOf("type" to "array", "maxItems" to 10, "items" to string),
            "attachments" to mapOf("type" to "array", "maxItems" to 10, "items" to attachment)
        ))
    )

    private val pqc = mapOf(
        "type" to "object", "required" to listOf("endpoint", "status"),
        "properties" to listOf("endpoint", "status", "ip", "pqGroup", "preferredGroup", "reason", "certificateKey",
            "certificateSignature").associateWith { text() } +
            listOf("tls13", "draftKyber", "certificateQuantumVulnerable").associateWith { flag() }
    )

    private val diagnostics = mapOf("type" to "object", "properties" to mapOf(
        "errors" to mapOf("type" to "array", "maxItems" to 50, "items" to string),
        "engines" to mapOf("type" to "array", "maxItems" to 20, "items" to mapOf(
            "type" to "object", "required" to listOf("engine", "status"),
            "properties" to mapOf("engine" to string, "status" to string, "files" to number())
        )),
        "coverage" to mapOf("type" to "object", "additionalProperties" to mapOf("type" to "integer", "minimum" to 0)),
        "browser" to mapOf("type" to "object", "required" to listOf("status"), "properties" to mapOf(
            "status" to string, "redirectHost" to text(),
            "hops" to mapOf("type" to "array", "maxItems" to 20, "items" to string)
        )),
        "truncatedFindings" to number(), "truncatedComponents" to number()
    ))

    private val personalData = mapOf(
        "type" to "object", "required" to listOf("potentialProcessing", "traces", "tableCount"),
        "properties" to mapOf(
            "potentialProcessing" to mapOf("type" to "boolean"), "traces" to mapOf("type" to "integer"),
            "tableCount" to mapOf("type" to "integer"),
            "categories" to mapOf("type" to "object", "additionalProperties" to mapOf("type" to "integer")),
            "specialCategories" to flag(), "lifecycleEvidence" to flag(), "dataInRepository" to flag(),
            "revision" to text()
        )
    )

    /** Fields of a run that both submit tools accept. */
    private val common: Map<String, Any> = mapOf(
        "runKey" to string, "status" to mapOf("type" to "string", "enum" to listOf("SUCCESS", "PARTIAL", "FAILED", "SKIPPED")),
        "completeCoverage" to mapOf("type" to "boolean"), "startedAt" to dateTime, "completedAt" to dateTime,
        "metadataJson" to mapOf("type" to "string", "maxLength" to 16000), "inventory" to inventory,
        "findings" to mapOf("type" to "array", "maxItems" to 500, "items" to finding),
        "pqc" to pqc, "diagnostics" to diagnostics, "personalData" to personalData,
        "screenshots" to mapOf("type" to "array", "maxItems" to 5, "items" to attachment)
    )
    private val commonRequired = listOf("runKey", "status", "completeCoverage", "startedAt", "completedAt")

    val run: Map<String, Any> = mapOf(
        "type" to "object",
        "required" to listOf("scannerId", "subjectId") + commonRequired,
        "properties" to mapOf("scannerId" to mapOf("type" to "integer"), "subjectId" to mapOf("type" to "integer")) + common
    )

    val directRun: Map<String, Any> = mapOf(
        "type" to "object",
        "required" to listOf("mode", "targetUrl") + commonRequired,
        "properties" to mapOf(
            "mode" to mapOf("type" to "string", "enum" to IntegrationDirectRunService.MODES.keys.toList()),
            "targetUrl" to mapOf("type" to "string", "maxLength" to 2048), "awsAccountNumber" to text(),
            "owner" to text(), "assetId" to number()
        ) + common
    )
}
