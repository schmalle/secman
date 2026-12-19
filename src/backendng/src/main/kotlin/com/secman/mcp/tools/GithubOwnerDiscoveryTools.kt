package com.secman.mcp.tools

import com.secman.domain.McpOperation
import com.secman.dto.mcp.McpExecutionContext
import com.secman.service.GithubIdentityLinkService
import com.secman.service.GithubIdentityRow
import com.secman.service.GithubOwnerDiscoveryService
import com.secman.service.GithubRepoContactService
import com.secman.service.GithubRepoRecipientService
import com.secman.service.OwnerDiscoveryRequest
import io.micronaut.data.model.Pageable
import jakarta.inject.Singleton

/*
 * MCP mirror of the owner-resolution REST endpoints (design 7.2). Roles equal the REST roles and every
 * tool needs User Delegation; reads are API-key permission VULNERABILITIES_READ, writes INTEGRATIONS_WRITE
 * (McpToolPermissions). The actor in every audit line is the delegated user.
 */

private fun contactReviewGuard(context: McpExecutionContext, action: String): McpToolResult.Error? =
    requireDelegation(context) ?: requireAnyRole(
        context, "VULN", "SECCHAMPION", code = "ADMIN_REQUIRED",
        message = "ADMIN, VULN, or SECCHAMPION role required to $action GitHub repository contacts"
    )

private fun vulnWriteGuard(context: McpExecutionContext, action: String): McpToolResult.Error? =
    requireDelegation(context) ?: requireAnyRole(
        context, "VULN", code = "ADMIN_REQUIRED", message = "ADMIN or VULN role required to $action"
    )

private fun adminGuard(context: McpExecutionContext, action: String): McpToolResult.Error? =
    requireDelegation(context) ?: requireAnyRole(context, code = "ADMIN_REQUIRED", message = "ADMIN role required to $action")

private fun actorOf(context: McpExecutionContext): String = context.delegatedUserEmail ?: "mcp"

private fun longArg(arguments: Map<String, Any>, key: String): Long? = (arguments[key] as? Number)?.toLong()

private fun schema(properties: Map<String, Any>, required: List<String> = emptyList()) =
    mapOf("type" to "object", "properties" to properties, "required" to required)

private val REPOSITORY_ID = mapOf("type" to "number", "description" to "Repository id (secman id, not GitHub's)")

/** Owner discovery for due repositories or a given set, optionally as a dry run. */
@Singleton
class RunGithubOwnerDiscoveryTool(private val discovery: GithubOwnerDiscoveryService) : McpTool {
    override val name = "run_github_owner_discovery"
    override val description = "Resolve the owners of GitHub repositories from the custom property, CODEOWNERS, repository admins, verified committers and mappings; dryRun previews without writing. At most `limit` due repositories (default 200) or the given repositoryIds (at most 200) (ADMIN or VULN, requires User Delegation)"
    override val operation = McpOperation.WRITE
    override val inputSchema = schema(
        mapOf(
            "dryRun" to mapOf("type" to "boolean", "description" to "Resolve and report without writing (default false)"),
            "repositoryIds" to mapOf("type" to "array", "items" to mapOf("type" to "number"), "description" to "Only these repositories (secman ids)"),
            "limit" to mapOf("type" to "number", "description" to "Repositories per call, 1-1000 (default 200)")
        )
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        vulnWriteGuard(context, "run GitHub owner discovery")?.let { return it }
        val ids = (arguments["repositoryIds"] as? List<*>)?.map { (it as? Number)?.toLong() ?: return McpToolResult.error("VALIDATION_ERROR", "repositoryIds must be numbers") }
        if (ids != null && (ids.isEmpty() || ids.size > 200 || ids.any { it <= 0 })) {
            return McpToolResult.error("VALIDATION_ERROR", "repositoryIds must hold 1 to 200 positive ids")
        }
        val limit = ((arguments["limit"] as? Number)?.toInt() ?: 200).coerceIn(1, 1000)
        return try {
            McpToolResult.success(discovery.discover(OwnerDiscoveryRequest(arguments["dryRun"] as? Boolean ?: false, ids, actorOf(context), limit)))
        } catch (e: GithubOwnerDiscoveryService.AlreadyRunningException) {
            McpToolResult.error("CONFLICT", "An owner discovery is already running")
        } catch (e: IllegalStateException) {
            McpToolResult.error("VALIDATION_ERROR", e.message ?: "Owner discovery is not available")
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Owner discovery failed")
        }
    }
}

