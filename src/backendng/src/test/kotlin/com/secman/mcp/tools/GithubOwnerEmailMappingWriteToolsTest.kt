package com.secman.mcp.tools

import com.secman.domain.GithubOwnerEmailMapping
import com.secman.domain.McpPermission
import com.secman.dto.mcp.McpExecutionContext
import com.secman.mcp.McpToolPermissions
import com.secman.service.GithubOwnerEmailMappingService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** Guards, argument handling and permission parity of the owner-email-mapping write tools. */
class GithubOwnerEmailMappingWriteToolsTest {

    private val service = mockk<GithubOwnerEmailMappingService>()
    private val update = UpdateGithubOwnerEmailMappingTool(service)
    private val import = ImportGithubOwnerEmailMappingsTool(service)

    private fun ctx(roles: Set<String>, delegated: Boolean = true) = mockk<McpExecutionContext>().also {
        every { it.hasDelegation() } returns delegated
        every { it.isAdmin } returns ("ADMIN" in roles)
        every { it.delegatedUserRoles } returns roles
        every { it.delegatedUserEmail } returns "user@corp.example"
    }

    private fun run(tool: McpTool, args: Map<String, Any>, context: McpExecutionContext) = runBlocking { tool.execute(args, context) }

    private fun mapping(owner: String, email: String) = GithubOwnerEmailMapping(owner = owner, email = email).also { it.id = 7L }

    @Test
    fun `delegation is required and a plain user is refused before anything runs`() {
        listOf(update to mapOf<String, Any>("id" to 1, "email" to "a@corp.example"), import to mapOf<String, Any>("rows" to listOf<Any>())).forEach { (tool, args) ->
            assertThat((run(tool, args, ctx(setOf("ADMIN"), delegated = false)) as McpToolResult.Error).code).isEqualTo("DELEGATION_REQUIRED")
            assertThat((run(tool, args, ctx(setOf("USER"))) as McpToolResult.Error).code).isEqualTo("ADMIN_REQUIRED")
            assertThat((run(tool, args, ctx(setOf("SECCHAMPION"))) as McpToolResult.Error).code).isEqualTo("ADMIN_REQUIRED")
        }
        verify(exactly = 0) { service.update(any(), any()) }
        verify(exactly = 0) { service.create(any(), any(), any()) }
    }

    @Test
    fun `update changes the email for a VULN user and reports not found`() {
        every { service.update(7, "new@corp.example") } returns mapping("acme", "new@corp.example")
        every { service.repoCountFor("acme") } returns 3
        every { service.update(8, any()) } throws GithubOwnerEmailMappingService.NotFoundException(8)

        val ok = run(update, mapOf("id" to 7, "email" to "new@corp.example"), ctx(setOf("VULN"))) as McpToolResult.Success
        assertThat(ok.toString()).contains("acme")
        val missing = run(update, mapOf("id" to 8, "email" to "x@corp.example"), ctx(setOf("ADMIN"))) as McpToolResult.Error
        assertThat(missing.code).isEqualTo("NOT_FOUND")
    }

    @Test
    fun `update validates its arguments`() {
        assertThat((run(update, mapOf("email" to "a@corp.example"), ctx(setOf("ADMIN"))) as McpToolResult.Error).code).isEqualTo("VALIDATION_ERROR")
        assertThat((run(update, mapOf("id" to 1), ctx(setOf("ADMIN"))) as McpToolResult.Error).code).isEqualTo("VALIDATION_ERROR")
    }

    @Test
    fun `import counts created rows and reports skipped ones by number`() {
        every { service.create("acme", "a@corp.example", "user@corp.example") } returns mapping("acme", "a@corp.example")
        every { service.create("dup", any(), any()) } throws GithubOwnerEmailMappingService.DuplicateOwnerException("dup")
        every { service.create("bad", any(), any()) } throws GithubOwnerEmailMappingService.InvalidEmailException("x")
        val rows = listOf(
            mapOf("owner" to "acme", "email" to "a@corp.example"),
            mapOf("owner" to "dup", "email" to "b@corp.example"),
            mapOf("owner" to "bad", "email" to "x"),
            mapOf("owner" to "ACME", "email" to "c@corp.example"),
            mapOf("owner" to "", "email" to "d@corp.example")
        )

        val result = run(import, mapOf("rows" to rows), ctx(setOf("VULN"))) as McpToolResult.Success

        val text = result.toString()
        assertThat(text).contains("imported=1").contains("skipped=4")
        verify(exactly = 1) { service.create("acme", any(), any()) }
    }

    @Test
    fun `import refuses an empty or oversized rows list`() {
        assertThat((run(import, mapOf("rows" to emptyList<Any>()), ctx(setOf("ADMIN"))) as McpToolResult.Error).code).isEqualTo("VALIDATION_ERROR")
        val tooMany = List(1001) { mapOf("owner" to "o$it", "email" to "a@corp.example") }
        assertThat((run(import, mapOf("rows" to tooMany), ctx(setOf("ADMIN"))) as McpToolResult.Error).code).isEqualTo("VALIDATION_ERROR")
        assertThat((run(import, emptyMap(), ctx(setOf("ADMIN"))) as McpToolResult.Error).code).isEqualTo("VALIDATION_ERROR")
    }

    @Test
    fun `both tools need INTEGRATIONS_WRITE in listing and calling`() {
        listOf(update.name, import.name).forEach {
            assertThat(McpToolPermissions.LISTING[it]).describedAs("LISTING $it").containsExactly(McpPermission.INTEGRATIONS_WRITE)
            assertThat(McpToolPermissions.CALLING[it]).describedAs("CALLING $it").containsExactly(McpPermission.INTEGRATIONS_WRITE)
        }
    }

    @Test
    fun `every GitHub tool in the sources is listed and callable with identical permissions`() {
        val dir = Path.of("src/main/kotlin/com/secman/mcp/tools")
        assumeTrue(Files.isDirectory(dir), "source tree not reachable from the test working directory")
        val nameRegex = Regex("""override val name = "([a-z_]*github[a-z_]*)"""")
        val names = Files.list(dir).use { files ->
            files.filter { it.toString().endsWith(".kt") }.toList().flatMap { nameRegex.findAll(Files.readString(it)).map { m -> m.groupValues[1] }.toList() }
        }
        assertThat(names).isNotEmpty
        names.forEach {
            assertThat(McpToolPermissions.LISTING[it]).describedAs("LISTING $it").isNotNull
            assertThat(McpToolPermissions.CALLING[it]).describedAs("CALLING $it").isNotNull
        }
        val mapped = (McpToolPermissions.LISTING.keys + McpToolPermissions.CALLING.keys).filter { "github" in it }.toSet()
        assertThat(mapped).describedAs("a mapped GitHub name without a tool, or a tool in one table only").isEqualTo(names.toSet())
        names.forEach { assertThat(McpToolPermissions.LISTING[it]).describedAs(it).isEqualTo(McpToolPermissions.CALLING[it]) }
    }
}
