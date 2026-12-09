package com.secman.service

import com.secman.domain.McpApiKey
import com.secman.domain.McpPermission
import com.secman.domain.User
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Which delegated roles may write and approve the ISMS scope document over MCP; no database. */
class McpDelegationIsmsPermissionTest {
    private val service = McpDelegationService()
    private val fullKey = mockk<McpApiKey>().also { every { it.getPermissionSet() } returns McpPermission.entries.toSet() }
    private val ismsPermissions = setOf(McpPermission.ISMS_READ, McpPermission.ISMS_WRITE, McpPermission.ISMS_APPROVE)

    private fun effective(role: User.Role) =
        service.computeEffectivePermissions(User(username = "u", email = "u@example.test", passwordHash = "x", roles = mutableSetOf(role)), fullKey)

    @Test
    fun `ISMS_MANAGER, SECCHAMPION and ADMIN reach the ISMS permissions and nobody else does`() {
        for (role in User.Role.entries) {
            val granted = effective(role).intersect(ismsPermissions)
            if (role in setOf(User.Role.ISMS_MANAGER, User.Role.SECCHAMPION, User.Role.ADMIN)) {
                assertThat(granted).describedAs(role.name).isEqualTo(ismsPermissions)
            } else {
                assertThat(granted).describedAs(role.name).isEmpty()
            }
        }
    }

    @Test
    fun `an API key without ISMS_APPROVE cannot approve even for an ISMS manager`() {
        val key = mockk<McpApiKey>().also { every { it.getPermissionSet() } returns setOf(McpPermission.ISMS_READ, McpPermission.ISMS_WRITE) }
        val user = User(username = "u", email = "u@example.test", passwordHash = "x", roles = mutableSetOf(User.Role.ISMS_MANAGER))
        assertThat(service.computeEffectivePermissions(user, key)).doesNotContain(McpPermission.ISMS_APPROVE)
    }
}
