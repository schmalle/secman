package com.secman.mcp.tools

import com.secman.domain.McpPermission
import com.secman.dto.DependabotCollectorDto
import com.secman.dto.DependabotSnapshotAck
import com.secman.dto.mcp.McpExecutionContext
import com.secman.mcp.McpToolPermissions
import com.secman.service.GithubCollectorService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** Guards, permission tables and secret-freedom of the two collector MCP tools. */
class GithubCollectorMcpToolsTest {

    private val service = mockk<GithubCollectorService>()
    private val submit = SubmitGithubDependabotSnapshotTool(service, mockk())
    private val list = ListGithubCollectorsTool(service)

    private fun ctx(roles: Set<String>, delegated: Boolean = true, permissions: Set<McpPermission> = setOf(McpPermission.INTEGRATIONS_WRITE, McpPermission.INTEGRATIONS_READ)) =
        mockk<McpExecutionContext>().also {
            every { it.hasDelegation() } returns delegated
            every { it.isAdmin } returns ("ADMIN" in roles)
            every { it.delegatedUserRoles } returns roles
            every { it.hasPermission(any()) } answers { firstArg<McpPermission>() in permissions }
        }

    private fun run(tool: McpTool, args: Map<String, Any>, context: McpExecutionContext) = runBlocking { tool.execute(args, context) }

    @Test
    fun `both tools need delegation`() {
        listOf<McpTool>(submit, list).forEach {
            assertThat((run(it, emptyMap(), ctx(setOf("ADMIN"), delegated = false)) as McpToolResult.Error).code).isEqualTo("DELEGATION_REQUIRED")
        }
    }

    @Test
    fun `the submit tool is ADMIN only on the delegated user's own roles and never reaches the service for anyone else`() {
        listOf("USER", "VULN", "SECCHAMPION").forEach { role ->
            assertThat((run(submit, emptyMap(), ctx(setOf(role))) as McpToolResult.Error).code).describedAs(role).isEqualTo("ADMIN_REQUIRED")
        }
        verify(exactly = 0) { service.parse(any<Map<String, Any>>()) }
    }

    @Test
    fun `the submit tool also needs the write permission of the key`() {
        val result = run(submit, emptyMap(), ctx(setOf("ADMIN"), permissions = setOf(McpPermission.INTEGRATIONS_READ)))

        assertThat((result as McpToolResult.Error).code).isEqualTo("FORBIDDEN")
    }

    @Test
    fun `the list tool is ADMIN only and returns the collectors without evidence`() {
        listOf("USER", "VULN", "SECCHAMPION").forEach { role ->
            assertThat((run(list, emptyMap(), ctx(setOf(role))) as McpToolResult.Error).code).describedAs(role).isEqualTo("ADMIN_REQUIRED")
        }
        every { service.collectors() } returns listOf(DependabotCollectorDto(12, "ghe", "ghe.corp.example.com", true, 7, Instant.EPOCH, Instant.EPOCH, 99, "SUCCESS", 2, 2))

        val body = (run(list, emptyMap(), ctx(setOf("ADMIN"))) as McpToolResult.Success).content as Map<*, *>

        assertThat((body["collectors"] as List<*>)).hasSize(1)
        assertThat(body.toString()).contains("ghe.corp.example.com").doesNotContain("@")
    }

    @Test
    fun `the permission tables list and gate both tools`() {
        assertThat(McpToolPermissions.LISTING["submit_github_dependabot_snapshot"]).containsExactly(McpPermission.INTEGRATIONS_WRITE)
        assertThat(McpToolPermissions.CALLING["submit_github_dependabot_snapshot"]).containsExactly(McpPermission.INTEGRATIONS_WRITE)
        assertThat(McpToolPermissions.LISTING["list_github_collectors"]).containsExactly(McpPermission.INTEGRATIONS_READ)
        assertThat(McpToolPermissions.CALLING["list_github_collectors"]).containsExactly(McpPermission.INTEGRATIONS_READ)
        assertThat(submit.name).isEqualTo("submit_github_dependabot_snapshot")
        assertThat(list.name).isEqualTo("list_github_collectors")
    }

    @Test
    fun `the submit schema requires the contract's top-level fields`() {
        @Suppress("UNCHECKED_CAST")
        val required = submit.inputSchema["required"] as List<String>
        assertThat(required).containsExactlyInAnyOrder("schemaVersion", "scannerId", "instance", "collectedAt", "complete", "repositories")
        assertThat(DependabotSnapshotAck(12, Instant.EPOCH, 1, 0, 0, 5).failed).isZero()
    }
}
