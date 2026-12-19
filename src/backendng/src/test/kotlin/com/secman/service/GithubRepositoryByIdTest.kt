package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress

/** `GET /repositories/{id}` as the webhook worker uses it: parsing, 404 as "gone", rate limits and mismatches. */
class GithubRepositoryByIdTest {

    private val client = GithubAppClientService(ObjectMapper())

    private fun <T> serving(status: Int, body: String, block: (String) -> T): T {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/repositories/42") { exchange ->
            if (status == 403) exchange.responseHeaders.add("x-ratelimit-remaining", "0")
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            return block("http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `a repository is parsed like a listed one`() {
        val json = """{"id":42,"name":"svc","full_name":"acme/svc","owner":{"login":"acme"},"html_url":"https://github.com/acme/svc",
            "archived":true,"private":true,"default_branch":"main","pushed_at":"2026-12-01T10:00:00Z"}"""
        val repo = serving(200, json) { client.getRepositoryById("token", 42, it) }!!
        assertThat(repo.repoId).isEqualTo(42)
        assertThat(repo.fullName).isEqualTo("acme/svc")
        assertThat(repo.owner).isEqualTo("acme")
        assertThat(repo.archived).isTrue()
        assertThat(repo.visibility).isEqualTo("private")
        assertThat(repo.pushedAt.toString()).isEqualTo("2026-12-01T10:00:00Z")
    }

    @Test
    fun `404 means the repository is gone or no longer reachable`() {
        assertThat(serving(404, """{"message":"Not Found"}""") { client.getRepositoryById("token", 42, it) }).isNull()
    }

    @Test
    fun `a rate limit stops with the rate limited exception`() {
        assertThatThrownBy { serving(403, """{"message":"API rate limit exceeded"}""") { client.getRepositoryById("token", 42, it) } }
            .isInstanceOf(GithubAppClientService.GithubRateLimitedException::class.java)
    }

    @Test
    fun `a server error, a malformed body and an answer for another id are errors`() {
        listOf(500 to "{}", 200 to "not json", 200 to """{"id":43,"name":"x","full_name":"a/x","owner":{"login":"a"}}""").forEach { (status, body) ->
            assertThatThrownBy { serving(status, body) { client.getRepositoryById("token", 42, it) } }
                .describedAs("$status $body").isInstanceOf(GithubAppClientService.GithubApiException::class.java)
        }
    }

    @Test
    fun `a non-positive id is refused before any request`() {
        assertThatThrownBy { client.getRepositoryById("token", 0, "http://127.0.0.1:1") }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
