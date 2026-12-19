package com.secman.mcp.tools

import com.secman.domain.GithubImportTrigger
import com.secman.domain.McpPermission
import com.secman.dto.GithubImportRunDto
import com.secman.dto.mcp.McpExecutionContext
import com.secman.mcp.McpToolPermissions
import com.secman.service.GithubImportCoordinator
import com.secman.service.GithubImportCoordinator.Start
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** Guards, permissions and run reporting of the GitHub import MCP tools. */
class GithubImportMcpToolsTest {

    private val coordinator = mockk<GithubImportCoordinator>()

    private fun ctx(roles: Set<String>, delegated: Boolean = true) = mockk<McpExecutionContext>().also {
        every { it.hasDelegation() } returns delegated
        every { it.isAdmin } returns ("ADMIN" in roles)
        every { it.delegatedUserRoles } returns roles
        every { it.delegatedUserEmail } returns "user@corp.example"
    }

    private fun run(tool: McpTool, args: Map<String, Any>, context: McpExecutionContext) =
        runBlocking { tool.execute(args, context) }

    private fun dto(status: String = "SUCCESS") = GithubImportRunDto(
        7, "MCP", "user@corp.example", Instant.now(), Instant.now(), status, 5, 4, 1, 0, 9, false, emptyList()
    )

    private val tools get() = listOf(
        ImportGithubReposTool(coordinator), GetGithubImportRunTool(coordinator), ListGithubImportRunsTool(coordinator)
    )

    @Test
    fun `every tool needs delegation`() {
        tools.forEach {
            val result = run(it, emptyMap(), ctx(setOf("ADMIN"), delegated = false))
            assertThat((result as McpToolResult.Error).code).describedAs(it.name).isEqualTo("DELEGATION_REQUIRED")
        }
    }

    @Test
    fun `a plain user is refused by every tool and nothing starts`() {
        tools.forEach {
            val result = run(it, emptyMap(), ctx(setOf("USER")))
            assertThat((result as McpToolResult.Error).code).describedAs(it.name).isEqualTo("ADMIN_REQUIRED")
        }
        verify(exactly = 0) { coordinator.startAsync(any(), any()) }
    }

    @Test
    fun `reads accept SECCHAMPION but the import does not`() {
        every { coordinator.latestRun() } returns dto()
        every { coordinator.listRuns(any(), any()) } returns Page.of(listOf(dto()), Pageable.from(0, 20), 1L)
        val champion = ctx(setOf("SECCHAMPION"))

        assertThat(run(GetGithubImportRunTool(coordinator), emptyMap(), champion)).isInstanceOf(McpToolResult.Success::class.java)
        assertThat(run(ListGithubImportRunsTool(coordinator), emptyMap(), champion)).isInstanceOf(McpToolResult.Success::class.java)
        assertThat((run(ImportGithubReposTool(coordinator), emptyMap(), champion) as McpToolResult.Error).code).isEqualTo("ADMIN_REQUIRED")
    }

    @Test
    fun `import starts a run as the MCP trigger and returns it without waiting`() {
        every { coordinator.startAsync(GithubImportTrigger.MCP, "user@corp.example") } returns Start.Started(7)
        every { coordinator.getRun(7) } returns dto("RUNNING")

        val result = run(ImportGithubReposTool(coordinator), emptyMap(), ctx(setOf("VULN"))) as McpToolResult.Success

        val body = result.content as Map<*, *>
        assertThat(body["runId"]).isEqualTo(7L)
        assertThat(body["timedOut"]).isEqualTo(false)
    }

    @Test
    fun `import with wait returns the finished run`() {
        every { coordinator.startAsync(any(), any()) } returns Start.Started(7)
        every { coordinator.getRun(7) } returns dto("SUCCESS")

        val body = (run(ImportGithubReposTool(coordinator), mapOf("wait" to true), ctx(setOf("ADMIN"))) as McpToolResult.Success).content as Map<*, *>

        assertThat((body["run"] as GithubImportRunDto).status).isEqualTo("SUCCESS")
        assertThat(body["message"].toString()).contains("success")
    }

    @Test
    fun `import while another runs is IMPORT_RUNNING with the id`() {
        every { coordinator.startAsync(any(), any()) } returns Start.Busy(3)

        val error = run(ImportGithubReposTool(coordinator), emptyMap(), ctx(setOf("ADMIN"))) as McpToolResult.Error

        assertThat(error.code).isEqualTo("IMPORT_RUNNING")
        assertThat(error.details).containsEntry("runningRunId", 3L)
    }

    @Test
    fun `import without a connection is NO_GITHUB_CONFIG`() {
        every { coordinator.startAsync(any(), any()) } throws IllegalStateException("No enabled GitHub App connection")
        assertThat((run(ImportGithubReposTool(coordinator), emptyMap(), ctx(setOf("ADMIN"))) as McpToolResult.Error).code)
            .isEqualTo("NO_GITHUB_CONFIG")
    }

    @Test
    fun `get run reads by id or the latest and reports a missing run`() {
        every { coordinator.getRun(7) } returns dto()
        every { coordinator.getRun(99) } returns null
        every { coordinator.latestRun() } returns null
        val admin = ctx(setOf("ADMIN"))

        assertThat(run(GetGithubImportRunTool(coordinator), mapOf("runId" to 7), admin)).isInstanceOf(McpToolResult.Success::class.java)
        assertThat((run(GetGithubImportRunTool(coordinator), mapOf("runId" to 99), admin) as McpToolResult.Error).code).isEqualTo("NOT_FOUND")
        assertThat((run(GetGithubImportRunTool(coordinator), emptyMap(), admin) as McpToolResult.Error).code).isEqualTo("NOT_FOUND")
    }

    @Test
    fun `failures are generic`() {
        every { coordinator.listRuns(any(), any()) } throws RuntimeException("jdbc:mariadb://secret")
        val error = run(ListGithubImportRunsTool(coordinator), emptyMap(), ctx(setOf("ADMIN"))) as McpToolResult.Error
        assertThat(error.message).doesNotContain("jdbc")
    }

    @Test
    fun `permissions - import accepts either VULNERABILITIES_READ or INTEGRATIONS_WRITE, reads need VULNERABILITIES_READ`() {
        listOf(McpToolPermissions.LISTING, McpToolPermissions.CALLING).forEach { table ->
            assertThat(table["import_github_repos"]).isEqualTo(setOf(McpPermission.VULNERABILITIES_READ, McpPermission.INTEGRATIONS_WRITE))
            listOf("get_github_import_run", "list_github_import_runs").forEach {
                assertThat(table[it]).describedAs(it).isEqualTo(setOf(McpPermission.VULNERABILITIES_READ))
            }
            assertThat(McpToolPermissions.allows(table, "import_github_repos", setOf(McpPermission.INTEGRATIONS_WRITE))).isTrue()
            assertThat(McpToolPermissions.allows(table, "import_github_repos", setOf(McpPermission.VULNERABILITIES_READ))).isTrue()
            assertThat(McpToolPermissions.allows(table, "import_github_repos", setOf(McpPermission.INTEGRATIONS_READ))).isFalse()
        }
    }
}
