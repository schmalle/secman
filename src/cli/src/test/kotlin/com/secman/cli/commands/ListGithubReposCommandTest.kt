package com.secman.cli.commands

import com.secman.cli.service.CliHttpClient
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream

/** Output, filters, paging and usage errors of `list-github-repos` against a mocked backend client. */
class ListGithubReposCommandTest {

    private val http = mockk<CliHttpClient>()

    private fun command() = ListGithubReposCommand().apply {
        cliHttpClient = http
        username = "admin"
        password = "secret"
        backendUrl = "https://secman.example.test"
    }

    private fun repo(instance: String, name: String, crit: Int = 0, high: Int = 0, medium: Int = 0, low: Int = 0, email: String? = null) =
        mapOf(
            "githubInstance" to instance, "fullName" to name, "criticalCount" to crit, "highCount" to high,
            "mediumCount" to medium, "lowCount" to low, "alertsStatus" to "OK", "ownerEmail" to email
        )

    private fun page(vararg rows: Map<String, Any?>, totalPages: Int = 1) =
        200 to mapOf("content" to rows.toList(), "totalPages" to totalPages)

    private fun captureStdout(block: () -> Unit): String {
        val original = System.out
        val buffer = ByteArrayOutputStream()
        System.setOut(PrintStream(buffer, true))
        try { block() } finally { System.setOut(original) }
        return buffer.toString()
    }

    @Test
    fun `table output lists both instances with all four severities`() {
        every { http.authenticate("admin", "secret", "https://secman.example.test") } returns "token"
        every { http.getMapWithStatus(any(), "token") } returns page(
            repo("github.com", "acme/web", crit = 1, medium = 3, email = "web@corp.example"),
            repo("ghe.corp.example", "acme/web", high = 2, low = 5)
        )

        var code = -1
        val out = captureStdout { code = command().listAndPrint() }

        assertThat(code).isEqualTo(0)
        assertThat(out).contains("INSTANCE", "github.com", "ghe.corp.example", "web@corp.example", "2 repositories")
        assertThat(out.lines().first { it.contains("ghe.corp.example") }).containsPattern("0\\s+2\\s+0\\s+5")
    }

    @Test
    fun `filters are sent as bound query parameters and every page is fetched`() {
        every { http.authenticate(any(), any(), any()) } returns "token"
        every { http.getMapWithStatus(match { it.contains("page=0") }, "token") } returns page(repo("github.com", "a/b"), totalPages = 2)
        every { http.getMapWithStatus(match { it.contains("page=1") }, "token") } returns page(repo("github.com", "a/c"), totalPages = 2)
        val cmd = command().apply { instance = "ghe.corp.example"; unowned = true; minSeverity = "HIGH" }

        val out = captureStdout { assertThat(cmd.listAndPrint()).isEqualTo(0) }

        assertThat(out).contains("2 repositories")
        verify {
            http.getMapWithStatus(
                "https://secman.example.test/api/github/repositories?page=0&size=200&instance=ghe.corp.example&unowned=true&minSeverity=high", "token"
            )
        }
    }

    @Test
    fun `json format prints the rows as a JSON array`() {
        every { http.authenticate(any(), any(), any()) } returns "token"
        every { http.getMapWithStatus(any(), "token") } returns page(repo("github.com", "acme/web", crit = 4))
        every { http.getObjectMapper() } returns com.fasterxml.jackson.databind.ObjectMapper()

        val out = captureStdout { assertThat(command().apply { format = "json" }.listAndPrint()).isEqualTo(0) }

        val parsed = com.fasterxml.jackson.databind.ObjectMapper().readTree(out)
        assertThat(parsed.isArray).isTrue()
        assertThat(parsed[0]["criticalCount"].asInt()).isEqualTo(4)
    }

    @Test
    fun `invalid option values are a usage error and never reach the backend`() {
        assertThat(command().apply { minSeverity = "urgent" }.listAndPrint()).isEqualTo(2)
        assertThat(command().apply { format = "xml" }.listAndPrint()).isEqualTo(2)
        verify(exactly = 0) { http.authenticate(any(), any(), any()) }
    }

    @Test
    fun `a backend error is raised with its message`() {
        every { http.authenticate(any(), any(), any()) } returns "token"
        every { http.getMapWithStatus(any(), "token") } returns (403 to mapOf("error" to "Forbidden"))

        val failure = runCatching { command().listAndPrint() }.exceptionOrNull()

        assertThat(failure).isInstanceOf(RuntimeException::class.java).hasMessage("Forbidden")
    }

    @Test
    fun `table cells cannot break the layout with control characters`() {
        every { http.authenticate(any(), any(), any()) } returns "token"
        every { http.getMapWithStatus(any(), "token") } returns page(repo("github.com", "a/b\nINJECTED", email = "x\t@corp.example"))

        val out = captureStdout { command().listAndPrint() }

        assertThat(out.lines().none { it.startsWith("INJECTED") }).isTrue()
    }
}
