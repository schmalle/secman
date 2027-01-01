package com.secman.mcp.tools

import com.secman.config.JacksonObjectMapperFactory
import com.secman.domain.McpPermission
import com.secman.dto.PqcAssetDto
import com.secman.dto.PqcAssetFilter
import com.secman.dto.PqcAssetPage
import com.secman.dto.IntegrationPage
import com.secman.dto.IntegrationSummaryDto
import com.secman.dto.IntegrationSubjectDto
import com.secman.dto.WebExposureSummaryDto
import com.secman.dto.mcp.McpExecutionContext
import com.secman.repository.UserRepository
import com.secman.service.IntegrationReadService
import com.secman.service.PqcReadService
import com.secman.testutil.TestDataFactory
import io.micronaut.security.authentication.Authentication
import io.mockk.*
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.Optional

class IntegrationToolsTest {
    private val reads = mockk<IntegrationReadService>()
    private val users = mockk<UserRepository>()
    private val tool = ListIntegrationSubjectsTool(reads, users)
    private val user = TestDataFactory.createRegularUser().also { it.id = 50 }
    private fun context() = McpExecutionContext(
        1, "test", 50, user.email, user.username, setOf("USER"), setOf(McpPermission.ASSETS_READ), true, null, null
    )

    @Test
    fun `admin key does not manufacture admin roles and delegated auth carries asset filter attributes`() = runBlocking {
        val auth = slot<Authentication>()
        every { users.findById(50) } returns Optional.of(user)
        every { reads.subjects(1, 0, 100, capture(auth)) } returns IntegrationPage<IntegrationSubjectDto>(emptyList(), 0, 0, 0, 100)
        val result = tool.execute(mapOf("scannerId" to 1), context())
        assertThat(result.isError).isFalse()
        assertThat(auth.captured.roles).containsExactly("USER")
        assertThat(auth.captured.attributes["userId"]).isEqualTo(50L)
        assertThat(auth.captured.attributes["email"]).isEqualTo(user.email)
    }

    @Test
    fun `missing delegation or explicit permission never reaches reads`() = runBlocking {
        assertThat(tool.execute(mapOf("scannerId" to 1), context().copy(delegatedUserId = null)).isError).isTrue()
        assertThat(tool.execute(mapOf("scannerId" to 1), context().copy(effectivePermissions = emptySet())).isError).isTrue()
        verify(exactly = 0) { reads.subjects(any(), any(), any(), any()) }
    }

    @Test
    fun `summary read uses the delegated user and dedicated permission`() = runBlocking {
        val summaryTool = GetIntegrationSummaryTool(reads, users)
        val summary = IntegrationSummaryDto(3, 8, 6, 1, 1, 2, 12)
        every { users.findById(50) } returns Optional.of(user)
        every { reads.summary(any()) } returns summary

        val result = summaryTool.execute(
            emptyMap(),
            context().copy(effectivePermissions = setOf(McpPermission.INTEGRATIONS_READ)),
        )

        assertThat(result).isEqualTo(McpToolResult.success(summary))
        assertThat(
            summaryTool.execute(emptyMap(), context().copy(effectivePermissions = emptySet())).isError
        ).isTrue()
        verify(exactly = 1) { reads.summary(any()) }
    }

    @Test
    fun `web exposure summary requires both integration permission and vulnerability role`() = runBlocking {
        val summaryTool = GetWebExposureSummaryTool(reads, users)
        val summary = WebExposureSummaryDto(4, 3, 2, 0, 1, 7, 3, 2, 2, null)
        every { users.findById(50) } returns Optional.of(user)
        every { reads.webExposureSummary(any()) } returns summary
        val allowed = context().copy(
            delegatedUserRoles = setOf("VULN"),
            effectivePermissions = setOf(McpPermission.INTEGRATIONS_READ),
            isAdmin = false,
        )

        assertThat(summaryTool.execute(emptyMap(), allowed)).isEqualTo(McpToolResult.success(summary))
        assertThat(summaryTool.execute(
            emptyMap(), allowed.copy(delegatedUserRoles = setOf("USER"))
        ).isError).isTrue()
        assertThat(summaryTool.execute(
            emptyMap(), allowed.copy(effectivePermissions = emptySet())
        ).isError).isTrue()
        verify(exactly = 1) { reads.webExposureSummary(any()) }
    }

    @Test
    fun `pqc asset list enforces role, serializes timestamps and passes the delegated user`() = runBlocking {
        val pqc = mockk<PqcReadService>()
        val listTool = ListPqcAssetsTool(pqc, users)
        val auth = slot<Authentication>()
        every { users.findById(50) } returns Optional.of(user)
        every { pqc.assets(0, 100, PqcAssetFilter("NOT_READY"), capture(auth)) } returns PqcAssetPage(
            listOf(PqcAssetDto(5, "a.example.test", "team", null, "NOT_READY", 1, 1, Instant.EPOCH, true)), 0, 100, 1, 1)
        val allowed = context().copy(isAdmin = false, delegatedUserRoles = setOf("VULN"),
            effectivePermissions = setOf(McpPermission.INTEGRATIONS_READ))

        val result = listTool.execute(mapOf("verdict" to "NOT_READY"), allowed)

        assertThat(JacksonObjectMapperFactory().objectMapper().writeValueAsString((result as McpToolResult.Success).content))
            .contains("1970-01-01T00:00:00Z", "a.example.test")
        assertThat(auth.captured.attributes["userId"]).isEqualTo(50L)
        assertThat(listTool.execute(emptyMap(), allowed.copy(delegatedUserRoles = setOf("USER"))).isError).isTrue()
        assertThat(listTool.execute(emptyMap(), allowed.copy(effectivePermissions = emptySet())).isError).isTrue()
        assertThat(listTool.execute(emptyMap(), allowed.copy(delegatedUserId = null)).isError).isTrue()
    }

    @Test
    fun `a filter of the wrong type is an error and never widens the result`() = runBlocking {
        val pqc = mockk<PqcReadService>()
        val allowed = context().copy(delegatedUserRoles = setOf("ADMIN"),
            effectivePermissions = setOf(McpPermission.INTEGRATIONS_READ))
        every { users.findById(50) } returns Optional.of(user)
        val cases = listOf(
            ListIntegrationFindingsTool(reads, users) to listOf("assetId" to "42", "scannerId" to "1", "subjectId" to true,
                "githubRepositoryId" to "7", "suppressed" to "true", "includeHistorical" to 1, "severity" to 3, "page" to "2",
                "assetId" to 1.5),
            ListIntegrationRunsTool(reads, users) to listOf("assetId" to "42", "since" to 42, "size" to "5"),
            ListWebExposuresTool(reads, users) to listOf("assetId" to "42"),
            ListWebComponentsTool(reads, users) to listOf("assetId" to "42", "includeHistorical" to "true"),
            ListPqcAssetsTool(pqc, users) to listOf("verdict" to 1),
        )
        cases.forEach { (tool, arguments) ->
            arguments.forEach { argument ->
                val result = tool.execute(mapOf(argument), allowed)
                assertThat((result as? McpToolResult.Error)?.code).`as`("${tool.name} $argument").isEqualTo("VALIDATION_ERROR")
            }
        }
        confirmVerified(reads, pqc)
    }
}
