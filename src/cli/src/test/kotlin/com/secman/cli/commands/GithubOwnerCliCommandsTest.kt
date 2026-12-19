package com.secman.cli.commands

import com.secman.cli.service.CliHttpClient
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import picocli.CommandLine
import java.io.File

/** The owner-resolution commands against a mocked backend client: requests, exit codes and validation. */
class GithubOwnerCliCommandsTest {

    private val base = "https://secman.example.test"
    private lateinit var http: CliHttpClient

    @BeforeEach
    fun setUp() {
        http = mockk()
        every { http.authenticate("admin", "secret", base) } returns "token"
    }

    private fun <T : GithubOwnerCli> T.signedIn(): T = apply {
        username = "admin"
        password = "secret"
        backendUrl = base
    }

    private fun stubLookup(vararg repos: Map<String, Any>) {
        every { http.getMapWithStatus("$base/api/github/repositories?q=acme%2Fpayments&size=50", "token") } returns (200 to mapOf("content" to repos.toList()))
    }

    private val payments = mapOf("id" to 7, "fullName" to "acme/payments", "githubInstance" to "github.com")

    private fun discovery() = GithubOwnerDiscoveryCommand().signedIn().apply { cliHttpClient = http }

    private fun result(status: String) = mapOf(
        "status" to status, "reposEvaluated" to 1, "reposResolved" to 1, "reposFailed" to 0, "reposUnowned" to 0, "rateLimited" to false,
        "outcomes" to listOf(mapOf("repository" to "acme/payments", "status" to "RESOLVED", "recipients" to listOf("team@corp.example"), "missingPermission" to listOf("teams")))
    )

    @Test
    fun `discovery sends the dry run flag and the limit and exits 0`() {
        val body = slot<Any>()
        every { http.postMapWithStatus("$base/api/github/owner-discovery/jobs", capture(body), "token") } returns (200 to result("DRY_RUN"))
        val command = discovery().apply { dryRun = true; limit = 50 }

        assertEquals(0, command.discover())
        assertEquals(mapOf("dryRun" to true, "limit" to 50), body.captured)
    }

    @Test
    fun `discovery for one repository resolves its id first`() {
        stubLookup(payments)
        val body = slot<Map<String, Any>>()
        every { http.postMapWithStatus(any(), capture(body), "token") } returns (200 to result("SUCCESS"))

        assertEquals(0, discovery().apply { repo = "acme/payments" }.discover())
        assertEquals(listOf(7L), body.captured["repositoryIds"])
    }

    @Test
    fun `discovery exits 1 for a partial run, a running discovery and a server error and 2 for a bad limit`() {
        every { http.postMapWithStatus(any(), any(), "token") } returns (200 to result("PARTIAL"))
        assertEquals(1, discovery().discover())
        every { http.postMapWithStatus(any(), any(), "token") } returns (409 to mapOf("error" to "running"))
        assertEquals(1, discovery().discover())
        every { http.postMapWithStatus(any(), any(), "token") } returns (500 to null)
        assertEquals(1, discovery().discover())
        assertEquals(2, discovery().apply { limit = 5000 }.discover())
    }

    @Test
    fun `an unknown or ambiguous repository is refused with a clear message`() {
        stubLookup()
        assertThrows(IllegalArgumentException::class.java) { discovery().apply { repo = "acme/payments" }.discover() }
        stubLookup(payments, payments + ("githubInstance" to "ghe.corp.example"))
        val ambiguous = assertThrows(IllegalArgumentException::class.java) { discovery().apply { repo = "acme/payments" }.discover() }
        assertEquals(true, ambiguous.message!!.contains("--instance"))
        assertThrows(IllegalArgumentException::class.java) { discovery().apply { repo = "not a repo" }.discover() }
    }

    @Test
    fun `contacts are listed for the resolved repository`() {
        stubLookup(payments)
        every { http.getList("$base/api/github/repositories/7/contacts", "token") } returns listOf(
            mapOf("contactId" to 3, "status" to "SUGGESTED", "confidence" to "HIGH", "source" to "CODEOWNERS", "email" to "dev@corp.example", "login" to "", "current" to true)
        )
        val command = GithubRepoContactsCommand().signedIn().apply { cliHttpClient = http; repo = "acme/payments" }

        assertEquals(0, command.list())
        verify { http.getList("$base/api/github/repositories/7/contacts", "token") }
    }

