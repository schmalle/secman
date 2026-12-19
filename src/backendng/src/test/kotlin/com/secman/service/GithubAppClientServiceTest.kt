package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

/** Parsing, pagination, response classification, rate limits, link pinning and name checks of the GitHub client. */
class GithubAppClientServiceTest {

    private val mapper = ObjectMapper()
    private val client = GithubAppClientService(mapper)

    @Test
    fun `parseAlert maps a full GitHub Dependabot alert JSON node`() {
        val json = """
            {
              "number": 3,
              "security_advisory": {
                "severity": "high",
                "ghsa_id": "GHSA-xxxx-yyyy-zzzz",
                "cve_id": "CVE-2024-12345",
                "summary": "Prototype pollution in lodash"
              },
              "security_vulnerability": {
                "vulnerable_version_range": "< 4.17.21",
                "first_patched_version": { "identifier": "4.17.21" }
              },
              "dependency": {
                "package": { "name": "lodash", "ecosystem": "npm" },
                "manifest_path": "package.json"
              },
              "html_url": "https://github.com/org/repo/security/dependabot/3",
              "created_at": "2026-01-01T00:00:00Z",
              "updated_at": "2026-01-02T00:00:00Z"
            }
        """.trimIndent()
        val node = mapper.readTree(json)

        val alert = client.parseAlert(node, "high")

        assertThat(alert.alertNumber).isEqualTo(3)
        assertThat(alert.packageName).isEqualTo("lodash")
        assertThat(alert.ecosystem).isEqualTo("npm")
        assertThat(alert.manifestPath).isEqualTo("package.json")
        assertThat(alert.severity).isEqualTo("high")
        assertThat(alert.ghsaId).isEqualTo("GHSA-xxxx-yyyy-zzzz")
        assertThat(alert.cveId).isEqualTo("CVE-2024-12345")
        assertThat(alert.summary).isEqualTo("Prototype pollution in lodash")
        assertThat(alert.vulnerableVersionRange).isEqualTo("< 4.17.21")
        assertThat(alert.firstPatchedVersion).isEqualTo("4.17.21")
        assertThat(alert.htmlUrl).isEqualTo("https://github.com/org/repo/security/dependabot/3")
        assertThat(alert.alertCreatedAt.toString()).isEqualTo("2026-01-01T00:00:00Z")
        assertThat(alert.alertUpdatedAt.toString()).isEqualTo("2026-01-02T00:00:00Z")
    }

    @Test
    fun `parseAlert tolerates missing optional fields`() {
        val json = """
            {
              "number": 9,
              "security_advisory": { "severity": "critical" },
              "security_vulnerability": {},
              "dependency": { "package": { "name": "left-pad", "ecosystem": "npm" } }
            }
        """.trimIndent()
        val node = mapper.readTree(json)

        val alert = client.parseAlert(node, "critical")

        assertThat(alert.alertNumber).isEqualTo(9)
        assertThat(alert.packageName).isEqualTo("left-pad")
        assertThat(alert.manifestPath).isNull()
        assertThat(alert.ghsaId).isNull()
        assertThat(alert.cveId).isNull()
        assertThat(alert.vulnerableVersionRange).isNull()
        assertThat(alert.firstPatchedVersion).isNull()
        assertThat(alert.alertCreatedAt).isNull()
    }

