package com.secman.cli.commands

import com.secman.cli.service.CliHttpClient
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class ImportGithubReposCommandTest {

    private val base = "https://secman.example.test"
    private lateinit var http: CliHttpClient
    private lateinit var command: ImportGithubReposCommand
    private var clock = 0L

    @BeforeEach
    fun setUp() {
        http = mockk()
        clock = 0L
        command = ImportGithubReposCommand().apply {
            cliHttpClient = http
            username = "admin"
            password = "secret"
            backendUrl = base
            pause = { clock += it }
            now = { clock }
        }
        every { http.authenticate("admin", "secret", base) } returns "token"
    }

    private fun run(status: String, rateLimited: Boolean = false, errors: List<String> = emptyList()) = mapOf(
        "id" to 7, "status" to status, "trigger" to "CLI", "actor" to "admin", "startedAt" to "2026-12-19T05:40:00Z",
        "finishedAt" to "2026-12-19T05:41:00Z", "reposSeen" to 3, "reposOk" to 3, "reposFailed" to errors.size,
        "reposRemoved" to 0, "alertsOpen" to 11, "rateLimited" to rateLimited, "errors" to errors
    )

    private fun started() = every {
        http.postMapWithStatus("$base/api/github/import/jobs?source=cli", any(), "token")
    } returns (202 to mapOf("runId" to 7, "status" to "RUNNING"))

    @Test
    fun `starts a job, polls until it ends and exits 0 on SUCCESS`() {
        started()
        every { http.getMapWithStatus("$base/api/github/import/runs/7", "token") } returnsMany listOf(
            200 to run("RUNNING"), 200 to run("RUNNING"), 200 to run("SUCCESS")
        )

        assertEquals(0, command.importAndReport())
        verify(exactly = 3) { http.getMapWithStatus("$base/api/github/import/runs/7", "token") }
        verify(exactly = 0) { http.postMapWithStatus("$base/api/github/import", any(), any()) }
    }

    @Test
    fun `a PARTIAL run exits 1`() {
        started()
        every { http.getMapWithStatus(any(), "token") } returns (200 to run("PARTIAL", rateLimited = true, errors = listOf("org/a: forbidden")))
        assertEquals(1, command.importAndReport())
    }

    @Test
    fun `a FAILURE run exits 1`() {
        started()
        every { http.getMapWithStatus(any(), "token") } returns (200 to run("FAILURE", errors = listOf("connection failed")))
        assertEquals(1, command.importAndReport())
    }

    @Test
    fun `no-wait only starts the run`() {
        started()
        command.wait = false
        assertEquals(0, command.importAndReport())
        verify(exactly = 0) { http.getMapWithStatus(any(), any()) }
    }

    @Test
    fun `a run still going at the timeout exits 1`() {
        started()
        command.timeout = "10s"
        every { http.getMapWithStatus(any(), "token") } returns (200 to run("RUNNING"))
        assertEquals(1, command.importAndReport())
    }

    @Test
    fun `409 while another import runs exits 1 without polling`() {
        every { http.postMapWithStatus("$base/api/github/import/jobs?source=cli", any(), "token") } returns
            (409 to mapOf("error" to "running", "runningRunId" to 4))
        assertEquals(1, command.importAndReport())
        verify(exactly = 0) { http.getMapWithStatus(any(), any()) }
    }

    @Test
    fun `an older backend without the jobs endpoint falls back to the synchronous import`() {
        every { http.postMapWithStatus("$base/api/github/import/jobs?source=cli", any(), "token") } returns (404 to null)
        every { http.postMapWithStatus("$base/api/github/import", any(), "token") } returns (200 to mapOf(
            "reposDiscovered" to 3, "reposNew" to 1, "reposUpdated" to 2, "totalCritical" to 4, "totalHigh" to 7,
            "reposWithAlertsDisabled" to listOf("org/legacy"), "errors" to emptyList<String>(), "importedAt" to "2026-07-08T00:00:00Z"
        ))

        assertEquals(0, command.importAndReport())
        verify(exactly = 1) { http.postMapWithStatus("$base/api/github/import", any(), "token") }
    }

    @Test
    fun `the synchronous fallback exits 1 when the result carries errors`() {
        every { http.postMapWithStatus("$base/api/github/import/jobs?source=cli", any(), "token") } returns (405 to null)
        every { http.postMapWithStatus("$base/api/github/import", any(), "token") } returns
            (200 to mapOf("reposDiscovered" to 1, "errors" to listOf("org/x: boom")))
        assertEquals(1, command.importAndReport())
    }

    @Test
    fun `a missing connection is reported as an error`() {
        every { http.postMapWithStatus("$base/api/github/import/jobs?source=cli", any(), "token") } returns
            (400 to mapOf("error" to "No enabled GitHub App connection"))
        val failure = assertThrows(RuntimeException::class.java) { command.importAndReport() }
        assertEquals("No enabled GitHub App connection", failure.message)
    }

    @Test
    fun `a few failed polls are tolerated, many are not`() {
        started()
        every { http.getMapWithStatus(any(), "token") } returnsMany listOf(
            502 to null, 502 to null, 200 to run("SUCCESS")
        )
        assertEquals(0, command.importAndReport())

        every { http.getMapWithStatus(any(), "token") } returns (502 to null)
        assertThrows(RuntimeException::class.java) { command.importAndReport() }
    }

    @Test
    fun `an invalid timeout is a usage error before anything is called`() {
        command.timeout = "soon"
        assertEquals(2, command.importAndReport())
        verify(exactly = 0) { http.authenticate(any(), any(), any()) }
    }

    @Test
    fun `durations parse as seconds, minutes and hours`() {
        assertEquals(90_000L, ImportGithubReposCommand.parseDuration("90s"))
        assertEquals(90_000L, ImportGithubReposCommand.parseDuration("90"))
        assertEquals(1_800_000L, ImportGithubReposCommand.parseDuration("30m"))
        assertEquals(7_200_000L, ImportGithubReposCommand.parseDuration("2h"))
        assertNull(ImportGithubReposCommand.parseDuration("0m"))
        assertNull(ImportGithubReposCommand.parseDuration("-5m"))
        assertNull(ImportGithubReposCommand.parseDuration("1d"))
        assertNull(ImportGithubReposCommand.parseDuration(""))
    }

    @Test
    fun `backend url without scheme is prefixed with https`() {
        command.backendUrl = "secman.example.test"
        every { http.postMapWithStatus("$base/api/github/import/jobs?source=cli", any(), "token") } returns (202 to mapOf("runId" to 7))
        every { http.getMapWithStatus("$base/api/github/import/runs/7", "token") } returns (200 to run("SUCCESS"))

        assertEquals(0, command.importAndReport())
    }
}
