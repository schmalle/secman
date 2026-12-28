package com.secman.service.cyberdef

import com.secman.domain.CyberdefActorKind
import io.micronaut.security.authentication.Authentication
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/** Unit tests for the caller abstraction: role flags, the authentication mapping and workflow sides. */
class CyberdefTicketActorTest {
    private fun actor(vararg roles: String) = CyberdefTicketActor(1, "u", "u@example.test", roles.toSet())

    @ParameterizedTest
    @CsvSource(
        "USER,false,false,false,false",
        "CYBERDEF,false,true,true,false",
        "ADMIN,true,true,true,true",
        "SECCHAMPION,false,false,true,true",
        "REPORT,false,false,false,false",
        "ISMS_MANAGER,false,false,false,false"
    )
    fun `role flags follow the documented matrix`(role: String, admin: Boolean, defender: Boolean, globalView: Boolean, globalOwner: Boolean) {
        val actor = actor("USER", role)

        assertThat(actor.isAdmin).isEqualTo(admin)
        assertThat(actor.isDefender).isEqualTo(defender)
        assertThat(actor.hasGlobalView).isEqualTo(globalView)
        assertThat(actor.isGlobalOwner).isEqualTo(globalOwner)
    }

    @Test
    fun `roles are matched exactly so a lower-case set grants nothing`() {
        assertThat(actor("admin", "cyberdef").isDefender).isFalse()
    }

    @ParameterizedTest
    @CsvSource(
        "USER,true,OWNER",
        "USER,false,''",
        "CYBERDEF,false,DEFENDER",
        "CYBERDEF,true,'OWNER DEFENDER'",
        "ADMIN,false,'OWNER DEFENDER'",
        "SECCHAMPION,false,OWNER",
        "SECCHAMPION,true,OWNER"
    )
    fun `the workflow sides depend on role and account access`(role: String, accountAccess: Boolean, expected: String) {
        val kinds = actor(role).kindsFor(accountAccess)

        assertThat(kinds.map { it.name }).containsExactlyInAnyOrderElementsOf(expected.split(' ').filter { it.isNotEmpty() })
        assertThat(kinds).doesNotContain(CyberdefActorKind.SYSTEM)
    }

    private fun authentication(attributes: Map<String, Any>, roles: Collection<String>, name: String = "alice"): Authentication =
        mockk<Authentication>().also {
            every { it.name } returns name
            every { it.attributes } returns attributes
            every { it.roles } returns roles
        }

    @Test
    fun `an actor is built from the authentication with upper-cased roles`() {
        val actor = CyberdefTicketActor.from(authentication(mapOf("userId" to 7L, "email" to "alice@example.test"), listOf("user", "CyberDef")))

        assertThat(actor).isEqualTo(CyberdefTicketActor(7, "alice", "alice@example.test", setOf("USER", "CYBERDEF")))
        assertThat(actor.isDefender).isTrue()
    }

    @Test
    fun `a user id carried as text or int is accepted and a missing email stays null`() {
        assertThat(CyberdefTicketActor.from(authentication(mapOf("userId" to "12"), emptyList())).userId).isEqualTo(12L)
        assertThat(CyberdefTicketActor.from(authentication(mapOf("userId" to 13), emptyList())).userId).isEqualTo(13L)
        assertThat(CyberdefTicketActor.from(authentication(mapOf("userId" to 1L), emptyList())).email).isNull()
    }

    @Test
    fun `a missing or invalid user id is an error`() {
        assertThatThrownBy { CyberdefTicketActor.from(authentication(emptyMap(), listOf("USER"))) }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("User ID")
        assertThatThrownBy { CyberdefTicketActor.from(authentication(mapOf("userId" to "abc"), listOf("USER"))) }
            .isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun `the account set is computed once per actor and never shared between actors`() {
        var calls = 0
        val first = actor("USER")

        assertThat(first.accountsForRequest { calls++; setOf("123456789012") }).containsExactly("123456789012")
        assertThat(first.accountsForRequest { calls++; setOf("other") }).containsExactly("123456789012")
        assertThat(calls).isEqualTo(1)

        assertThat(actor("USER").accountsForRequest { calls++; setOf("999999999999") }).containsExactly("999999999999")
        assertThat(calls).isEqualTo(2)
    }
}
