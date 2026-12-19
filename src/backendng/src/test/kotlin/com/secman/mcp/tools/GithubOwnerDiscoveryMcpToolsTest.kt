package com.secman.mcp.tools

import com.secman.domain.McpPermission
import com.secman.dto.mcp.McpExecutionContext
import com.secman.mcp.McpToolPermissions
import com.secman.service.GithubIdentityImportResult
import com.secman.service.GithubIdentityLinkDto
import com.secman.service.GithubIdentityLinkService
import com.secman.service.GithubOwnerDiscoveryService
import com.secman.service.GithubRepoContactDto
import com.secman.service.GithubRepoContactService
import com.secman.service.GithubRepoRecipientService
import com.secman.service.OwnerDiscoveryRequest
import com.secman.service.OwnerDiscoveryResult
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** Guards, permissions and argument handling of the owner-resolution MCP tools. */
class GithubOwnerDiscoveryMcpToolsTest {

    private val READ_TOOLS = listOf("list_github_repo_contacts", "list_github_identity_links")
    private val WRITE_TOOLS = listOf(
        "run_github_owner_discovery", "confirm_github_repo_contact", "reject_github_repo_contact",
        "set_github_repo_owner_email", "create_github_identity_link", "delete_github_identity_link", "import_github_identity_links"
    )

    private val discovery = mockk<GithubOwnerDiscoveryService>()
    private val contacts = mockk<GithubRepoContactService>()
    private val identities = mockk<GithubIdentityLinkService>()
    private val recipients = mockk<GithubRepoRecipientService>()

    private fun ctx(roles: Set<String>, delegated: Boolean = true) = mockk<McpExecutionContext>().also {
        every { it.hasDelegation() } returns delegated
        every { it.isAdmin } returns ("ADMIN" in roles)
        every { it.delegatedUserRoles } returns roles
        every { it.delegatedUserEmail } returns "user@corp.example"
    }

    private fun run(tool: McpTool, args: Map<String, Any>, context: McpExecutionContext) = runBlocking { tool.execute(args, context) }

    private val all: List<McpTool> get() = listOf(
        RunGithubOwnerDiscoveryTool(discovery), ListGithubRepoContactsTool(contacts), ConfirmGithubRepoContactTool(contacts),
        RejectGithubRepoContactTool(contacts), SetGithubRepoOwnerEmailTool(recipients), ListGithubIdentityLinksTool(identities),
        CreateGithubIdentityLinkTool(identities), DeleteGithubIdentityLinkTool(identities), ImportGithubIdentityLinksTool(identities)
    )

    private fun contactDto() = GithubRepoContactDto(5, 1, "a@corp.example", "", "CODEOWNERS", "HIGH", "codeowners.catch_all", null, "CONFIRMED", "user@corp.example", Instant.now(), Instant.now(), Instant.now(), true)

    @Test
    fun `every tool needs delegation and an anonymous caller is refused`() {
        all.forEach {
            val result = run(it, emptyMap(), ctx(setOf("ADMIN"), delegated = false))
            assertThat((result as McpToolResult.Error).code).describedAs(it.name).isEqualTo("DELEGATION_REQUIRED")
        }
    }

    @Test
    fun `a plain user is refused by every tool and nothing runs`() {
        all.forEach {
            val result = run(it, mapOf("repositoryId" to 1, "contactId" to 1, "id" to 1, "rows" to emptyList<Any>()), ctx(setOf("USER")))
            assertThat((result as McpToolResult.Error).code).describedAs(it.name).isEqualTo("ADMIN_REQUIRED")
        }
        verify(exactly = 0) { discovery.discover(any()) }
    }

    @Test
    fun `roles match the REST endpoints`() {
        every { contacts.list(1) } returns listOf(contactDto())
        every { contacts.decide(1, 5, true, any()) } returns contactDto()
        every { identities.list(any(), any()) } returns Page.of(emptyList(), Pageable.from(0, 50), 0L)

        val champion = ctx(setOf("SECCHAMPION"))
        assertThat(run(ListGithubRepoContactsTool(contacts), mapOf("repositoryId" to 1), champion)).isInstanceOf(McpToolResult.Success::class.java)
        assertThat(run(ConfirmGithubRepoContactTool(contacts), mapOf("repositoryId" to 1, "contactId" to 5), champion)).isInstanceOf(McpToolResult.Success::class.java)
        assertThat((run(RunGithubOwnerDiscoveryTool(discovery), emptyMap(), champion) as McpToolResult.Error).code).isEqualTo("ADMIN_REQUIRED")
        assertThat((run(SetGithubRepoOwnerEmailTool(recipients), mapOf("repositoryId" to 1), champion) as McpToolResult.Error).code).isEqualTo("ADMIN_REQUIRED")
        assertThat((run(ListGithubIdentityLinksTool(identities), emptyMap(), ctx(setOf("VULN"))) as McpToolResult.Error).code).isEqualTo("ADMIN_REQUIRED")
        assertThat(run(ListGithubIdentityLinksTool(identities), emptyMap(), ctx(setOf("ADMIN")))).isInstanceOf(McpToolResult.Success::class.java)
    }

    @Test
    fun `run discovery passes the dry run flag, the ids and the delegated actor and bounds the limit`() {
        val request = slot<OwnerDiscoveryRequest>()
        every { discovery.discover(capture(request)) } returns OwnerDiscoveryResult("DRY_RUN", true, 0, 0, 0, 0, 0, false, 0, emptyList(), emptyList())

        run(RunGithubOwnerDiscoveryTool(discovery), mapOf("dryRun" to true, "repositoryIds" to listOf(3, 4), "limit" to 99999), ctx(setOf("VULN")))

        assertThat(request.captured).isEqualTo(OwnerDiscoveryRequest(true, listOf(3L, 4L), "user@corp.example", 1000))
    }