    /**
     * Reproduces the real GitHub behavior change: `page=` on the Dependabot
     * alerts endpoint now returns HTTP 400 ("Pagination using the `page`
     * parameter is not supported"); only `Link: rel="next"` cursor
     * pagination works. Fails against the old page-based implementation.
     */
    @Test
    fun `countOpenDependabotAlerts follows Link header pagination instead of a page query parameter`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requestCount = AtomicInteger(0)
        server.createContext("/repos/owner/repo/dependabot/alerts") { exchange ->
            val queryParams = (exchange.requestURI.query ?: "").split("&").map { it.substringBefore("=") }
            val status: Int
            val body: String
            val linkHeader: String?
            if ("page" in queryParams) {
                status = 400
                body = """{"message":"Pagination using the `page` parameter is not supported.","status":"400"}"""
                linkHeader = null
            } else if (requestCount.incrementAndGet() == 1) {
                status = 200
                body = """[{"number":1,"security_advisory":{"severity":"critical"},"security_vulnerability":{},"dependency":{"package":{"name":"a","ecosystem":"npm"}}}]"""
                linkHeader = "<http://127.0.0.1:${exchange.localAddress.port}/repos/owner/repo/dependabot/alerts?state=open&per_page=100&after=CURSOR1>; rel=\"next\""
            } else {
                status = 200
                body = """[{"number":2,"security_advisory":{"severity":"high"},"security_vulnerability":{},"dependency":{"package":{"name":"b","ecosystem":"npm"}}}]"""
                linkHeader = null
            }
            linkHeader?.let { exchange.responseHeaders.add("Link", it) }
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val testClient = object : GithubAppClientService(mapper) {
                override val apiBaseUrl: String = "http://127.0.0.1:${server.address.port}"
            }

            val counts = testClient.countOpenDependabotAlerts("token", "owner", "repo")

            assertThat(counts.disabled).isFalse()
            assertThat(counts.critical).isEqualTo(1)
            assertThat(counts.high).isEqualTo(1)
            assertThat(counts.alerts).hasSize(2)
            assertThat(requestCount.get()).isEqualTo(2)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `fetchPublicEmail returns the profile email when set`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/users/acme-corp") { exchange ->
            val body = """{"login":"acme-corp","type":"Organization","email":"security@acme-corp.example.com"}"""
                .toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val email = client.fetchPublicEmail(
                "token", "acme-corp", apiBaseUrl = "http://127.0.0.1:${server.address.port}"
            )
            assertThat(email).isEqualTo("security@acme-corp.example.com")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `fetchPublicEmail returns null when the profile has no public email`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/users/some-user") { exchange ->
            val body = """{"login":"some-user","type":"User","email":null}""".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val email = client.fetchPublicEmail(
                "token", "some-user", apiBaseUrl = "http://127.0.0.1:${server.address.port}"
            )
            assertThat(email).isNull()
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `fetchPublicEmail returns null when the account does not exist`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/users/ghost") { exchange ->
            val body = """{"message":"Not Found"}""".toByteArray()
            exchange.sendResponseHeaders(404, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val email = client.fetchPublicEmail(
                "token", "ghost", apiBaseUrl = "http://127.0.0.1:${server.address.port}"
            )
            assertThat(email).isNull()
        } finally {
            server.stop(0)
        }
    }

    // ------------------------------------------------------------------
    // Response classification, rate limits, link pinning, names (Phase 0)
    // ------------------------------------------------------------------

    private class StubReply(val status: Int, val body: String = "[]", val headers: Map<String, String> = emptyMap())

