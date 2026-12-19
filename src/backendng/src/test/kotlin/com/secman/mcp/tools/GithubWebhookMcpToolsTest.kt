package com.secman.mcp.tools

import com.secman.domain.GithubAppConfig
import com.secman.domain.GithubWebhookDelivery
import com.secman.domain.McpPermission
import com.secman.dto.mcp.McpExecutionContext
import com.secman.mcp.McpToolPermissions
import com.secman.repository.GithubWebhookDeliveryRepository
import com.secman.service.GithubConnectionService
import com.secman.service.GithubWebhookService
import com.secman.service.GithubWebhookSettings
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** Guards, permissions and secret-freedom of the GitHub webhook MCP tools. */
class GithubWebhookMcpToolsTest {

    private val secret = "fake-${java.util.UUID.randomUUID()}"
    private val deliveries = mockk<GithubWebhookDeliveryRepository>()
    private val connections = mockk<GithubConnectionService>()
    private val service = GithubWebhookService(mockk(), deliveries, connections, GithubWebhookSettings(true, 1024 * 1024, 1000, 50, 7), com.fasterxml.jackson.databind.ObjectMapper())
    private val tools = listOf(ListGithubWebhookDeliveriesTool(service), GetGithubWebhookStatusTool(service))

    private fun ctx(roles: Set<String>, delegated: Boolean = true) = mockk<McpExecutionContext>().also {
        every { it.hasDelegation() } returns delegated
        every { it.isAdmin } returns ("ADMIN" in roles)
        every { it.delegatedUserRoles } returns roles
    }

    private fun run(tool: McpTool, args: Map<String, Any>, context: McpExecutionContext) = runBlocking { tool.execute(args, context) }

    private fun row() = GithubWebhookDelivery(
        id = 3, deliveryId = "d-1", connectionId = 1, event = "dependabot_alert", action = "created",
        receivedAt = Instant.now(), status = "DONE", routing = "REFRESH_REPO", repoGithubId = 7, installationId = 9
    )

    @Test
    fun `both tools need delegation and the ADMIN role, other roles are refused`() {
        tools.forEach {
            assertThat((run(it, emptyMap(), ctx(setOf("ADMIN"), delegated = false)) as McpToolResult.Error).code).isEqualTo("DELEGATION_REQUIRED")
            listOf("USER", "VULN", "SECCHAMPION").forEach { role ->
                assertThat((run(it, emptyMap(), ctx(setOf(role))) as McpToolResult.Error).code).describedAs("$role ${it.name}").isEqualTo("ADMIN_REQUIRED")
            }
        }
    }

    @Test
    fun `an admin lists deliveries without any secret or payload`() {
        every { deliveries.findAllOrderByIdDesc(any<Pageable>()) } returns Page.of(listOf(row()), Pageable.from(0, 20), 1L)

        val result = run(ListGithubWebhookDeliveriesTool(service), mapOf("page" to 0, "size" to 20), ctx(setOf("ADMIN"))) as McpToolResult.Success

        val body = result.content as Map<*, *>
        assertThat(body["totalElements"]).isEqualTo(1L)
        assertThat((body["deliveries"] as List<*>)).hasSize(1)
        assertThat(body.toString()).doesNotContain(secret).doesNotContain("payload")
    }

    @Test
    fun `the status reports a configured secret as a boolean and never returns it`() {
        // The connection service hands out the masked copy, exactly as in production.
        val stored = GithubAppConfig(id = 1, appId = "1", privateKeyPem = "pem", webhookSecret = secret).toSafeResponse()
        every { connections.list() } returns listOf(stored)
        every { connections.get(1) } returns stored
        every { deliveries.findFirstByConnectionIdOrderByIdDesc(1) } returns row()
        every { deliveries.countByStatus("QUEUED") } returns 2

        val all = (run(GetGithubWebhookStatusTool(service), emptyMap(), ctx(setOf("ADMIN"))) as McpToolResult.Success).content
        val one = (run(GetGithubWebhookStatusTool(service), mapOf("connectionId" to 1), ctx(setOf("ADMIN"))) as McpToolResult.Success).content

        listOf(all, one).forEach {
            val text = it.toString()
            assertThat(text).contains("secretConfigured=true").contains("/api/public/github/webhooks/1").contains("webhooksEnabled=true")
            assertThat(text).doesNotContain(secret).doesNotContain(GithubAppConfig.WEBHOOK_SECRET_MASK)
        }
    }

    @Test
    fun `an unknown connection is NOT_FOUND`() {
        every { connections.get(99) } throws GithubConnectionService.ConnectionNotFoundException(99)
        val error = run(GetGithubWebhookStatusTool(service), mapOf("connectionId" to 99), ctx(setOf("ADMIN"))) as McpToolResult.Error
        assertThat(error.code).isEqualTo("NOT_FOUND")
    }

    @Test
    fun `both tools are in the LISTING and CALLING tables with INTEGRATIONS_READ`() {
        tools.forEach {
            assertThat(McpToolPermissions.LISTING[it.name]).describedAs("LISTING ${it.name}").isEqualTo(setOf(McpPermission.INTEGRATIONS_READ))
            assertThat(McpToolPermissions.CALLING[it.name]).describedAs("CALLING ${it.name}").isEqualTo(setOf(McpPermission.INTEGRATIONS_READ))
        }
    }

    @Test
    fun `the tool schemas offer no secret field and are read operations`() {
        tools.forEach {
            assertThat(it.operation).isEqualTo(com.secman.domain.McpOperation.READ)
            assertThat(it.inputSchema.toString().lowercase()).doesNotContain("secret")
        }
    }
}
