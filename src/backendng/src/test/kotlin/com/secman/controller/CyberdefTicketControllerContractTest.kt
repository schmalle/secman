package com.secman.controller

import io.micronaut.http.annotation.Delete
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
}