    /** Serves [replies] in order for the alerts endpoint of owner/repo; counts requests. */
    private fun <T> withAlertsServer(replies: List<StubReply>, block: (GithubAppClientService, AtomicInteger, Int) -> T): T {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val hits = AtomicInteger(0)
        server.createContext("/repos/owner/repo/dependabot/alerts") { exchange ->
            val reply = replies[minOf(hits.getAndIncrement(), replies.size - 1)]
            reply.headers.forEach { (k, v) -> exchange.responseHeaders.add(k, v) }
            val bytes = reply.body.toByteArray()
            exchange.sendResponseHeaders(reply.status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val testClient = object : GithubAppClientService(mapper) {
                override val apiBaseUrl: String = "http://127.0.0.1:${server.address.port}"
                val pauses = mutableListOf<Long>()
                override fun pause(millis: Long) { pauses.add(millis) }
            }
            return block(testClient, hits, server.address.port)
        } finally {
            server.stop(0)
        }
    }

    private val oneHigh = """[{"number":1,"security_advisory":{"severity":"high"},"security_vulnerability":{},"dependency":{"package":{"name":"a","ecosystem":"npm"}}}]"""

    @Test
    fun `primary rate limit 403 stops with a rate limited exception and is not retried`() {
        val reply = StubReply(403, """{"message":"API rate limit exceeded"}""", mapOf("x-ratelimit-remaining" to "0"))
        withAlertsServer(listOf(reply)) { githubClient, hits, _ ->
            assertThatThrownBy { githubClient.countOpenDependabotAlerts("t", "owner", "repo") }
                .isInstanceOf(GithubAppClientService.GithubRateLimitedException::class.java)
            assertThat(hits.get()).isEqualTo(1)
        }
    }

    @Test
    fun `retry-after within 30 seconds is honoured once and then succeeds`() {
        val limited = StubReply(403, """{"message":"secondary rate limit"}""", mapOf("retry-after" to "2"))
        withAlertsServer(listOf(limited, StubReply(200, oneHigh))) { githubClient, hits, _ ->
            val counts = githubClient.countOpenDependabotAlerts("t", "owner", "repo")
            assertThat(counts.outcome).isEqualTo(GithubResponseClass.OK)
            assertThat(counts.high).isEqualTo(1)
            assertThat(hits.get()).isEqualTo(2)
        }
    }

    @Test
    fun `retry-after beyond 30 seconds or a second limit stops the run without sleeping long`() {
        val tooLong = StubReply(429, "{}", mapOf("retry-after" to "120"))
        withAlertsServer(listOf(tooLong)) { githubClient, hits, _ ->
            assertThatThrownBy { githubClient.countOpenDependabotAlerts("t", "owner", "repo") }
                .isInstanceOf(GithubAppClientService.GithubRateLimitedException::class.java)
            assertThat(hits.get()).isEqualTo(1)
        }
        val short = StubReply(429, "{}", mapOf("retry-after" to "1"))
        withAlertsServer(listOf(short)) { githubClient, hits, _ ->
            assertThatThrownBy { githubClient.countOpenDependabotAlerts("t", "owner", "repo") }
                .isInstanceOf(GithubAppClientService.GithubRateLimitedException::class.java)
            assertThat(hits.get()).isEqualTo(2)
        }
    }

    @Test
    fun `404 and the disabled 403 message are DISABLED, other 403 is FORBIDDEN`() {
        withAlertsServer(listOf(StubReply(404, """{"message":"Not Found"}"""))) { githubClient, _, _ ->
            val counts = githubClient.countOpenDependabotAlerts("t", "owner", "repo")
            assertThat(counts.effectiveOutcome).isEqualTo(GithubResponseClass.DISABLED)
            assertThat(counts.disabled).isTrue()
        }
        val disabled = StubReply(403, """{"message":"Dependabot alerts are disabled for this repository."}""")
        withAlertsServer(listOf(disabled)) { githubClient, _, _ ->
            assertThat(githubClient.countOpenDependabotAlerts("t", "owner", "repo").effectiveOutcome)
                .isEqualTo(GithubResponseClass.DISABLED)
        }
        withAlertsServer(listOf(StubReply(403, """{"message":"Resource not accessible by integration"}"""))) { githubClient, _, _ ->
            val counts = githubClient.countOpenDependabotAlerts("t", "owner", "repo")
            assertThat(counts.effectiveOutcome).isEqualTo(GithubResponseClass.FORBIDDEN)
            assertThat(counts.alerts).isEmpty()
        }
    }

    @Test
    fun `server error is retried once and then reported as an error`() {
        withAlertsServer(listOf(StubReply(502), StubReply(200, oneHigh))) { githubClient, hits, _ ->
            assertThat(githubClient.countOpenDependabotAlerts("t", "owner", "repo").high).isEqualTo(1)
            assertThat(hits.get()).isEqualTo(2)
        }
        withAlertsServer(listOf(StubReply(500, "boom"))) { githubClient, hits, _ ->
            assertThatThrownBy { githubClient.countOpenDependabotAlerts("t", "owner", "repo") }
                .isInstanceOf(GithubAppClientService.GithubApiException::class.java)
            assertThat(hits.get()).isEqualTo(2)
        }
    }

    @Test
    fun `malformed or non-array body is an error`() {
        withAlertsServer(listOf(StubReply(200, "not json"))) { githubClient, _, _ ->
            assertThatThrownBy { githubClient.countOpenDependabotAlerts("t", "owner", "repo") }
                .isInstanceOf(GithubAppClientService.GithubApiException::class.java)
        }
        withAlertsServer(listOf(StubReply(200, """{"message":"x"}"""))) { githubClient, _, _ ->
            assertThatThrownBy { githubClient.countOpenDependabotAlerts("t", "owner", "repo") }
                .isInstanceOf(GithubAppClientService.GithubApiException::class.java)
        }
    }

    @Test
    fun `a Link next URL on a foreign host is refused and never requested`() {
        val foreignHits = AtomicInteger(0)
        val foreign = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        foreign.createContext("/") { exchange ->
            foreignHits.incrementAndGet()
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        foreign.start()
        try {
            val link = "<http://127.0.0.1:${foreign.address.port}/repos/owner/repo/dependabot/alerts?after=X>; rel=\"next\""
            withAlertsServer(listOf(StubReply(200, oneHigh, mapOf("Link" to link)))) { githubClient, hits, _ ->
                assertThatThrownBy { githubClient.countOpenDependabotAlerts("t", "owner", "repo") }
                    .isInstanceOf(GithubAppClientService.GithubApiException::class.java)
                    .hasMessageContaining("different host")
                assertThat(hits.get()).isEqualTo(1)
            }
            assertThat(foreignHits.get()).isZero()
        } finally {
            foreign.stop(0)
        }
    }

    @Test
    fun `invalid owner or repository names are refused before any request`() {
        withAlertsServer(listOf(StubReply(200))) { githubClient, hits, _ ->
            listOf("a/b" to "repo", "own er" to "repo", "-lead" to "repo", "owner" to ".", "owner" to "..", "owner" to "a/../b", "owner" to "re po")
                .forEach { (ownerName, repoName) ->
                    assertThatThrownBy { githubClient.countOpenDependabotAlerts("t", ownerName, repoName) }
                        .isInstanceOf(GithubAppClientService.GithubApiException::class.java)
                }
            assertThat(hits.get()).isZero()
            assertThatThrownBy { githubClient.fetchPublicEmail("t", "../x") }.isInstanceOf(IllegalArgumentException::class.java)
        }
    }
}
