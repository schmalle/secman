package com.secman.mcp.tools

import com.secman.domain.GithubAppConfig
import com.secman.domain.McpPermission
import com.secman.dto.mcp.McpExecutionContext
import com.secman.mcp.McpToolPermissions
import com.secman.service.GithubConnectionService
import com.secman.service.GithubRepositoryDto
import com.secman.service.GithubRepositoryFilter
import com.secman.service.GithubRepositoryQueryService
import com.secman.service.GithubSummaryDto
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** Guards, permissions and secret hygiene of the GitHub connection and repository MCP tools. */
class GithubMcpToolsTest {

    private val connections = mockk<GithubConnectionService>()
    private val queries = mockk<GithubRepositoryQueryService>()

    private val secretConfig = GithubAppConfig(
        id = 5, appId = "12345", privateKeyPem = "-----BEGIN PRIVATE KEY-----fake-key-material-----END PRIVATE KEY-----",
        webhookSecret = "whsec-fake-value", displayName = "Corp", instanceHost = "ghe.corp.example",
        apiBaseUrl = "https://ghe.corp.example/api/v3", allowedOrganizations = "acme"
    )

    private fun ctx(roles: Set<String>, delegated: Boolean = true) = mockk<McpExecutionContext>().also {
        every { it.hasDelegation() } returns delegated
        every { it.isAdmin } returns ("ADMIN" in roles)
        every { it.delegatedUserRoles } returns roles
        every { it.delegatedUserEmail } returns "user@corp.example"
    }

    private val admin = ctx(setOf("ADMIN"))

    private fun run(tool: McpTool, args: Map<String, Any>, context: McpExecutionContext) =
        runBlocking { tool.execute(args, context) }

    private fun connectionTools(): List<Pair<McpTool, Map<String, Any>>> = listOf(
        ListGithubConnectionsTool(connections) to emptyMap(),
        GetGithubConnectionTool(connections) to mapOf("id" to 5),
        UpdateGithubConnectionTool(connections) to mapOf("id" to 5, "displayName" to "x"),
        DeleteGithubConnectionTool(connections) to mapOf("id" to 5, "confirm" to true),
        SetGithubConnectionEnabledTool(connections) to mapOf("id" to 5, "enabled" to true),
        TestGithubConnectionTool(connections) to mapOf("id" to 5)
    )

    private fun repoTools(): List<Pair<McpTool, Map<String, Any>>> = listOf(
        ListGithubRepositoriesTool(queries) to emptyMap(),
        GetGithubRepositoryTool(queries) to mapOf("id" to 1),
        ListGithubRepoAlertsTool(queries) to mapOf("repositoryId" to 1),
        GetGithubSummaryTool(queries) to emptyMap()
    )

    private fun stubConnectionService() {
        every { connections.list() } returns listOf(secretConfig.toSafeResponse())
        every { connections.get(5) } returns secretConfig.toSafeResponse()
        every { connections.update(5, any(), any()) } returns secretConfig.toSafeResponse()
        every { connections.delete(5, any()) } returns Unit
        every { connections.setEnabled(5, any(), any()) } returns secretConfig.toSafeResponse()
        every { connections.test(5, any()) } returns GithubConnectionService.TestResult(true, "OK")
    }

    // ---------------- guards ----------------

