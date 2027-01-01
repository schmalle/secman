package com.secman.mcp.tools

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.McpPermission
import com.secman.domain.User
import com.secman.domain.User.Role
import com.secman.dto.mcp.McpExecutionContext
import com.secman.mcp.McpToolPermissions
import com.secman.repository.AssetRepository
import com.secman.repository.UserRepository
import com.secman.service.McpAuditService
import com.secman.testutil.BaseIntegrationTest
import com.secman.testutil.TestDataFactory
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.Base64
import java.util.UUID
import javax.imageio.ImageIO

/** The integration and PQC MCP tools against real services and MariaDB, with synthetic hosts only. */
@MicronautTest(environments = ["test"], transactional = false)
class IntegrationMcpToolsTest : BaseIntegrationTest() {
    @Inject lateinit var tools: List<McpTool>
    @Inject lateinit var users: UserRepository
    @Inject lateinit var assets: AssetRepository
    @Inject lateinit var mapper: ObjectMapper

    /** What a caller needs for one tool. */
    private class Rule(val permission: McpPermission, val roles: List<Role> = emptyList())

    private val read = McpPermission.INTEGRATIONS_READ
    private val write = McpPermission.INTEGRATIONS_WRITE
    private val readers = listOf(Role.ADMIN, Role.VULN, Role.SECCHAMPION)
    private val adminOnly = listOf(Role.ADMIN)

    private val rules: Map<String, Rule> = listOf(
        "list_integration_scanners", "get_integration_subject", "get_integration_capabilities",
        "get_integration_finding_attachment", "get_integration_run_screenshot",
    ).associateWith { Rule(read) } + listOf(
        "list_scan_targets", "get_pqc_summary", "list_pqc_observations", "get_pqc_trend", "list_privacy_summaries",
    ).associateWith { Rule(read, readers) } + listOf(
        "get_integration_binding_target", "create_integration_scanner", "update_integration_scanner",
        "bind_integration_subject",
    ).associateWith { Rule(write, adminOnly) } + mapOf(
        "submit_direct_integration_run" to Rule(write, listOf(Role.ADMIN, Role.VULN)),
        "send_integration_privacy_notification" to Rule(write),
        "send_pqc_owner_notifications" to Rule(McpPermission.NOTIFICATIONS_SEND, adminOnly),
    )

    private fun unique() = UUID.randomUUID().toString().replace("-", "").take(12)

    private fun user(vararg roles: Role): User {
        val name = "mcpint-" + unique()
        return users.save(TestDataFactory.createUserWithRoles(name, "$name@example.test", Role.USER, *roles))
    }

    private fun context(
        user: User?, permissions: Set<McpPermission> = McpPermission.entries.toSet(), adminKey: Boolean = false
    ) = McpExecutionContext(1, "test-key", user?.id, user?.email, user?.username,
        user?.roles?.map { it.name }?.toSet(), permissions, adminKey, null, null)

    private fun call(name: String, context: McpExecutionContext, arguments: Map<String, Any> = emptyMap()) =
        runBlocking { tools.single { it.name == name }.execute(arguments, context) }

    private fun code(result: McpToolResult) = (result as McpToolResult.Error).code

    /** The tool result as a client reads it: written by the mapper the MCP controller uses. */
    private fun json(result: McpToolResult) = mapper.readTree(mapper.writeValueAsString(
        (result as? McpToolResult.Success ?: error((result as McpToolResult.Error).message)).content))

    @Test
    fun `every tool is registered with its permission in both tables`() {
        rules.forEach { (name, rule) ->
            assertThat(tools.count { it.name == name }).`as`(name).isEqualTo(1)
            assertThat(McpToolPermissions.LISTING[name]).`as`(name).isEqualTo(setOf(rule.permission))
            assertThat(McpToolPermissions.CALLING[name]).`as`(name).isEqualTo(setOf(rule.permission))
        }
    }

