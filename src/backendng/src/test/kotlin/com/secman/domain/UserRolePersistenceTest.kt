package com.secman.domain

import com.secman.repository.UserRepository
import com.secman.testutil.BaseIntegrationTest
import com.secman.testutil.TestDataFactory
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** A role added to the enum must survive a round trip through the real schema. */
@MicronautTest(environments = ["test"], transactional = false, startApplication = false)
class UserRolePersistenceTest : BaseIntegrationTest() {
    @Inject lateinit var users: UserRepository

    @Test
    fun `DPMANAGER is stored and read back with the other roles`() {
        val tag = System.nanoTime().toString().takeLast(8)
        val saved = users.save(TestDataFactory.createUserWithRoles("dp$tag", "dp$tag@example.test", User.Role.USER, User.Role.DPMANAGER))
        try {
            val reloaded = users.findById(saved.id!!).orElseThrow()
            assertThat(reloaded.roles).containsExactlyInAnyOrder(User.Role.USER, User.Role.DPMANAGER)
        } finally {
            users.deleteById(saved.id!!)
        }
    }
}