    @Test
    fun `run discovery validates ids and maps conflicts and an unavailable setup`() {
        val tool = RunGithubOwnerDiscoveryTool(discovery)
        assertThat((run(tool, mapOf("repositoryIds" to emptyList<Int>()), ctx(setOf("ADMIN"))) as McpToolResult.Error).code).isEqualTo("VALIDATION_ERROR")
        assertThat((run(tool, mapOf("repositoryIds" to listOf(0)), ctx(setOf("ADMIN"))) as McpToolResult.Error).code).isEqualTo("VALIDATION_ERROR")
        every { discovery.discover(any()) } throws GithubOwnerDiscoveryService.AlreadyRunningException()
        assertThat((run(tool, emptyMap(), ctx(setOf("ADMIN"))) as McpToolResult.Error).code).isEqualTo("CONFLICT")
        every { discovery.discover(any()) } throws IllegalStateException("No enabled GitHub App connection")
        assertThat((run(tool, emptyMap(), ctx(setOf("ADMIN"))) as McpToolResult.Error).code).isEqualTo("VALIDATION_ERROR")
    }

    @Test
    fun `reject and confirm report not found and need both ids`() {
        every { contacts.decide(1, 9, false, any()) } returns null
        assertThat((run(RejectGithubRepoContactTool(contacts), mapOf("repositoryId" to 1, "contactId" to 9), ctx(setOf("VULN"))) as McpToolResult.Error).code).isEqualTo("NOT_FOUND")
        assertThat((run(ConfirmGithubRepoContactTool(contacts), mapOf("repositoryId" to 1), ctx(setOf("VULN"))) as McpToolResult.Error).code).isEqualTo("VALIDATION_ERROR")
    }

    @Test
    fun `set owner email maps an invalid address to a validation error and clears with null`() {
        every { recipients.setManualOwner(1, "bad", any()) } throws IllegalArgumentException("Invalid email address")
        val repo = com.secman.domain.GithubRepository(id = 1, githubRepoId = 1, name = "r", owner = "o", fullName = "o/r")
        every { recipients.setManualOwner(1, null, "user@corp.example") } returns repo
        every { recipients.storedRecipients(repo) } returns emptyList()

        val tool = SetGithubRepoOwnerEmailTool(recipients)
        assertThat((run(tool, mapOf("repositoryId" to 1, "ownerEmail" to "bad"), ctx(setOf("VULN"))) as McpToolResult.Error).code).isEqualTo("VALIDATION_ERROR")
        assertThat(run(tool, mapOf("repositoryId" to 1), ctx(setOf("VULN")))).isInstanceOf(McpToolResult.Success::class.java)
    }

    @Test
    fun `identity link tools create, delete and import through the service`() {
        val dto = GithubIdentityLinkDto(1, "github.com", "jdoe", null, "j@corp.example", null, "MANUAL", "user@corp.example", Instant.now())
        every { identities.createManual("github.com", "jdoe", "j@corp.example", "user@corp.example") } returns dto
        every { identities.delete(4, "user@corp.example") } returns Unit
        every { identities.delete(5, any()) } throws GithubIdentityLinkService.NotFoundException(5)
        every { identities.importRows(any(), "user@corp.example") } returns GithubIdentityImportResult(1, 0, 0, emptyList())
        val admin = ctx(setOf("ADMIN"))

        assertThat(run(CreateGithubIdentityLinkTool(identities), mapOf("instance" to "github.com", "login" to "jdoe", "email" to "j@corp.example"), admin)).isInstanceOf(McpToolResult.Success::class.java)
        assertThat(run(DeleteGithubIdentityLinkTool(identities), mapOf("id" to 4), admin)).isInstanceOf(McpToolResult.Success::class.java)
        assertThat((run(DeleteGithubIdentityLinkTool(identities), mapOf("id" to 5), admin) as McpToolResult.Error).code).isEqualTo("NOT_FOUND")
        val rows = listOf(mapOf("instance" to "github.com", "login" to "jdoe", "email" to "j@corp.example"))
        assertThat(run(ImportGithubIdentityLinksTool(identities), mapOf("rows" to rows), admin)).isInstanceOf(McpToolResult.Success::class.java)
        assertThat((run(ImportGithubIdentityLinksTool(identities), mapOf("rows" to "x"), admin) as McpToolResult.Error).code).isEqualTo("VALIDATION_ERROR")
    }

    @Test
    fun `permissions are listed and callable with read and write separated`() {
        READ_TOOLS.forEach {
            assertThat(McpToolPermissions.LISTING[it]).describedAs("LISTING $it").containsExactly(McpPermission.VULNERABILITIES_READ)
            assertThat(McpToolPermissions.CALLING[it]).describedAs("CALLING $it").containsExactly(McpPermission.VULNERABILITIES_READ)
        }
        WRITE_TOOLS.forEach {
            assertThat(McpToolPermissions.LISTING[it]).describedAs("LISTING $it").containsExactly(McpPermission.INTEGRATIONS_WRITE)
            assertThat(McpToolPermissions.CALLING[it]).describedAs("CALLING $it").containsExactly(McpPermission.INTEGRATIONS_WRITE)
        }
        assertThat(all.map { it.name }).containsExactlyInAnyOrderElementsOf(READ_TOOLS + WRITE_TOOLS)
    }
}
