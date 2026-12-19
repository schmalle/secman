package com.secman.cli.commands

import com.secman.cli.service.CliHttpClient
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** `github-exceptions add|list|remove` against a mocked backend. */
class GithubExceptionsCommandTest {

    private val base = "https://secman.example.test"
    private lateinit var http: CliHttpClient
    private lateinit var parent: GithubExceptionsCommand

    @BeforeEach
    fun setUp() {
        http = mockk()
        every { http.authenticate("admin", "secret", base) } returns "token"
        parent = GithubExceptionsCommand().apply { username = "admin"; password = "secret"; backendUrl = base; cliHttpClient = http }
        every { http.getMapWithStatus("$base/api/github/repositories?q=acme%2Fold&size=50", "token") } returns
            (200 to mapOf("content" to listOf(mapOf("id" to 3, "fullName" to "acme/old", "githubInstance" to "github.com"))))
    }

    @Test
    fun `add resolves the repository and posts the exception with an optional expiry`() {
        val body = slot<Map<String, Any>>()
        every { http.postMapWithStatus("$base/api/github/repo-alert-exceptions", capture(body), "token") } returns (201 to mapOf("id" to 9))
        val add = AddGithubExceptionCommand().also { it.parent = parent; it.repo = "acme/old"; it.reason = "retired"; it.until = "2027-06-30T00:00:00Z" }

        assertEquals(0, add.add())

        assertEquals(mapOf("githubRepositoryId" to 3L, "reason" to "retired", "expirationDate" to "2027-06-30T00:00:00Z"), body.captured)
    }

    @Test
    fun `add with a bad date is a usage error and calls nothing`() {
        val add = AddGithubExceptionCommand().also { it.parent = parent; it.repo = "acme/old"; it.reason = "x"; it.until = "tomorrow" }
        assertEquals(2, add.add())
    }

    @Test
    fun `list prints the rows and remove maps 404 to exit 1`() {
        every { http.getList("$base/api/github/repo-alert-exceptions", "token") } returns listOf(mapOf("id" to 1, "githubRepositoryId" to 3, "reason" to "r", "createdBy" to "a"))
        assertEquals(0, ListGithubExceptionsCommand().also { it.parent = parent }.list())

        every { http.deleteWithStatus("$base/api/github/repo-alert-exceptions/4", "token") } returns (404 to null)
        every { http.deleteWithStatus("$base/api/github/repo-alert-exceptions/5", "token") } returns (204 to null)
        assertEquals(1, RemoveGithubExceptionCommand().also { it.parent = parent; it.exceptionId = 4 }.remove())
        assertEquals(0, RemoveGithubExceptionCommand().also { it.parent = parent; it.exceptionId = 5 }.remove())
    }
}
