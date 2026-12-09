package com.secman.controller

import com.secman.domain.User
import com.secman.testutil.TestDataFactory
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The scope document registers over HTTP: access rules, a CRUD round trip and the draft reset. */
@MicronautTest(environments = ["test"], transactional = false)
class IsmsScopeRegistersIntegrationTest : IsmsHttpTestBase("scopereg") {

    private fun list(path: String, user: User): List<Map<*, *>> =
        client.toBlocking().retrieve(HttpRequest.GET<Any>(path).bearerAuth(token(user)), Argument.listOf(Map::class.java))

    private fun user(vararg roles: User.Role) = userRepository.save(
        TestDataFactory.createUserWithRoles("scopereg-${roles.first().name.lowercase()}-$suffix", "scopereg-${roles.first().name.lowercase()}-$suffix@test.com", *roles)
    )

    @Test
    fun `only ISMS roles reach the registers`() {
        val outsiders = listOf(plainUser, user(User.Role.USER, User.Role.RISK), user(User.Role.USER, User.Role.REQ))
        for (outsider in outsiders) {
            assertThat(status(HttpRequest.GET<Any>("/api/isms/scope/processes"), outsider)).isEqualTo(HttpStatus.FORBIDDEN)
            assertThat(status(HttpRequest.POST("/api/isms/scope/processes", mapOf("area" to "Ops", "name" to "Backup")), outsider)).isEqualTo(HttpStatus.FORBIDDEN)
            assertThat(status(HttpRequest.GET<Any>("/api/isms/scope/meta"), outsider)).isEqualTo(HttpStatus.FORBIDDEN)
        }
        assertThat(status(HttpRequest.GET<Any>("/api/isms/scope/processes"), manager)).isEqualTo(HttpStatus.OK)
        assertThat(status(HttpRequest.GET<Any>("/api/isms/scope/processes"), champion)).isEqualTo(HttpStatus.OK)
    }

    @Test
    fun `a process can be created, changed, ordered and deleted`() {
        val created = call(HttpRequest.POST("/api/isms/scope/processes", mapOf("area" to "Operations $suffix", "name" to "Backup", "purpose" to "Restorable data", "owner" to "Head of IT Operations")), manager)
        val processId = (created["id"] as Number).toLong()
        assertThat(created["objectiveIds"]).isEqualTo(emptyList<Any>())

        val second = call(HttpRequest.POST("/api/isms/scope/processes", mapOf("area" to "Operations $suffix", "name" to "Monitoring")), manager)
        val secondId = (second["id"] as Number).toLong()
        val updated = call(HttpRequest.PUT("/api/isms/scope/processes/$processId", mapOf("area" to "Operations $suffix", "name" to "Backup and restore", "inScope" to false)), manager)
        assertThat(updated["name"]).isEqualTo("Backup and restore")
        assertThat(updated["inScope"]).isEqualTo(false)

        assertThat(status(HttpRequest.PUT("/api/isms/scope/order/processes", mapOf("ids" to listOf(secondId, processId))), manager)).isEqualTo(HttpStatus.NO_CONTENT)
        val ours = list("/api/isms/scope/processes", manager).filter { it["area"] == "Operations $suffix" }
        assertThat(ours.map { (it["id"] as Number).toLong() }).containsExactly(secondId, processId)

        assertThat(status(HttpRequest.DELETE<Any>("/api/isms/scope/processes/$processId"), manager)).isEqualTo(HttpStatus.NO_CONTENT)
        assertThat(status(HttpRequest.DELETE<Any>("/api/isms/scope/processes/$processId"), manager)).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(status(HttpRequest.DELETE<Any>("/api/isms/scope/processes/$secondId"), manager)).isEqualTo(HttpStatus.NO_CONTENT)
    }

    @Test
    fun `invalid input is a 400 and an unknown register order is a 404`() {
        assertThat(status(HttpRequest.POST("/api/isms/scope/exclusions", mapOf("item" to "Plant premises", "justification" to "")), manager)).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(status(HttpRequest.POST("/api/isms/scope/references", emptyMap<String, Any>()), manager)).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(status(HttpRequest.PUT("/api/isms/scope/order/users", mapOf("ids" to emptyList<Long>())), manager)).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(status(HttpRequest.PUT("/api/isms/scope/sections/NOT_A_KEY", mapOf("body" to "x")), manager)).isEqualTo(HttpStatus.NOT_FOUND)
    }

    @Test
    fun `any register write puts the scope back to draft under the editor`() {
        call(HttpRequest.PUT("/api/isms/scope", mapOf("scopeStatement" to "Example Corp hosting services", "version" to "1.0")), champion)

        call(HttpRequest.PUT("/api/isms/scope/sections/PURPOSE", mapOf("body" to "Purpose text for $suffix")), manager)

        val scope = call(HttpRequest.GET<Any>("/api/isms/scope"), manager)
        assertThat(scope["status"]).isEqualTo("DRAFT")
        assertThat(scope["updatedBy"]).isEqualTo(manager.username)
        val sections = list("/api/isms/scope/sections", manager)
        assertThat(sections.map { it["key"] }).contains("PURPOSE", "PHYSICAL_SECURITY", "REVIEW_INTRO")
    }

    @Test
    fun `metadata round trips and revisions keep approvals apart from manual rows`() {
        val meta = call(HttpRequest.PUT("/api/isms/scope/meta", mapOf("authors" to "A. Example, B. Sample", "approvingBody" to "Information Security Council", "classification" to "INTERNAL")), manager)
        assertThat(meta["approvingBody"]).isEqualTo("Information Security Council")

        val revision = call(HttpRequest.POST("/api/isms/scope/revisions", mapOf("version" to "0.9", "revisionDate" to "2025-03-01", "decision" to "Council majority decision")), manager)
        assertThat(revision["source"]).isEqualTo("MANUAL")
        assertThat(status(HttpRequest.DELETE<Any>("/api/isms/scope/revisions/${(revision["id"] as Number).toLong()}"), manager)).isEqualTo(HttpStatus.NO_CONTENT)
    }
}