/** The candidates of one repository with evidence and review state. */
@Singleton
class ListGithubRepoContactsTool(private val contacts: GithubRepoContactService) : McpTool {
    override val name = "list_github_repo_contacts"
    override val description = "List the candidate owners of a GitHub repository with source, confidence, evidence and review status (ADMIN, VULN or SECCHAMPION, requires User Delegation)"
    override val operation = McpOperation.READ
    override val inputSchema = schema(mapOf("repositoryId" to REPOSITORY_ID), listOf("repositoryId"))

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        contactReviewGuard(context, "read")?.let { return it }
        val id = longArg(arguments, "repositoryId") ?: return McpToolResult.error("VALIDATION_ERROR", "repositoryId is required and must be a number")
        return try {
            contacts.list(id)?.let { McpToolResult.success(mapOf("contacts" to it, "count" to it.size)) }
                ?: McpToolResult.error("NOT_FOUND", "Repository not found")
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to list the repository contacts")
        }
    }
}

/** Shared body of confirm and reject. */
private fun decideContact(contacts: GithubRepoContactService, arguments: Map<String, Any>, context: McpExecutionContext, confirm: Boolean): McpToolResult {
    val repositoryId = longArg(arguments, "repositoryId")
    val contactId = longArg(arguments, "contactId")
    if (repositoryId == null || contactId == null) return McpToolResult.error("VALIDATION_ERROR", "repositoryId and contactId are required numbers")
    return try {
        contacts.decide(repositoryId, contactId, confirm, actorOf(context))?.let { McpToolResult.success(it) }
            ?: McpToolResult.error("NOT_FOUND", "Contact not found")
    } catch (e: Exception) {
        McpToolResult.error("EXECUTION_ERROR", "Failed to record the decision")
    }
}

private val CONTACT_SCHEMA = schema(
    mapOf("repositoryId" to REPOSITORY_ID, "contactId" to mapOf("type" to "number", "description" to "Contact id from list_github_repo_contacts")),
    listOf("repositoryId", "contactId")
)

/** Confirm a candidate: it becomes AUTHORITATIVE and is kept across rediscovery. */
@Singleton
class ConfirmGithubRepoContactTool(private val contacts: GithubRepoContactService) : McpTool {
    override val name = "confirm_github_repo_contact"
    override val description = "Confirm a candidate owner of a GitHub repository; it then counts as authoritative (ADMIN, VULN or SECCHAMPION, requires User Delegation)"
    override val operation = McpOperation.WRITE
    override val inputSchema = CONTACT_SCHEMA

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        contactReviewGuard(context, "confirm")?.let { return it }
        return decideContact(contacts, arguments, context, confirm = true)
    }
}

/** Reject a candidate: it is kept as a rejection and never suggested again. */
@Singleton
class RejectGithubRepoContactTool(private val contacts: GithubRepoContactService) : McpTool {
    override val name = "reject_github_repo_contact"
    override val description = "Reject a candidate owner of a GitHub repository; the rejection survives rediscovery (ADMIN, VULN or SECCHAMPION, requires User Delegation)"
    override val operation = McpOperation.WRITE
    override val inputSchema = CONTACT_SCHEMA

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        contactReviewGuard(context, "reject")?.let { return it }
        return decideContact(contacts, arguments, context, confirm = false)
    }
}

/** The manual owner override (`owner_email`); null clears it. */
@Singleton
class SetGithubRepoOwnerEmailTool(private val recipients: GithubRepoRecipientService) : McpTool {
    override val name = "set_github_repo_owner_email"
    override val description = "Set or clear the manual owner e-mail of a GitHub repository (authoritative; overrides inferred contacts). ownerEmail null or empty clears it (ADMIN or VULN, requires User Delegation)"
    override val operation = McpOperation.WRITE
    override val inputSchema = schema(
        mapOf("repositoryId" to REPOSITORY_ID, "ownerEmail" to mapOf("type" to listOf("string", "null"), "description" to "Owner address, or null to clear")),
        listOf("repositoryId")
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        vulnWriteGuard(context, "set a GitHub repository owner e-mail")?.let { return it }
        val id = longArg(arguments, "repositoryId") ?: return McpToolResult.error("VALIDATION_ERROR", "repositoryId is required and must be a number")
        return try {
            val saved = recipients.setManualOwner(id, arguments["ownerEmail"] as? String, actorOf(context))
                ?: return McpToolResult.error("NOT_FOUND", "Repository not found")
            McpToolResult.success(mapOf("id" to saved.id, "ownerEmail" to saved.ownerEmail, "recipients" to recipients.storedRecipients(saved)))
        } catch (e: IllegalArgumentException) {
            McpToolResult.error("VALIDATION_ERROR", "Invalid email address")
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to set the owner e-mail")
        }
    }
}

