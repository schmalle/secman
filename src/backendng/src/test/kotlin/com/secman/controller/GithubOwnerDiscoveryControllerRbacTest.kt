package com.secman.controller

import io.micronaut.http.annotation.Controller
import io.micronaut.security.annotation.Secured
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The role of every owner-resolution endpoint, read from its annotations. A change of a role is a change
 * of this table; the controller is the authorization boundary, the UI only mirrors it. (The full HTTP
 * matrix runs with the database-backed controller tests.)
 */
class GithubOwnerDiscoveryControllerRbacTest {

    private fun roles(name: String): Set<String> {
        val method = GithubOwnerDiscoveryController::class.java.declaredMethods.single { it.name == name }
        return method.getAnnotation(Secured::class.java).value.toSet()
    }

    @Test
    fun `discovery is ADMIN or VULN`() {
        assertThat(roles("startDiscovery")).containsExactlyInAnyOrder("ADMIN", "VULN")
    }

    @Test
    fun `contact review is ADMIN, VULN or SECCHAMPION`() {
        listOf("listContacts", "confirmContact", "rejectContact").forEach {
            assertThat(roles(it)).describedAs(it).containsExactlyInAnyOrder("ADMIN", "VULN", "SECCHAMPION")
        }
    }

    @Test
    fun `identity links are ADMIN only`() {
        listOf("listIdentityLinks", "createIdentityLink", "deleteIdentityLink", "importIdentityLinks", "uploadIdentityLinksCsv").forEach {
            assertThat(roles(it)).describedAs(it).containsExactly("ADMIN")
        }
    }

    @Test
    fun `no endpoint is public and the class requires authentication`() {
        val type = GithubOwnerDiscoveryController::class.java
        assertThat(type.getAnnotation(Controller::class.java).value).isEqualTo("/api/github")
        assertThat(type.getAnnotation(Secured::class.java).value).containsExactly("isAuthenticated()")
        type.declaredMethods.filter { it.isAnnotationPresent(io.micronaut.http.annotation.Get::class.java) || it.isAnnotationPresent(io.micronaut.http.annotation.Post::class.java) || it.isAnnotationPresent(io.micronaut.http.annotation.Delete::class.java) }
            .forEach { assertThat(it.getAnnotation(Secured::class.java)).describedAs(it.name).isNotNull() }
    }

    @Test
    fun `the existing owner email endpoint keeps ADMIN and VULN`() {
        val method = GithubRepositoryController::class.java.declaredMethods.single { it.name == "updateOwnerEmail" }
        assertThat(method.getAnnotation(Secured::class.java).value).containsExactlyInAnyOrder("ADMIN", "VULN")
    }
}