    @Test
    fun `every tool refuses missing delegation, permission and role, even with an admin key`() {
        val admin = user(Role.ADMIN)
        rules.forEach { (name, rule) ->
            assertThat(code(call(name, context(null)))).`as`(name).isEqualTo("DELEGATION_REQUIRED")
            val without = McpPermission.entries.toSet() - rule.permission
            assertThat(code(call(name, context(admin, without)))).`as`(name).isEqualTo("FORBIDDEN")
            if (rule.roles.isNotEmpty()) {
                val outsider = user(*listOf(Role.VULN, Role.REQ).filter { it !in rule.roles }.toTypedArray())
                assertThat(code(call(name, context(outsider, adminKey = true)))).`as`(name)
                    .isEqualTo("AUTHORIZATION_ERROR")
            }
        }
    }

    @Test
    fun `the pqc mail tool is a dry run unless confirmed and ignores force`() {
        val admin = context(user(Role.ADMIN))
        listOf(emptyMap(), mapOf("confirm" to false), mapOf("confirm" to "true"), mapOf("force" to true)).forEach {
            val result = json(call("send_pqc_owner_notifications", admin, it))
            assertThat(result.get("dryRun").asBoolean()).isTrue()
            assertThat(result.get("emailsSent").asInt()).isZero()
        }
        val confirmed = json(call("send_pqc_owner_notifications", admin,
            mapOf("confirm" to true, "onlyEmail" to "nobody@example.test")))
        assertThat(confirmed.get("dryRun").asBoolean()).isFalse()
        assertThat(confirmed.get("emailsSent").asInt()).isZero()
    }

    @Test
    fun `the pqc mail tool refuses a blank or non-text recipient filter`() {
        val admin = context(user(Role.ADMIN))
        listOf<Any>("", " ", 42, listOf("a@example.test")).forEach {
            val result = call("send_pqc_owner_notifications", admin, mapOf("onlyEmail" to it))
            assertThat(result.isError).`as`(it.toString()).isTrue()
        }
    }

    @Test
    fun `the privacy mail tool refuses without confirmation`() {
        val admin = context(user(Role.ADMIN))
        val arguments = mapOf("scannerId" to 987654321, "subjectId" to 987654321, "recipients" to listOf("privacy@example.test"),
            "inventory" to mapOf("traces" to 1))
        listOf(arguments, arguments + ("confirm" to false), arguments + ("confirm" to "true")).forEach {
            val result = call("send_integration_privacy_notification", admin, it) as McpToolResult.Error
            assertThat(result.code).isEqualTo("BAD_REQUEST")
            assertThat(result.message).contains("confirm: true")
        }
        val confirmed = call("send_integration_privacy_notification", admin, arguments + ("confirm" to true))
        assertThat(code(confirmed)).isEqualTo("NOT_FOUND")
    }