/** Paged identity links. */
@Singleton
class ListGithubIdentityLinksTool(private val identities: GithubIdentityLinkService) : McpTool {
    override val name = "list_github_identity_links"
    override val description = "List GitHub login to e-mail identity links (sources OAUTH, MANUAL, SCIM, SIGNED_COMMIT), optionally filtered by login or e-mail text (ADMIN, requires User Delegation)"
    override val operation = McpOperation.READ
    override val inputSchema = schema(
        mapOf(
            "search" to mapOf("type" to "string", "description" to "Part of a login or e-mail"),
            "page" to mapOf("type" to "number", "description" to "Zero-based page (default 0)"),
            "size" to mapOf("type" to "number", "description" to "Page size, 1-200 (default 50)")
        )
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        adminGuard(context, "read GitHub identity links")?.let { return it }
        val page = (arguments["page"] as? Number)?.toInt()?.coerceAtLeast(0) ?: 0
        val size = ((arguments["size"] as? Number)?.toInt() ?: 50).coerceIn(1, 200)
        return try {
            val result = identities.list(arguments["search"] as? String, Pageable.from(page, size))
            McpToolResult.success(mapOf("links" to result.content, "page" to result.pageNumber, "size" to result.size, "totalElements" to result.totalSize, "totalPages" to result.totalPages))
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to list the identity links")
        }
    }
}

private val LINK_PROPERTIES = mapOf(
    "instance" to mapOf("type" to "string", "description" to "GitHub web host, e.g. github.com or ghe.corp.example"),
    "login" to mapOf("type" to "string", "description" to "GitHub login"),
    "email" to mapOf("type" to "string", "description" to "Verified corporate address of that account")
)

/** One manual identity link. */
@Singleton
class CreateGithubIdentityLinkTool(private val identities: GithubIdentityLinkService) : McpTool {
    override val name = "create_github_identity_link"
    override val description = "Create or update the manual link from a GitHub login to a verified e-mail; the address must be in the trusted domains when configured (ADMIN, requires User Delegation)"
    override val operation = McpOperation.WRITE
    override val inputSchema = schema(LINK_PROPERTIES, listOf("instance", "login", "email"))

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        adminGuard(context, "create a GitHub identity link")?.let { return it }
        return try {
            McpToolResult.success(identities.createManual(arguments["instance"] as? String ?: "", arguments["login"] as? String ?: "", arguments["email"] as? String ?: "", actorOf(context)))
        } catch (e: GithubIdentityLinkService.InvalidIdentityException) {
            McpToolResult.error("VALIDATION_ERROR", e.message ?: "Invalid identity link")
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to create the identity link")
        }
    }
}

/** Removes a link by id. */
@Singleton
class DeleteGithubIdentityLinkTool(private val identities: GithubIdentityLinkService) : McpTool {
    override val name = "delete_github_identity_link"
    override val description = "Delete a GitHub identity link by id (ADMIN, requires User Delegation)"
    override val operation = McpOperation.WRITE
    override val inputSchema = schema(mapOf("id" to mapOf("type" to "number", "description" to "Identity link id")), listOf("id"))

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        adminGuard(context, "delete a GitHub identity link")?.let { return it }
        val id = longArg(arguments, "id") ?: return McpToolResult.error("VALIDATION_ERROR", "id is required and must be a number")
        return try {
            identities.delete(id, actorOf(context))
            McpToolResult.success(mapOf("deleted" to id))
        } catch (e: GithubIdentityLinkService.NotFoundException) {
            McpToolResult.error("NOT_FOUND", "Identity link not found")
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to delete the identity link")
        }
    }
}

/** Bulk manual links, the MCP form of the CSV upload. */
@Singleton
class ImportGithubIdentityLinksTool(private val identities: GithubIdentityLinkService) : McpTool {
    override val name = "import_github_identity_links"
    override val description = "Import manual GitHub identity links: rows [{instance, login, email}], at most 1000; invalid rows are reported with their number (ADMIN, requires User Delegation)"
    override val operation = McpOperation.WRITE
    override val inputSchema = schema(
        mapOf("rows" to mapOf("type" to "array", "items" to mapOf("type" to "object", "properties" to LINK_PROPERTIES), "description" to "Rows to import")),
        listOf("rows")
    )

    override suspend fun execute(arguments: Map<String, Any>, context: McpExecutionContext): McpToolResult {
        adminGuard(context, "import GitHub identity links")?.let { return it }
        val rows = (arguments["rows"] as? List<*>)?.map { row ->
            val m = row as? Map<*, *> ?: return McpToolResult.error("VALIDATION_ERROR", "every row must be an object")
            GithubIdentityRow(m["instance"] as? String, m["login"] as? String, m["email"] as? String)
        } ?: return McpToolResult.error("VALIDATION_ERROR", "rows is required and must be an array")
        return try {
            McpToolResult.success(identities.importRows(rows, actorOf(context)))
        } catch (e: GithubIdentityLinkService.InvalidIdentityException) {
            McpToolResult.error("VALIDATION_ERROR", e.message ?: "Invalid import")
        } catch (e: Exception) {
            McpToolResult.error("EXECUTION_ERROR", "Failed to import the identity links")
        }
    }
}
