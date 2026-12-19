package com.secman.mcp.tools

import com.secman.domain.McpOperation
import com.secman.dto.mcp.McpExecutionContext
import com.secman.service.GithubOwnerEmailMappingService
import jakarta.inject.Singleton

private const val MAX_IMPORT_ROWS = 1000
private const val MAX_ERRORS_RETURNED = 50

private fun mappingGuard(context: McpExecutionContext, action: String): McpToolResult.Error? =
    requireDelegation(context) ?: requireAnyRole(
        context, "VULN",
        code = "ADMIN_REQUIRED",
        message = "ADMIN or VULN role required to $action"
    )

/**
 * Changes the email of one owner mapping. Mirrors `PUT /api/github/owner-email-mappings/{id}`
 * (ADMIN or VULN).
 */
@Singleton
class UpdateGithubOwnerEmailMappingTool(private val mappings: GithubOwnerEmailMappingService) : McpTool {
    override val name = "update_github_owner_email_mapping"
    override val description = "Change the default email of one GitHub owner mapping (ADMIN or VULN only, requires User Delegation)"
    override val operation = McpOperation.WRITE
    override val inputSchema = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "id" to mapOf("type" to "number", "description" to "Id of the mapping"),
            "email" to mapOf("type" to "string", "description" to "New default notification email")
        ),
        "required" to listOf("id", "email")
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        mappingGuard(context, "update a GitHub owner email mapping")?.let { return it }
        val id = (arguments["id"] as? Number)?.toLong()
            ?: return McpToolResult.error("VALIDATION_ERROR", "id is required and must be a number")
        val email = arguments["email"] as? String
        if (email.isNullOrBlank()) return McpToolResult.error("VALIDATION_ERROR", "email is required")
        return try {
            val mapping = mappings.update(id, email)
            McpToolResult.success(
                mapOf(
                    "id" to mapping.id,
                    "owner" to mapping.owner,
                    "email" to mapping.email,
                    "repoCount" to mappings.repoCountFor(mapping.owner)
                )
            )
        } catch (e: GithubOwnerEmailMappingService.NotFoundException) {
            McpToolResult.error("NOT_FOUND", e.message ?: "Mapping not found")
        } catch (e: GithubOwnerEmailMappingService.InvalidEmailException) {
            McpToolResult.error("VALIDATION_ERROR", e.message ?: "Invalid email address")
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to update the GitHub owner email mapping")
        }
    }
}

/**
 * Bulk create, the MCP form of the CSV upload (`POST /api/github/owner-email-mappings/upload-csv`):
 * existing owners are skipped, invalid rows are reported by number, nothing is overwritten.
 */
@Singleton
class ImportGithubOwnerEmailMappingsTool(private val mappings: GithubOwnerEmailMappingService) : McpTool {
    override val name = "import_github_owner_email_mappings"
    override val description = "Import GitHub owner email mappings: rows [{owner, email}], at most $MAX_IMPORT_ROWS; owners that already have a mapping are skipped and invalid rows are reported with their number (ADMIN or VULN only, requires User Delegation)"
    override val operation = McpOperation.WRITE
    override val inputSchema = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "rows" to mapOf(
                "type" to "array",
                "description" to "Rows to import",
                "items" to mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "owner" to mapOf("type" to "string", "description" to "GitHub owner login"),
                        "email" to mapOf("type" to "string", "description" to "Default notification email")
                    )
                )
            )
        ),
        "required" to listOf("rows")
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        mappingGuard(context, "import GitHub owner email mappings")?.let { return it }
        val rows = arguments["rows"] as? List<*>
            ?: return McpToolResult.error("VALIDATION_ERROR", "rows is required and must be an array")
        if (rows.isEmpty() || rows.size > MAX_IMPORT_ROWS) {
            return McpToolResult.error("VALIDATION_ERROR", "rows must hold between 1 and $MAX_IMPORT_ROWS entries")
        }
        val actor = context.delegatedUserEmail ?: "mcp"
        var imported = 0
        var skipped = 0
        val errors = mutableListOf<Map<String, Any>>()
        val seen = mutableSetOf<String>()
        rows.forEachIndexed { index, row ->
            val line = index + 1
            val outcome = importRow(row as? Map<*, *>, actor, seen)
            if (outcome == null) imported++ else {
                skipped++
                if (errors.size < MAX_ERRORS_RETURNED) errors.add(mapOf("row" to line, "reason" to outcome))
            }
        }
        return McpToolResult.success(mapOf("imported" to imported, "skipped" to skipped, "errors" to errors))
    }

    /** Returns null when the row was created, otherwise the reason it was skipped. */
    private fun importRow(row: Map<*, *>?, actor: String, seen: MutableSet<String>): String? {
        val owner = (row?.get("owner") as? String)?.trim()
        val email = (row?.get("email") as? String)?.trim()
        if (owner.isNullOrBlank()) return "owner is required"
        if (email.isNullOrBlank()) return "email is required"
        if (!seen.add(owner.lowercase())) return "Duplicate owner within the rows"
        return try {
            mappings.create(owner, email, actor)
            null
        } catch (e: GithubOwnerEmailMappingService.DuplicateOwnerException) {
            "A mapping for this owner already exists"
        } catch (e: GithubOwnerEmailMappingService.InvalidEmailException) {
            "Invalid email address"
        } catch (e: Exception) {
            "Could not be imported"
        }
    }
}