    @Test
    fun `a direct run with a one MiB screenshot round-trips with iso timestamps`() {
        val admin = context(user(Role.ADMIN))
        val host = "h" + unique() + ".example.test"
        val content = noisePng(580)
        assertThat(content.size).isBetween(900 * 1024, 1024 * 1024)
        val base64 = Base64.getEncoder().encodeToString(content)
        val completed = Instant.now().minusSeconds(60)
        val ack = json(call("submit_direct_integration_run", admin, mapOf(
            "mode" to "security", "targetUrl" to "https://$host/", "runKey" to "mcp-run:" + unique(),
            "status" to "SUCCESS", "completeCoverage" to false, "startedAt" to completed.minusSeconds(5).toString(),
            "completedAt" to completed.toString(),
            "screenshots" to listOf(mapOf("fileName" to "shot.png", "contentType" to "image/png", "base64" to base64)),
        )))
        val detail = json(call("get_integration_run_screenshot", admin, mapOf("runId" to ack.get("runId").asLong(),
            "screenshotId" to screenshotId(admin, ack.get("runId").asLong()))))
        assertThat(detail.get("base64").asText()).isEqualTo(base64)
        assertThat(detail.get("sizeBytes").asInt()).isEqualTo(content.size)
        assertThat(detail.get("contentType").asText()).isEqualTo("image/png")

        val subject = json(call("get_integration_subject", admin, mapOf("id" to ack.get("subjectId").asLong())))
        assertThat(Instant.parse(subject.get("lastScanAt").asText()).epochSecond).isEqualTo(completed.epochSecond)
        val runs = json(call("list_integration_runs", admin, mapOf("assetId" to ack.get("assetId").asLong(),
            "status" to "SUCCESS", "since" to completed.minusSeconds(60).toString())))
        assertThat(runs.get("totalElements").asLong()).isEqualTo(1)
        val targets = json(call("list_scan_targets", admin, mapOf("mode" to "security", "size" to 100)))
        assertThat(targets.get("counts").has("SKIPPED")).isTrue()
        assertThat(assets.findById(ack.get("assetId").asLong())).isPresent

        // Outside the asset scope the file does not exist.
        val other = context(user(Role.VULN))
        assertThat(code(call("get_integration_subject", other, mapOf("id" to ack.get("subjectId").asLong()))))
            .isEqualTo("NOT_FOUND")
    }

    /** A valid PNG that compression cannot shrink; uploads are re-encoded, so the bytes must be a real image. */
    private fun noisePng(edge: Int): ByteArray {
        val random = java.util.Random(1)
        val image = BufferedImage(edge, edge, BufferedImage.TYPE_INT_RGB)
        for (x in 0 until edge) for (y in 0 until edge) image.setRGB(x, y, random.nextInt(0x1000000))
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    private fun screenshotId(context: McpExecutionContext, runId: Long): Long =
        json(call("get_integration_run", context, mapOf("id" to runId))).get("screenshots")[0].get("id").asLong()

    @Test
    fun `scanner configuration and binding work through the tools`() {
        val admin = user(Role.ADMIN)
        val configuration = mapOf("name" to "mcp-" + unique(), "source" to "VISUAL", "serviceUserId" to admin.id!!)
        val scanner = json(call("create_integration_scanner", context(admin), configuration))
        val id = scanner.get("id").asLong()
        val updated = json(call("update_integration_scanner", context(admin),
            configuration + mapOf("id" to id, "staleAfterHours" to 48, "enabled" to false)))
        assertThat(updated.get("staleAfterHours").asInt()).isEqualTo(48)
        val asset = assets.save(TestDataFactory.createAsset("mcp-" + unique())).id!!
        val target = json(call("get_integration_binding_target", context(admin), mapOf("assetId" to asset)))
        assertThat(target.get("id").asLong()).isEqualTo(asset)
        val subject = json(call("bind_integration_subject", context(admin), mapOf("scannerId" to id, "assetId" to asset)))
        assertThat(subject.get("assetId").asLong()).isEqualTo(asset)
        assertThat(code(call("update_integration_scanner", context(admin), configuration))).isEqualTo("BAD_REQUEST")
    }

    @Test
    fun `the audit log keeps no file content, locations, tables or recipients`() {
        val arguments = McpAuditService.auditableArguments(mapOf(
            "recipients" to listOf("privacy@example.test"), "tables" to listOf("customer_records"),
            "locations" to listOf(mapOf("file" to "src/Customer.kt")),
            "screenshots" to listOf(mapOf("fileName" to "a.png", "base64" to "QUJD")),
        ))
        assertThat(mapper.writeValueAsString(arguments))
            .doesNotContain("privacy@", "customer_records", "Customer.kt", "QUJD").contains("a.png")
        val large = McpAuditService.auditableArguments(mapOf("metadataJson" to "x".repeat(5000), "runKey" to "k"))
        assertThat(large).containsOnlyKeys("argumentNames")
    }
}
