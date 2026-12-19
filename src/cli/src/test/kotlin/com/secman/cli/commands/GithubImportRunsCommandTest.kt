package com.secman.cli.commands

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.cli.service.CliHttpClient
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** Listing and showing import runs through a mocked backend client. */
class GithubImportRunsCommandTest {

    private val base = "https://secman.example.test"
    private lateinit var http: CliHttpClient
    private lateinit var command: GithubImportRunsCommand

    @BeforeEach
    fun setUp() {
        http = mockk()
        command = GithubImportRunsCommand().apply {
            cliHttpClient = http
            username = "admin"
            password = "secret"
            backendUrl = base
        }
        every { http.authenticate("admin", "secret", base) } returns "token"
        every { http.getObjectMapper() } returns ObjectMapper()
    }

    private fun run(id: Int, status: String) = mapOf(
        "id" to id, "status" to status, "trigger" to "SCHEDULER", "actor" to "scheduler", "startedAt" to "2026-12-19T05:40:00Z",
        "reposSeen" to 4, "reposFailed" to 0, "alertsOpen" to 2, "rateLimited" to false, "errors" to listOf("line\nbreak")
    )

    @Test
    fun `lists the newest runs`() {
        every { http.getMapWithStatus("$base/api/github/import/runs?page=0&size=20", "token") } returns
            (200 to mapOf("content" to listOf(run(2, "SUCCESS"), run(1, "PARTIAL"))))
        assertEquals(0, command.showRuns())
    }

    @Test
    fun `json output of the list exits 0`() {
        command.format = "json"
        every { http.getMapWithStatus(any(), "token") } returns (200 to mapOf("content" to listOf(run(2, "SUCCESS"))))
        assertEquals(0, command.showRuns())
    }

    @Test
    fun `one run reflects its status in the exit code`() {
        command.runId = 9
        every { http.getMapWithStatus("$base/api/github/import/runs/9", "token") } returns (200 to run(9, "SUCCESS"))
        assertEquals(0, command.showRuns())

        every { http.getMapWithStatus("$base/api/github/import/runs/9", "token") } returns (200 to run(9, "PARTIAL"))
        assertEquals(1, command.showRuns())
    }

    @Test
    fun `an unknown run exits 1`() {
        command.runId = 99
        every { http.getMapWithStatus("$base/api/github/import/runs/99", "token") } returns (404 to null)
        assertEquals(1, command.showRuns())
    }

    @Test
    fun `invalid options are usage errors`() {
        command.format = "xml"
        assertEquals(2, command.showRuns())
        command.format = "table"
        command.limit = 500
        assertEquals(2, command.showRuns())
        verify(exactly = 0) { http.authenticate(any(), any(), any()) }
    }

    @Test
    fun `a failing request is raised`() {
        every { http.getMapWithStatus(any(), "token") } returns (500 to mapOf("error" to "Import failed"))
        val failure = org.junit.jupiter.api.assertThrows<RuntimeException> { command.showRuns() }
        assertEquals("Import failed", failure.message)
    }
}
