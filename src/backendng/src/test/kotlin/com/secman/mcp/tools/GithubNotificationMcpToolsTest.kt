package com.secman.mcp.tools

import com.secman.domain.McpPermission
import com.secman.dto.mcp.McpExecutionContext
import com.secman.mcp.McpToolPermissions
import com.secman.service.GithubAlertExceptionView
import com.secman.service.GithubNotificationLogPage
import com.secman.service.GithubNotificationService
import com.secman.service.GithubRepoAlertExceptionService
import com.secman.service.NotificationRequest
import com.secman.service.NotificationResult
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** Guards, confirmation, argument mapping and API-key permissions of the notification MCP tools. */
class GithubNotificationMcpToolsTest {

    private val notifications = mockk<GithubNotificationService>()
    private val exceptions = mockk<GithubRepoAlertExceptionService>()

    private fun ctx(roles: Set<String>, delegated: Boolean = true) = mockk<McpExecutionContext>().also {
        every { it.hasDelegation() } returns delegated
        every { it.isAdmin } returns ("ADMIN" in roles)
        every { it.delegatedUserRoles } returns roles
        every { it.delegatedUserEmail } returns "user@corp.example"
    }

    private fun run(tool: McpTool, args: Map<String, Any>, context: McpExecutionContext) = runBlocking { tool.execute(args, context) }

    private val result = NotificationResult("SUCCESS", "digest", false, "s", "2026-W51", "high", 0, 0, 0, 0, 0, 0, 0, 0, false, emptyList(), emptyList(), emptyList(), emptyList(), emptyMap(), emptyList())
    private val all: List<McpTool> get() = listOf(
        PreviewGithubRepoNotificationsTool(notifications), SendGithubRepoNotificationsTool(notifications), ListGithubRepoNotificationsTool(notifications),
        ListGithubRepoAlertExceptionsTool(exceptions), CreateGithubRepoAlertExceptionTool(exceptions), DeleteGithubRepoAlertExceptionTool(exceptions)
    )

    @Test
    fun `every tool needs delegation and refuses a plain user`() {
        all.forEach {
            assertThat((run(it, emptyMap(), ctx(setOf("ADMIN"), delegated = false)) as McpToolResult.Error).code).describedAs(it.name).isEqualTo("DELEGATION_REQUIRED")
            assertThat((run(it, mapOf("policy" to "digest", "confirm" to true, "id" to 1, "repositoryId" to 1, "reason" to "x"), ctx(setOf("USER"))) as McpToolResult.Error).code)
                .describedAs(it.name).isEqualTo("ADMIN_REQUIRED")
        }
    }

    @Test
    fun `roles match the REST endpoints`() {
        every { notifications.preview(any(), any()) } returns result
        every { notifications.send(any(), any()) } returns result
        every { notifications.list(any(), any(), any(), any()) } returns GithubNotificationLogPage(emptyList(), 0, 0, 50)
        every { exceptions.list(any(), any(), any()) } returns emptyList()
        every { exceptions.create(any(), any(), any(), any()) } returns GithubAlertExceptionView(1, 1, "o/r", "why", null, true, "u", Instant.now())

        val vuln = ctx(setOf("VULN"))
        assertThat(run(PreviewGithubRepoNotificationsTool(notifications), mapOf("policy" to "digest"), vuln)).isInstanceOf(McpToolResult.Success::class.java)
        assertThat(run(ListGithubRepoNotificationsTool(notifications), emptyMap(), vuln)).isInstanceOf(McpToolResult.Success::class.java)
        assertThat(run(CreateGithubRepoAlertExceptionTool(exceptions), mapOf("repositoryId" to 1, "reason" to "why"), vuln)).isInstanceOf(McpToolResult.Success::class.java)
        assertThat((run(SendGithubRepoNotificationsTool(notifications), mapOf("policy" to "digest", "confirm" to true), vuln) as McpToolResult.Error).code).isEqualTo("ADMIN_REQUIRED")

        val champion = ctx(setOf("SECCHAMPION"))
        assertThat(run(SendGithubRepoNotificationsTool(notifications), mapOf("policy" to "digest", "confirm" to true), champion)).isInstanceOf(McpToolResult.Success::class.java)
        assertThat(run(ListGithubRepoAlertExceptionsTool(exceptions), emptyMap(), champion)).isInstanceOf(McpToolResult.Success::class.java)
        assertThat((run(CreateGithubRepoAlertExceptionTool(exceptions), mapOf("repositoryId" to 1, "reason" to "why"), champion) as McpToolResult.Error).code).isEqualTo("ADMIN_REQUIRED")
        assertThat((run(DeleteGithubRepoAlertExceptionTool(exceptions), mapOf("id" to 1), champion) as McpToolResult.Error).code).isEqualTo("ADMIN_REQUIRED")
    }

