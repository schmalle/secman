package com.secman.mcp.tools

import com.secman.domain.McpOperation
import com.secman.domain.McpPermission
import com.secman.dto.AwsPublicIpFilter
import com.secman.dto.mcp.McpExecutionContext
import com.secman.repository.UserRepository
import com.secman.service.awsip.AwsPublicIpImportService
import com.secman.service.awsip.AwsPublicIpReadService
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton

private const val MAX_CSV_CHARS = 1_000_000

private fun invalid(message: String): Nothing = throw HttpStatusException(HttpStatus.BAD_REQUEST, message)

/** The AWS public IP import over MCP; a preview unless `confirm` is true. */
@Singleton
class ImportAwsPublicIpsTool(private val imports: AwsPublicIpImportService, private val users: UserRepository) : McpTool {
    override val name = "import_aws_public_ips"
    override val description = "Import the AWS public IP file (Timestamp;Account ID;Elastic IP;Account Owner). " +
        "Returns a preview unless confirm is true."
    override val operation = McpOperation.WRITE
    override val inputSchema = mapOf("type" to "object", "required" to listOf("csv"), "properties" to mapOf(
        "csv" to mapOf("type" to "string", "maxLength" to MAX_CSV_CHARS, "description" to "File content"),
        "confirm" to mapOf("type" to "boolean", "default" to false),
        "allowMassRetire" to mapOf("type" to "boolean", "default" to false),
    ))

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        requireDelegation(context)?.let { return it }
        if (!context.hasPermission(McpPermission.ASSETS_WRITE))
            return McpToolResult.error("FORBIDDEN", "ASSETS_WRITE permission required")
        requireAnyUserRole(context, "ADMIN", message = "Insufficient role to use this tool")?.let { return it }
        typeError(arguments, inputSchema)?.let { return it }
        return integrationRead(users, context) { run(arguments, it) }
    }

    private fun run(arguments: Map<String, Any>, auth: Authentication): Any {
        val csv = (arguments["csv"] as? String)?.takeIf { it.isNotBlank() } ?: invalid("csv is required")
        if (csv.length > MAX_CSV_CHARS) invalid("csv is too long")
        return imports.import(csv.toByteArray(), arguments["confirm"] != true, arguments["allowMassRetire"] == true, auth)
    }
}

/** The register rows of `GET /api/aws-public-ips`. */
@Singleton
class ListAwsPublicIpsTool(private val reads: AwsPublicIpReadService, private val users: UserRepository) : McpTool {
    override val name = "list_aws_public_ips"
    override val description = "List the registered AWS public IP addresses in the caller's asset scope."
    override val operation = McpOperation.READ
    override val inputSchema = mapOf("type" to "object", "required" to emptyList<String>(), "properties" to mapOf(
        "page" to mapOf("type" to "integer", "minimum" to 0, "default" to 0),
        "size" to mapOf("type" to "integer", "minimum" to 1, "maximum" to 100, "default" to 50),
        "state" to mapOf("type" to "string", "enum" to listOf("ACTIVE", "RETIRED", "ALL"), "default" to "ACTIVE"),
        "accountId" to mapOf("type" to "string"),
        "scannable" to mapOf("type" to "boolean"),
        "search" to mapOf("type" to "string", "maxLength" to 200),
    ))

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        requireDelegation(context)?.let { return it }
        if (!context.hasPermission(McpPermission.ASSETS_READ))
            return McpToolResult.error("FORBIDDEN", "ASSETS_READ permission required")
        requireAnyUserRole(context, "ADMIN", "VULN", "SECCHAMPION", message = "Insufficient role to use this tool")
            ?.let { return it }
        typeError(arguments, inputSchema)?.let { return it }
        return integrationRead(users, context) { list(arguments, it) }
    }

    private fun list(arguments: Map<String, Any>, auth: Authentication): Any {
        val filter = AwsPublicIpFilter(arguments["state"] as? String, arguments["accountId"] as? String,
            arguments["scannable"] as? Boolean, arguments["search"] as? String)
        return reads.list((arguments["page"] as? Number)?.toInt() ?: 0, (arguments["size"] as? Number)?.toInt() ?: 50,
            filter, auth)
    }
}