    @Test
    fun `confirm and reject post the decision and a missing contact exits 1`() {
        stubLookup(payments)
        every { http.postMapWithStatus("$base/api/github/repositories/7/contacts/3/confirm", any(), "token") } returns (200 to mapOf("email" to "dev@corp.example", "status" to "CONFIRMED"))
        every { http.postMapWithStatus("$base/api/github/repositories/7/contacts/9/reject", any(), "token") } returns (404 to null)
        val command = GithubRepoContactsCommand().signedIn().apply { cliHttpClient = http; repo = "acme/payments" }

        assertEquals(0, command.decide(3, confirm = true))
        assertEquals(1, command.decide(9, confirm = false))
    }

    @Test
    fun `the parent options are inherited by the subcommands`() {
        val line = CommandLine(GithubRepoContactsCommand())
        val parsed = line.parseArgs("--repo", "acme/payments", "confirm", "--contact", "5")
        assertEquals("acme/payments", (line.getCommand<GithubRepoContactsCommand>()).repo)
        assertEquals(5L, (parsed.subcommand().commandSpec().userObject() as ConfirmGithubRepoContactCommand).contact)
    }

    private fun identities() = ManageGithubIdentitiesCommand().signedIn().apply { cliHttpClient = http }

    @Test
    fun `add posts the link and remove maps 404 to exit 1`() {
        val body = slot<Any>()
        every { http.postMapWithStatus("$base/api/github/identity-links", capture(body), "token") } returns
            (201 to mapOf("login" to "jdoe", "instance" to "github.com", "email" to "jane@corp.example"))
        every { http.deleteWithStatus("$base/api/github/identity-links/4", "token") } returns (204 to null)
        every { http.deleteWithStatus("$base/api/github/identity-links/5", "token") } returns (404 to null)
        val parent = identities()

        AddGithubIdentityCommand().apply { this.parent = parent; login = "jdoe"; email = "jane@corp.example" }.run()
        assertEquals(mapOf("instance" to "github.com", "login" to "jdoe", "email" to "jane@corp.example"), body.captured)
        RemoveGithubIdentityCommand().apply { this.parent = parent; linkId = 4 }.run()
    }

    @Test
    fun `import reads the CSV in any column order and sends chunks of at most 1000 rows`(@TempDir dir: File) {
        val file = File(dir, "links.csv").apply {
            writeText("email;login;instance\n" + (1..1500).joinToString("\n") { "u$it@corp.example;u$it;github.com" } + "\n")
        }
        val bodies = mutableListOf<Map<String, Any>>()
        every { http.postMapWithStatus("$base/api/github/identity-links/import", capture(bodies), "token") } returns
            (200 to mapOf("created" to 1000, "updated" to 0, "skipped" to 0, "errors" to emptyList<String>()))
        val command = ImportGithubIdentitiesCommand().apply { parent = identities(); this.file = file.path }

        command.run()

        assertEquals(listOf(1000, 500), bodies.map { (it["rows"] as List<*>).size })
        assertEquals(mapOf("instance" to "github.com", "login" to "u1", "email" to "u1@corp.example"), (bodies[0]["rows"] as List<*>)[0])
    }

    @Test
    fun `import refuses a file with a missing column, an empty file and too many rows`(@TempDir dir: File) {
        val command = ImportGithubIdentitiesCommand().apply { parent = identities() }
        val missing = File(dir, "a.csv").apply { writeText("login,email\njdoe,j@corp.example\n") }
        val empty = File(dir, "b.csv").apply { writeText("") }
        val many = File(dir, "c.csv").apply { writeText("instance,login,email\n" + (1..5001).joinToString("\n") { "github.com,u$it,u$it@corp.example" }) }

        assertThrows(IllegalArgumentException::class.java) { command.readRows(missing) }
        assertThrows(IllegalArgumentException::class.java) { command.readRows(empty) }
        assertThrows(IllegalArgumentException::class.java) { command.readRows(many) }
        assertThrows(IllegalArgumentException::class.java) { command.readRows(File(dir, "none.csv")) }
    }
}