    @Test
    fun `every connection tool requires user delegation`() {
        connectionTools().forEach { (tool, args) ->
            val result = run(tool, args, ctx(setOf("ADMIN"), delegated = false))
            assertThat((result as McpToolResult.Error).code).describedAs(tool.name).isEqualTo("DELEGATION_REQUIRED")
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["USER", "VULN", "SECCHAMPION", "RISK"])
    fun `connection tools are ADMIN only like the REST controller`(role: String) {
        connectionTools().forEach { (tool, args) ->
            val result = run(tool, args, ctx(setOf(role)))
            assertThat((result as McpToolResult.Error).code).describedAs(tool.name).isEqualTo("ADMIN_REQUIRED")
        }
        verify(exactly = 0) { connections.update(any(), any(), any()) }
        verify(exactly = 0) { connections.delete(any(), any()) }
    }

    @Test
    fun `an admin passes every connection tool guard`() {
        stubConnectionService()
        connectionTools().forEach { (tool, args) ->
            assertThat(run(tool, args, admin)).describedAs(tool.name).isInstanceOf(McpToolResult.Success::class.java)
        }
    }

    @Test
    fun `every repository tool requires user delegation`() {
        repoTools().forEach { (tool, args) ->
            val result = run(tool, args, ctx(setOf("ADMIN"), delegated = false))
            assertThat((result as McpToolResult.Error).code).describedAs(tool.name).isEqualTo("DELEGATION_REQUIRED")
        }
    }

    @Test
    fun `repository tools admit ADMIN, VULN and SECCHAMPION and refuse everyone else`() {
        every { queries.get(1) } returns null
        every { queries.alertsOf(1, any()) } returns emptyList()
        every { queries.summary() } returns GithubSummaryDto(0, 0, 0, 0, 0, 0, 0, emptyList())
        every { queries.search(any(), any()) } returns Page.of(emptyList<GithubRepositoryDto>(), Pageable.from(0, 50), 0)
        repoTools().forEach { (tool, args) ->
            listOf(setOf("ADMIN"), setOf("VULN"), setOf("SECCHAMPION")).forEach {
                val result = run(tool, args, ctx(it))
                assertThat(result).describedAs("${tool.name} $it").satisfiesAnyOf(
                    { r -> assertThat(r).isInstanceOf(McpToolResult.Success::class.java) },
                    { r -> assertThat((r as McpToolResult.Error).code).isEqualTo("NOT_FOUND") }
                )
            }
            listOf(setOf("USER"), setOf("REQ"), setOf("CYBERDEF")).forEach {
                val result = run(tool, args, ctx(it))
                assertThat((result as McpToolResult.Error).code).describedAs("${tool.name} $it").isEqualTo("ADMIN_REQUIRED")
            }
        }
    }

    // ---------------- secrets ----------------

    @Test
    fun `no connection tool returns a key or secret value`() {
        stubConnectionService()
        connectionTools().forEach { (tool, args) ->
            val text = (run(tool, args, admin) as McpToolResult.Success).content.toString()
            assertThat(text).describedAs(tool.name).doesNotContain("BEGIN PRIVATE KEY").doesNotContain("fake-key-material")
                .doesNotContain("whsec-fake-value")
        }
        val view = connectionView(secretConfig)
        assertThat(view).containsEntry("privateKeyConfigured", true).containsEntry("webhookSecretConfigured", true)
        assertThat(view.keys).doesNotContain("privateKeyPem", "webhookSecret")
    }

    @ParameterizedTest
    @ValueSource(strings = ["privateKey", "privateKeyPem", "private_key_pem", "webhookSecret", "webhook_secret", "secret", "token"])
    fun `update_github_connection refuses secret arguments instead of ignoring them`(field: String) {
        val result = run(UpdateGithubConnectionTool(connections), mapOf("id" to 5, field to "value"), admin)

        assertThat((result as McpToolResult.Error).code).isEqualTo("VALIDATION_ERROR")
        assertThat(result.message).contains("admin UI")
        verify(exactly = 0) { connections.update(any(), any(), any()) }
    }

    @Test
    fun `update_github_connection refuses unknown arguments such as the App ID`() {
        val result = run(UpdateGithubConnectionTool(connections), mapOf("id" to 5, "appId" to "9"), admin)

        assertThat((result as McpToolResult.Error).message).contains("Unsupported").contains("appId")
        verify(exactly = 0) { connections.update(any(), any(), any()) }
    }

    @Test
    fun `update_github_connection passes only non-secret fields to the service`() {
        stubConnectionService()
        val captured = slot<GithubConnectionService.ConnectionUpdate>()
        every { connections.update(5, capture(captured), "user@corp.example") } returns secretConfig.toSafeResponse()

        run(
            UpdateGithubConnectionTool(connections),
            mapOf("id" to 5, "displayName" to "Renamed", "allowedOrganizations" to "acme", "ownerDiscoveryEnabled" to false),
            admin
        )

        with(captured.captured) {
            assertThat(displayName).isEqualTo("Renamed")
            assertThat(allowedOrganizations).isEqualTo("acme")
            assertThat(ownerDiscoveryEnabled).isFalse()
            assertThat(privateKeyPem).isNull()
            assertThat(webhookSecret).isNull()
            assertThat(appId).isNull()
        }
    }

    @Test
    fun `delete_github_connection needs confirm true`() {
        stubConnectionService()
        val tool = DeleteGithubConnectionTool(connections)

        assertThat((run(tool, mapOf("id" to 5), admin) as McpToolResult.Error).code).isEqualTo("CONFIRMATION_REQUIRED")
        assertThat((run(tool, mapOf("id" to 5, "confirm" to false), admin) as McpToolResult.Error).code).isEqualTo("CONFIRMATION_REQUIRED")
        assertThat((run(tool, mapOf("id" to 5, "confirm" to "true"), admin) as McpToolResult.Error).code).isEqualTo("CONFIRMATION_REQUIRED")
        verify(exactly = 0) { connections.delete(any(), any()) }

        assertThat(run(tool, mapOf("id" to 5, "confirm" to true), admin)).isInstanceOf(McpToolResult.Success::class.java)
        verify(exactly = 1) { connections.delete(5, "user@corp.example") }
    }

    @Test
    fun `service failures map to NOT_FOUND and VALIDATION_ERROR without leaking details`() {
        every { connections.get(9) } throws GithubConnectionService.ConnectionNotFoundException(9)
        every { connections.update(9, any(), any()) } throws GithubConnectionService.InvalidConnectionException("API host not allowed")
        every { connections.test(9, any()) } throws IllegalStateException("jdbc:mariadb://internal-host/secret")

        assertThat((run(GetGithubConnectionTool(connections), mapOf("id" to 9), admin) as McpToolResult.Error).code).isEqualTo("NOT_FOUND")
        assertThat((run(UpdateGithubConnectionTool(connections), mapOf("id" to 9, "apiBaseUrl" to "https://x"), admin) as McpToolResult.Error).code)
            .isEqualTo("VALIDATION_ERROR")
        val failure = run(TestGithubConnectionTool(connections), mapOf("id" to 9), admin) as McpToolResult.Error
        assertThat(failure.code).isEqualTo("EXECUTION_ERROR")
        assertThat(failure.message).doesNotContain("jdbc")
    }

    // ---------------- repository tool behaviour ----------------

    @Test
    fun `list_github_repositories maps arguments to the shared filter and caps the page size`() {
        val filter = slot<GithubRepositoryFilter>()
        val pageable = slot<Pageable>()
        every { queries.search(capture(filter), capture(pageable)) } returns
            Page.of(emptyList<GithubRepositoryDto>(), Pageable.from(0, 200), 0)

        run(
            ListGithubRepositoriesTool(queries),
            mapOf("instance" to "ghe.corp.example", "unowned" to true, "minSeverity" to "high", "q" to "pay", "size" to 5000, "status" to "OK"),
            ctx(setOf("VULN"))
        )

        assertThat(filter.captured).isEqualTo(
            GithubRepositoryFilter(instance = "ghe.corp.example", status = "OK", unowned = true, minSeverity = "high", search = "pay")
        )
        assertThat(pageable.captured.size).isEqualTo(200)
    }

    @Test
    fun `invalid filters and unknown repositories are reported as client errors`() {
        every { queries.search(any(), any()) } throws GithubRepositoryQueryService.InvalidFilterException("minSeverity must be one of x")
        every { queries.get(404) } returns null
        every { queries.alertsOf(404, any()) } returns null

        val bad = run(ListGithubRepositoriesTool(queries), mapOf("minSeverity" to "urgent"), admin)
        assertThat((bad as McpToolResult.Error).code).isEqualTo("VALIDATION_ERROR")
        assertThat((run(GetGithubRepositoryTool(queries), mapOf("id" to 404), admin) as McpToolResult.Error).code).isEqualTo("NOT_FOUND")
        assertThat((run(ListGithubRepoAlertsTool(queries), mapOf("repositoryId" to 404), admin) as McpToolResult.Error).code).isEqualTo("NOT_FOUND")
    }

    // ---------------- permission tables ----------------

    private val readConnectionTools = listOf("list_github_connections", "get_github_connection", "test_github_connection")
    private val writeConnectionTools = listOf("update_github_connection", "delete_github_connection", "set_github_connection_enabled")
    private val repoReadTools = listOf("list_github_repositories", "get_github_repository", "list_github_repo_alerts", "get_github_summary")

    @Test
    fun `connection reads need INTEGRATIONS_READ, connection writes INTEGRATIONS_WRITE and repo reads VULNERABILITIES_READ in both tables`() {
        listOf(McpToolPermissions.LISTING, McpToolPermissions.CALLING).forEach { table ->
            readConnectionTools.forEach { assertThat(table[it]).describedAs(it).isEqualTo(setOf(McpPermission.INTEGRATIONS_READ)) }
            writeConnectionTools.forEach { assertThat(table[it]).describedAs(it).isEqualTo(setOf(McpPermission.INTEGRATIONS_WRITE)) }
            repoReadTools.forEach { assertThat(table[it]).describedAs(it).isEqualTo(setOf(McpPermission.VULNERABILITIES_READ)) }
        }
    }

    @Test
    fun `a read-only integrations key cannot call the connection write tools`() {
        writeConnectionTools.forEach {
            assertThat(McpToolPermissions.allows(McpToolPermissions.CALLING, it, setOf(McpPermission.INTEGRATIONS_READ))).isFalse()
            assertThat(McpToolPermissions.allows(McpToolPermissions.LISTING, it, setOf(McpPermission.INTEGRATIONS_READ))).isFalse()
        }
    }

    @Test
    fun `the tool names match the permission table entries`() {
        val names = (connectionTools() + repoTools()).map { it.first.name }
        assertThat(names).containsExactlyInAnyOrderElementsOf(readConnectionTools + writeConnectionTools + repoReadTools)
    }
}
