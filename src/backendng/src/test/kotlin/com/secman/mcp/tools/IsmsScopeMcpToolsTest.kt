package com.secman.mcp.tools

import com.secman.domain.IsmsScope
import com.secman.domain.McpPermission
import com.secman.exception.IsmsValidationException
import com.secman.dto.mcp.McpExecutionContext
import com.secman.service.IsmsAiScopeService
import com.secman.service.IsmsContextService
import io.micronaut.json.JsonMapper
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Guards, confirmation and channel of the scope document MCP tools; the services behind them are mocked. */
class IsmsScopeMcpToolsTest {
    private val contextService = mockk<IsmsContextService>()
    private val writer = mockk<IsmsScopeItemWriter>(relaxed = true) { every { scopeKinds } returns listOf("process") }
    private val approve = ApproveIsmsScopeDocumentTool(contextService, mockk<JsonMapper>(relaxed = true))
    private val upsert = UpsertIsmsScopeItemTool(writer, mockk(relaxed = true))
    private val helpers = mockk<IsmsAiScopeService>()
    private val suggest = SuggestIsmsScopeItemsTool(helpers, mockk(relaxed = true))

    private fun context(roles: Set<String>?, delegated: Boolean = true) = McpExecutionContext(
        apiKeyId = 1, apiKeyName = "key", delegatedUserId = if (delegated) 5 else null,
        delegatedUserEmail = if (delegated) "approver@example.test" else null, delegatedUsername = if (delegated) "approver" else null,
        delegatedUserRoles = roles, effectivePermissions = setOf(McpPermission.ISMS_APPROVE, McpPermission.ISMS_WRITE),
        isAdmin = false, accessibleAssetIds = emptySet(), accessibleWorkgroupIds = emptySet()
    )

    private fun run(tool: McpTool, arguments: Map<String, Any>, context: McpExecutionContext) = runBlocking { tool.execute(arguments, context) }

    @Test
    fun `approval without confirm true is refused before any service call`() {
        val result = run(approve, emptyMap(), context(setOf("ISMS_MANAGER")))
        assertThat((result as McpToolResult.Error).code).isEqualTo("CONFIRMATION_REQUIRED")
        verify(exactly = 0) { contextService.approveScope(any(), any(), any(), any()) }
    }

    @Test
    fun `approval needs delegation and an ISMS role`() {
        assertThat((run(approve, mapOf("confirm" to true), context(null, delegated = false)) as McpToolResult.Error).code).isEqualTo("DELEGATION_REQUIRED")
        assertThat((run(approve, mapOf("confirm" to true), context(setOf("USER", "VULN"))) as McpToolResult.Error).code).isEqualTo("AUTHORIZATION_ERROR")
        verify(exactly = 0) { contextService.approveScope(any(), any(), any(), any()) }
    }

    @Test
    fun `a confirmed approval uses the shared call with the MCP channel and the delegated user`() {
        every { contextService.approveScope("approver", "Board decision", "ok", "MCP") } returns IsmsScope(version = "1.0")
        val result = run(approve, mapOf("confirm" to true, "decision" to "Board decision", "comment" to "ok"), context(setOf("SECCHAMPION")))
        assertThat(result).isInstanceOf(McpToolResult.Success::class.java)
        verify { contextService.approveScope("approver", "Board decision", "ok", "MCP") }
    }

    @Test
    fun `open blockers come back as a validation error with the findings`() {
        every { contextService.approveScope(any(), any(), any(), any()) } throws IsmsValidationException("The scope document cannot be approved yet: Scope: The scope statement is empty")
        val result = run(approve, mapOf("confirm" to true), context(setOf("ADMIN"))) as McpToolResult.Error
        assertThat(result.code).isEqualTo("VALIDATION_ERROR")
        assertThat(result.message).contains("scope statement is empty")
    }

    @Test
    fun `write tools refuse callers without an ISMS role and unknown kinds`() {
        assertThat((run(upsert, mapOf("kind" to "process", "item" to mapOf("name" to "x")), context(setOf("USER"))) as McpToolResult.Error).code).isEqualTo("AUTHORIZATION_ERROR")
        val unknown = run(upsert, mapOf("kind" to "everything", "item" to mapOf("name" to "x")), context(setOf("ISMS_MANAGER"))) as McpToolResult.Error
        assertThat(unknown.code).isEqualTo("VALIDATION_ERROR")
        verify(exactly = 0) { writer.upsert(any(), any(), any(), any()) }
    }

    @Test
    fun `the suggestion tool is guarded and refuses an unknown kind before calling the helper`() {
        val args = mapOf("kind" to "everything", "description" to "Example Corp")
        assertThat((run(suggest, args, context(setOf("USER"))) as McpToolResult.Error).code).isEqualTo("AUTHORIZATION_ERROR")
        assertThat((run(suggest, args, context(setOf("ISMS_MANAGER"))) as McpToolResult.Error).code).isEqualTo("VALIDATION_ERROR")
        verify(exactly = 0) { helpers.suggestProcesses(any(), any()) }
    }
}
