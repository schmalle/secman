package com.secman.controller

import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Delete
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Patch
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.Put
import io.micronaut.security.annotation.Secured
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Reflection only; no database. Guards a documented design decision. */
class CyberdefTicketControllerContractTest {
    @Test
    fun `the ticket controller declares no DELETE mapping`() {
        val deletes = CyberdefTicketController::class.java.declaredMethods
            .filter { it.isAnnotationPresent(Delete::class.java) }
            .map { it.name }
        assertThat(deletes)
            .describedAs("docs/CYBERDEF_TICKETS.md: there is no ticket deletion; closing retires a finding")
            .isEmpty()
    }

    private val methods = CyberdefTicketController::class.java.declaredMethods

    private fun method(name: String) = methods.single { it.name == name }

    private fun mapping(name: String): String {
        val m = method(name)
        m.getAnnotation(Get::class.java)?.let { return "GET " + it.value }
        m.getAnnotation(Post::class.java)?.let { return "POST " + it.value }
        error("$name has no GET or POST mapping")
    }

    @Test
    fun `the class is mounted under the documented path and requires authentication`() {
        val type = CyberdefTicketController::class.java
        assertThat(type.getAnnotation(Controller::class.java).value).isEqualTo("/api/security-tickets")
        assertThat(type.getAnnotation(Secured::class.java).value).containsExactly("isAuthenticated()")
    }

    @Test
    fun `exactly create, createBatch, meta, accounts, notifications and resend are ADMIN or CYBERDEF`() {
        val restricted = methods.filter { it.isAnnotationPresent(Secured::class.java) }
        assertThat(restricted.map { it.name }).containsExactlyInAnyOrder("create", "createBatch", "meta", "accounts", "notifications", "resend")
        restricted.forEach { assertThat(it.getAnnotation(Secured::class.java).value).describedAs(it.name).containsExactlyInAnyOrder("ADMIN", "CYBERDEF") }
    }

    @Test
    fun `every mapped method is accounted for with the documented verb and path`() {
        val mapped = methods.filter { it.isAnnotationPresent(Get::class.java) || it.isAnnotationPresent(Post::class.java) }
        assertThat(mapped.associate { it.name to mapping(it.name) }).containsExactlyInAnyOrderEntriesOf(mapOf(
            "list" to "GET /", "summary" to "GET /summary", "detail" to "GET /{id}",
            "transition" to "POST /{id}/transitions", "comment" to "POST /{id}/comments",
            "create" to "POST /", "createBatch" to "POST /batch", "meta" to "GET /meta", "accounts" to "GET /accounts",
            "notifications" to "GET /{id}/notifications", "resend" to "POST /{id}/notifications/resend"
        ))
    }

    @Test
    fun `no method opens a role beyond ADMIN and CYBERDEF and none changes data by PUT or PATCH`() {
        methods.filter { it.isAnnotationPresent(Secured::class.java) }.forEach {
            assertThat(it.getAnnotation(Secured::class.java).value).describedAs(it.name).isSubsetOf("ADMIN", "CYBERDEF")
        }
        val other = methods.filter { it.isAnnotationPresent(Put::class.java) || it.isAnnotationPresent(Patch::class.java) }
        assertThat(other).isEmpty()
    }

    @Test
    fun `the open read and answer endpoints inherit authentication and stay unrestricted by role`() {
        val inherited = setOf("list", "summary", "detail", "transition", "comment")
        assertThat(methods.filter { it.name in inherited }.map { it.isAnnotationPresent(Secured::class.java) }).containsOnly(false)
    }
}
