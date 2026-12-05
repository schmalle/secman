package com.secman.mcp.tools

import com.secman.domain.McpPermission
import com.secman.domain.User
import com.secman.domain.UserMapping
import com.secman.dto.CyberdefCreateResultDto
import com.secman.dto.CyberdefTicketDetailDto
import com.secman.dto.mcp.McpExecutionContext
import com.secman.repository.CyberdefTicketEventRepository
import com.secman.repository.CyberdefTicketNotificationRepository
import com.secman.repository.CyberdefTicketRepository
import com.secman.repository.UserMappingRepository
import com.secman.repository.UserRepository
import com.secman.testutil.BaseIntegrationTest
import com.secman.testutil.TestDataFactory
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll

/**
 * Fixtures and helpers for driving the ticket MCP tool classes against the real services and
 * database. Every row carries a per-run tag; nothing that existed before the run is touched.
 */
@MicronautTest(environments = ["test"], transactional = false, startApplication = false)
abstract class CyberdefMcpTestBase : BaseIntegrationTest() {
    @Inject lateinit var createTool: CreateCyberdefTicketTool
    @Inject lateinit var createManyTool: CreateCyberdefTicketsTool
    @Inject lateinit var getTool: GetCyberdefTicketTool
    @Inject lateinit var listTool: ListCyberdefTicketsTool
    @Inject lateinit var setStatusTool: SetCyberdefTicketStatusTool
    @Inject lateinit var commentTool: AddCyberdefTicketCommentTool
    @Inject lateinit var updatesTool: GetCyberdefTicketUpdatesTool
    @Inject lateinit var listMyTool: ListMySecurityTicketsTool
    @Inject lateinit var getMyTool: GetMySecurityTicketTool
    @Inject lateinit var updateMyTool: UpdateMySecurityTicketStatusTool

    @Inject lateinit var users: UserRepository
    @Inject lateinit var mappings: UserMappingRepository
    @Inject lateinit var tickets: CyberdefTicketRepository
    @Inject lateinit var events: CyberdefTicketEventRepository
    @Inject lateinit var notifications: CyberdefTicketNotificationRepository

    protected val tag = System.nanoTime().toString().takeLast(8)
    protected val ownedAccount = "1" + tag.padStart(11, '0')
    protected val otherAccount = "2" + tag.padStart(11, '0')
    protected val unroutableAccount = "000000000000"
    protected lateinit var soc: User
    protected lateinit var owner: User
    protected lateinit var otherOwner: User
    protected lateinit var outsider: User

    @BeforeAll
    fun seedUsers() {
        fun save(name: String, vararg roles: User.Role) =
            users.save(TestDataFactory.createUserWithRoles("$name$tag", "$name$tag@example.test", *roles))
        soc = save("mcpsoc", User.Role.USER, User.Role.CYBERDEF)
        owner = save("mcpowner", User.Role.USER)
        otherOwner = save("mcpother", User.Role.USER)
        outsider = save("mcpoutsider", User.Role.USER)
        mappings.save(UserMapping(email = owner.email, user = owner, awsAccountId = ownedAccount,
            awsAccountName = "payments-prod", domain = null))
        mappings.save(UserMapping(email = otherOwner.email, user = otherOwner, awsAccountId = otherAccount, domain = null))
    }

    /** Delegated MCP context for [user]; [permissions] stand for what the API key allows. */
    protected fun ctx(user: User, vararg permissions: McpPermission) = McpExecutionContext(
        apiKeyId = 1L, apiKeyName = "k", delegatedUserId = user.id,
        delegatedUserEmail = user.email, delegatedUsername = user.username,
        delegatedUserRoles = user.roles.map { it.name }.toSet(), effectivePermissions = permissions.toSet(),
        isAdmin = false, accessibleAssetIds = emptySet(), accessibleWorkgroupIds = emptySet()
    )

    protected fun defence() = ctx(soc, McpPermission.TICKETS_SUBMIT, McpPermission.TICKETS_RESPOND)
    protected fun ownerCtx(user: User = owner) = ctx(user, McpPermission.TICKETS_RESPOND)
    protected fun withoutDelegation() = McpExecutionContext(
        apiKeyId = 1L, apiKeyName = "k", delegatedUserId = null, delegatedUserEmail = null,
        delegatedUsername = null, delegatedUserRoles = null,
        effectivePermissions = setOf(McpPermission.TICKETS_SUBMIT), isAdmin = true,
        accessibleAssetIds = null, accessibleWorkgroupIds = null
    )

    protected fun call(tool: McpTool, context: McpExecutionContext, arguments: Map<String, Any> = emptyMap()): McpToolResult =
        runBlocking { tool.execute(arguments, context) }

    @Suppress("UNCHECKED_CAST")
    protected fun <T> McpToolResult.value(): T {
        assertThat(this.isError).describedAs("unexpected tool error: %s", this).isFalse()
        return (this as McpToolResult.Success).content as T
    }

    /** The message of a failed call; the stable code leads it. */
    protected fun McpToolResult.error(): String {
        assertThat(this).describedAs("expected a tool error").isInstanceOf(McpToolResult.Error::class.java)
        return (this as McpToolResult.Error).message
    }

    protected fun ticketMap(reference: String, account: String = ownedAccount, severity: String = "HIGH", title: String = "Finding $reference") =
        mapOf<String, Any>(
            "externalReference" to reference, "awsAccountId" to account, "title" to title,
            "severity" to severity, "description" to "Details for $reference",
            "resources" to listOf(mapOf("type" to "S3_BUCKET", "identifier" to "arn:aws:s3:::bucket-$reference"))
        )

    protected fun create(reference: String, account: String = ownedAccount, severity: String = "HIGH", delivery: Map<String, Any>? = null)
        : CyberdefCreateResultDto {
        val arguments = mutableMapOf<String, Any>("ticket" to ticketMap(reference, account, severity))
        delivery?.let { arguments["delivery"] = it }
        return call(createTool, defence(), arguments).value()
    }

    protected fun detail(id: Long, context: McpExecutionContext = defence()): CyberdefTicketDetailDto =
        call(getTool, context, mapOf("id" to id)).value()
}
