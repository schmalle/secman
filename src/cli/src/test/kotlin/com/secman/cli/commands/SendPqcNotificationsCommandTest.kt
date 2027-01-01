package com.secman.cli.commands

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class SendPqcNotificationsCommandTest {

    @Test
    fun `a blank recipient is refused instead of mailing every owner`() {
        listOf("", "  ").forEach {
            val command = SendPqcNotificationsCommand().apply { onlyEmail = it }
            assertThrows(IllegalArgumentException::class.java) { command.requestBody() }
        }
    }

    @Test
    fun `the recipient is sent as given and omitted when not set`() {
        val command = SendPqcNotificationsCommand()
        assertNull(command.requestBody()["onlyEmail"])
        command.onlyEmail = "owner@example.com"
        assertEquals("owner@example.com", command.requestBody()["onlyEmail"])
    }
}
