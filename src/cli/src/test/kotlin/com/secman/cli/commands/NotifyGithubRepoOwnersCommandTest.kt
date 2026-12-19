package com.secman.cli.commands

import com.secman.cli.service.CliHttpClient
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import picocli.CommandLine

/** The notify command against a mocked backend: request bodies, endpoints and exit codes. */
class NotifyGithubRepoOwnersCommandTest {

    private val base = "https://secman.example.test"
    private lateinit var http: CliHttpClient

    @BeforeEach
    fun setUp() {
        http = mockk()
        every { http.authenticate("admin", "secret", base) } returns "token"
    }

    private fun command(configure: NotifyGithubRepoOwnersCommand.() -> Unit = {}) = NotifyGithubRepoOwnersCommand().apply {
        username = "admin"; password = "secret"; backendUrl = base; cliHttpClient = http; policy = "digest"
        configure()
    }

    private fun result(status: String = "SUCCESS", undeliverable: Boolean = false) = mapOf(
        "status" to status, "policy" to "digest", "period" to "2026-W51", "minSeverity" to "high", "reposSelected" to 2, "ownerMails" to 2,
        "oversightMails" to 1, "sent" to 3, "failed" to 0, "alreadySent" to 0, "skippedFailed" to 0, "retried" to 0,
        "oversightUndeliverable" to undeliverable, "unownedRepos" to listOf("org/x"), "oversight" to mapOf("Repositories without an owner" to listOf("org/x (github.com)")),
        "mails" to listOf(mapOf("kind" to "OWNER", "recipient" to "a@corp.example", "status" to "SENT", "repositories" to listOf("org/a")))
    )

    @Test
    fun `a send posts the policy and the domains to the send endpoint and exits 0`() {
        val body = slot<Map<String, Any>>()
        every { http.postMapWithStatus("$base/api/github/notifications/send", capture(body), "token") } returns (200 to result())

        assertEquals(0, command { allowedDomains = listOf("corp.example", " b.example "); minSeverity = "medium" }.notifyOwners())

        assertEquals(mapOf("policy" to "digest", "retryFailed" to false, "force" to false, "minSeverity" to "medium", "allowedDomains" to listOf("corp.example", "b.example")), body.captured)
    }

    @Test
    fun `a dry run uses the preview endpoint and never the send`() {
        every { http.postMapWithStatus("$base/api/github/notifications/preview", any(), "token") } returns (200 to result("DRY_RUN"))

        assertEquals(0, command { dryRun = true }.notifyOwners())

        verify(exactly = 0) { http.postMapWithStatus("$base/api/github/notifications/send", any(), any()) }
    }

    @Test
    fun `an empty allowed domains value is sent as an empty list and omitting the flag sends none`() {
        val body = slot<Map<String, Any>>()
        every { http.postMapWithStatus(any(), capture(body), "token") } returns (200 to result())

        command { allowedDomains = listOf("") }.notifyOwners()
        assertEquals(emptyList<String>(), body.captured["allowedDomains"])
        command().notifyOwners()
        assertEquals(false, body.captured.containsKey("allowedDomains"))
    }

    @Test
    fun `exit code is 1 for a failure, a partial failure, an undeliverable oversight mail and a refusal`() {
        every { http.postMapWithStatus(any(), any(), "token") } returns (200 to result("PARTIAL_FAILURE"))
        assertEquals(1, command().notifyOwners())
        every { http.postMapWithStatus(any(), any(), "token") } returns (200 to result("FAILURE"))
        assertEquals(1, command().notifyOwners())
        every { http.postMapWithStatus(any(), any(), "token") } returns (200 to result("SUCCESS", undeliverable = true))
        assertEquals(1, command().notifyOwners())
        every { http.postMapWithStatus(any(), any(), "token") } returns (403 to null)
        assertEquals(1, command().notifyOwners())
        every { http.postMapWithStatus(any(), any(), "token") } returns (400 to mapOf("error" to "policy must be digest"))
        assertEquals(1, command().notifyOwners())
    }

    @Test
    fun `exit code is 2 for a bad policy, format or the retry and dry run combination and nothing is called`() {
        assertEquals(2, command { policy = "weekly" }.notifyOwners())
        assertEquals(2, command { format = "xml" }.notifyOwners())
        assertEquals(2, command { dryRun = true; retryFailed = true }.notifyOwners())
        verify(exactly = 0) { http.authenticate(any(), any(), any()) }
    }

    @Test
    fun `retry failed and force are passed through and the repo is resolved to an id`() {
        every { http.getMapWithStatus("$base/api/github/repositories?q=acme%2Fpayments&size=50", "token") } returns
            (200 to mapOf("content" to listOf(mapOf("id" to 7, "fullName" to "acme/payments", "githubInstance" to "github.com"))))
        val body = slot<Map<String, Any>>()
        every { http.postMapWithStatus(any(), capture(body), "token") } returns (200 to result())

        assertEquals(0, command { retryFailed = true; force = true; repo = "acme/payments"; policy = "NON-DECREASE" }.notifyOwners())

        assertEquals(true, body.captured["retryFailed"])
        assertEquals(true, body.captured["force"])
        assertEquals(7L, body.captured["onlyRepositoryId"])
        assertEquals("non-decrease", body.captured["policy"])
    }

    @Test
    fun `json output is the response and picocli accepts the documented flags`() {
        every { http.postMapWithStatus(any(), any(), "token") } returns (200 to result())
        assertEquals(0, command { format = "json" }.notifyOwners())

        val parsed = CommandLine(NotifyGithubRepoOwnersCommand()).parseArgs(
            "--policy", "new-critical", "--dry-run", "--allowed-domains", "a.example,b.example", "--min-severity", "high", "--retry-failed", "--repo", "o/r", "--force", "--format", "json"
        )
        val cmd = parsed.commandSpec().userObject() as NotifyGithubRepoOwnersCommand
        assertEquals(listOf("a.example", "b.example"), cmd.allowedDomains)
        assertEquals("new-critical", cmd.policy)
    }
}