    @Test
    fun `the send needs confirm true and nothing is sent without it`() {
        val tool = SendGithubRepoNotificationsTool(notifications)
        listOf(emptyMap(), mapOf("confirm" to false), mapOf("confirm" to "true")).forEach {
            val error = run(tool, mapOf("policy" to "digest") + it, ctx(setOf("ADMIN"))) as McpToolResult.Error
            assertThat(error.code).isEqualTo("CONFIRMATION_REQUIRED")
        }
        verify(exactly = 0) { notifications.send(any(), any()) }
    }

    @Test
    fun `arguments reach the service with the delegated actor, and only the send carries retryFailed and force`() {
        val request = slot<NotificationRequest>()
        every { notifications.send(capture(request), "user@corp.example") } returns result
        every { notifications.preview(capture(request), "user@corp.example") } returns result
        val args = mapOf("policy" to "new-critical", "minSeverity" to "medium", "allowedDomains" to listOf("corp.example"), "onlyRepositoryId" to 4, "retryFailed" to true, "force" to true)

        run(SendGithubRepoNotificationsTool(notifications), args + ("confirm" to true), ctx(setOf("ADMIN")))
        assertThat(request.captured).isEqualTo(NotificationRequest("new-critical", "medium", listOf("corp.example"), 4, retryFailed = true, force = true))

        run(PreviewGithubRepoNotificationsTool(notifications), args, ctx(setOf("ADMIN")))
        assertThat(request.captured).isEqualTo(NotificationRequest("new-critical", "medium", listOf("corp.example"), 4))
    }

    @Test
    fun `an invalid request becomes a validation error and a missing repository or exception a not found`() {
        every { notifications.preview(any(), any()) } throws IllegalArgumentException("policy must be digest, non-decrease or new-critical")
        assertThat((run(PreviewGithubRepoNotificationsTool(notifications), mapOf("policy" to "x"), ctx(setOf("ADMIN"))) as McpToolResult.Error).code).isEqualTo("VALIDATION_ERROR")

        every { exceptions.create(9, any(), any(), any()) } returns null
        assertThat((run(CreateGithubRepoAlertExceptionTool(exceptions), mapOf("repositoryId" to 9, "reason" to "x"), ctx(setOf("ADMIN"))) as McpToolResult.Error).code).isEqualTo("NOT_FOUND")
        assertThat((run(CreateGithubRepoAlertExceptionTool(exceptions), mapOf("repositoryId" to 9, "reason" to "x", "expirationDate" to "tomorrow"), ctx(setOf("ADMIN"))) as McpToolResult.Error).code).isEqualTo("VALIDATION_ERROR")
        every { exceptions.delete(3, any()) } returns false
        assertThat((run(DeleteGithubRepoAlertExceptionTool(exceptions), mapOf("id" to 3), ctx(setOf("ADMIN"))) as McpToolResult.Error).code).isEqualTo("NOT_FOUND")
    }

    @Test
    fun `listing and calling permissions agree and follow the design`() {
        val reads = listOf("preview_github_repo_notifications", "list_github_repo_notifications", "list_github_repo_alert_exceptions")
        val writes = listOf("create_github_repo_alert_exception", "delete_github_repo_alert_exception")
        reads.forEach {
            assertThat(McpToolPermissions.LISTING[it]).describedAs(it).containsExactly(McpPermission.VULNERABILITIES_READ)
            assertThat(McpToolPermissions.CALLING[it]).describedAs(it).containsExactly(McpPermission.VULNERABILITIES_READ)
        }
        writes.forEach {
            assertThat(McpToolPermissions.LISTING[it]).describedAs(it).containsExactly(McpPermission.INTEGRATIONS_WRITE)
            assertThat(McpToolPermissions.CALLING[it]).describedAs(it).containsExactly(McpPermission.INTEGRATIONS_WRITE)
        }
        listOf("send_github_repo_notifications", "send_github_repo_alerts").forEach {
            assertThat(McpToolPermissions.LISTING[it]).describedAs(it).containsExactly(McpPermission.NOTIFICATIONS_SEND)
            assertThat(McpToolPermissions.CALLING[it]).describedAs(it).containsExactly(McpPermission.NOTIFICATIONS_SEND)
        }
    }

    @Test
    fun `send_github_repo_alerts takes allowedDomains and rejects a malformed one`() {
        val alerts = mockk<com.secman.service.GithubRepoAlertService>()
        val tool = SendGithubRepoAlertsTool(alerts)
        assertThat(tool.inputSchema.toString()).contains("allowedDomains")
        val error = run(tool, mapOf("allowedDomains" to listOf("not a domain")), ctx(setOf("ADMIN"))) as McpToolResult.Error
        assertThat(error.code).isEqualTo("INVALID_ARGUMENT")
    }
}
