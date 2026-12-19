package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.GithubAppConfig
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

/** Installation enumeration, pins, token cache, organisation alert stream and permission reporting. */
class GithubMultiTenantClientTest {

    private val mapper = ObjectMapper()
    private val client = GithubAppClientService(mapper)

    /** A disposable RSA key generated at test time (never a real credential). */
    private val pem: String = run {
        val der = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private.encoded
        "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der) +
            "\n-----END PRIVATE KEY-----"
    }

    private fun install(id: Long, login: String, type: String = "Organization", suspended: Boolean = false,
                        permissions: Map<String, String> = emptyMap()) =
        GithubAppClientService.InstallationDto(id, login, type, "all", suspended, permissions)

    private val config = GithubAppConfig(id = 1, appId = "12345", privateKeyPem = "pem")
    private val installations = listOf(
        install(1, "Acme"), install(2, "corp-two"), install(3, "jdoe", "User"), install(4, "gone", suspended = true)
    )

    // ---------------- installation selection ----------------

    @Test
    fun `without a pin every active installation is selected and suspended ones are skipped`() {
        assertThat(client.selectInstallations(config, installations).map { it.installationId }).containsExactly(1, 2, 3)
    }

    @Test
    fun `an installation ID pin selects exactly that installation or fails loudly`() {
        assertThat(client.selectInstallations(config.copy(installationId = "2"), installations).map { it.installationId }).containsExactly(2)
        assertThatThrownBy { client.selectInstallations(config.copy(installationId = "99"), installations) }
            .isInstanceOf(GithubAppClientService.GithubApiException::class.java).hasMessageContaining("99")
    }

    @Test
    fun `an organization pin matches case-insensitively and reports the installed accounts when missing`() {
        assertThat(client.selectInstallations(config.copy(organization = "ACME"), installations).map { it.installationId }).containsExactly(1)
        assertThatThrownBy { client.selectInstallations(config.copy(organization = "nope"), installations) }
            .isInstanceOf(GithubAppClientService.GithubApiException::class.java).hasMessageContaining("Acme")
    }

    @Test
    fun `allowed organizations narrow the selection and apply on top of a pin`() {
        assertThat(client.selectInstallations(config.copy(allowedOrganizations = "acme,jdoe"), installations).map { it.installationId })
            .containsExactly(1, 3)
        assertThat(client.selectInstallations(config.copy(organization = "acme", allowedOrganizations = "corp-two"), installations))
            .isEmpty()
    }

    // ---------------- local GitHub stand-in ----------------

    private fun reply(exchange: HttpExchange, status: Int, body: String, headers: Map<String, String> = emptyMap()) {
        headers.forEach { (k, v) -> exchange.responseHeaders.add(k, v) }
        val bytes = body.toByteArray()
        exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) exchange.responseBody.use { it.write(bytes) } else exchange.close()
    }

    private fun <T> withServer(register: (HttpServer) -> Unit, block: (String) -> T): T {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        register(server)
        server.start()
        try {
            return block("http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `listInstallations pages through the App installations and parses account type and permissions`() {
        val page = AtomicInteger(0)
        withServer({ s ->
            s.createContext("/app/installations") { ex ->
                val requestNumber = page.incrementAndGet()
                val body = if (requestNumber == 1) {
                    val rows = (1..100).joinToString(",") { """{"id":$it,"account":{"login":"o$it","type":"Organization"},"permissions":{"metadata":"read"}}""" }
                    "[$rows]"
                } else {
                    """[{"id":500,"account":{"login":"jdoe","type":"User"},"repository_selection":"selected","suspended_at":"2026-01-01T00:00:00Z","permissions":{"vulnerability_alerts":"read","administration":"write"}}]"""
                }
                reply(ex, 200, body)
            }
        }) { base ->
            val result = client.listInstallations(config.copy(privateKeyPem = pem, apiBaseUrl = base))
            assertThat(result).hasSize(101)
            val user = result.last()
            assertThat(user.accountType).isEqualTo("User")
            assertThat(user.isOrganization).isFalse()
            assertThat(user.suspended).isTrue()
            assertThat(user.permissions).containsEntry("administration", "write")
            assertThat(page.get()).isEqualTo(2)
        }
    }

    @Test
    fun `installation tokens are cached per connection and installation`() {
        val hits = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()
        withServer({ s ->
            s.createContext("/app/installations/") { ex ->
                val installationId = ex.requestURI.path.split('/')[3]
                val issued = hits.computeIfAbsent(installationId) { AtomicInteger() }.incrementAndGet()
                reply(ex, 201, """{"token":"tok-$installationId-$issued","expires_at":"2099-01-01T00:00:00Z"}""")
            }
        }) { base ->
            val connectionA = config.copy(id = 1, privateKeyPem = pem, apiBaseUrl = base)
            val connectionB = config.copy(id = 2, appId = "999", privateKeyPem = pem, apiBaseUrl = base)

            assertThat(client.getInstallationToken(connectionA, "10")).isEqualTo("tok-10-1")
            assertThat(client.getInstallationToken(connectionA, "10")).isEqualTo("tok-10-1")
            assertThat(client.getInstallationToken(connectionA, "20")).isEqualTo("tok-20-1")
            // The same installation id under another connection is a different token.
            assertThat(client.getInstallationToken(connectionB, "10")).isEqualTo("tok-10-2")
            assertThat(client.getInstallationToken(connectionA, "20")).isEqualTo("tok-20-1")

            client.forgetConnection(1)
            assertThat(client.getInstallationToken(connectionA, "10")).isEqualTo("tok-10-3")
            assertThat(client.getInstallationToken(connectionB, "10")).isEqualTo("tok-10-2")
        }
    }

    private fun alertJson(number: Int, severity: String, repoId: Long) =
        """{"number":$number,"security_advisory":{"severity":"$severity"},"security_vulnerability":{},""" +
            """"dependency":{"package":{"name":"p$number","ecosystem":"npm"}},"repository":{"id":$repoId}}"""

    @Test
    fun `organization stream follows Link pagination and groups alerts by repository id`() {
        val hits = AtomicInteger(0)
        withServer({ s ->
            s.createContext("/orgs/acme/dependabot/alerts") { ex ->
                if (hits.incrementAndGet() == 1) {
                    val next = "<http://127.0.0.1:${ex.localAddress.port}/orgs/acme/dependabot/alerts?state=open&per_page=100&after=C1>; rel=\"next\""
                    reply(ex, 200, "[${alertJson(1, "critical", 10)},${alertJson(2, "high", 11)}]", mapOf("Link" to next))
                } else {
                    reply(ex, 200, "[${alertJson(3, "moderate", 10)},${alertJson(4, "low", 11)}]")
                }
            }
        }) { base ->
            val result = client.streamOrgAlerts("t", "acme", base)!!

            assertThat(hits.get()).isEqualTo(2)
            assertThat(result.byRepositoryId.keys).containsExactlyInAnyOrder(10L, 11L)
            val counts10 = GithubAppClientService.SeverityCounts.of(result.byRepositoryId.getValue(10))
            assertThat(listOf(counts10.critical, counts10.high, counts10.medium, counts10.low)).containsExactly(1, 0, 1, 0)
            val counts11 = GithubAppClientService.SeverityCounts.of(result.byRepositoryId.getValue(11))
            assertThat(listOf(counts11.critical, counts11.high, counts11.medium, counts11.low)).containsExactly(0, 1, 0, 1)
        }
    }

    @Test
    fun `organization stream answering 403 or 404 returns null so the caller reads per repository`() {
        listOf(403, 404).forEach { status ->
            withServer({ s -> s.createContext("/orgs/acme/dependabot/alerts") { ex -> reply(ex, status, """{"message":"x"}""") } }) { base ->
                assertThat(client.streamOrgAlerts("t", "acme", base)).isNull()
            }
        }
    }

    @Test
    fun `organization stream rate limit and server errors raise, a foreign next link is refused`() {
        withServer({ s ->
            s.createContext("/orgs/acme/dependabot/alerts") { ex -> reply(ex, 403, """{"message":"limit"}""", mapOf("x-ratelimit-remaining" to "0")) }
        }) { base ->
            assertThatThrownBy { client.streamOrgAlerts("t", "acme", base) }
                .isInstanceOf(GithubAppClientService.GithubRateLimitedException::class.java)
        }
        val foreignHits = AtomicInteger(0)
        withServer({ s -> s.createContext("/") { ex -> foreignHits.incrementAndGet(); reply(ex, 200, "[]") } }) { foreign ->
            withServer({ s ->
                s.createContext("/orgs/acme/dependabot/alerts") { ex ->
                    reply(ex, 200, "[${alertJson(1, "high", 10)}]", mapOf("Link" to "<$foreign/orgs/acme/dependabot/alerts?after=X>; rel=\"next\""))
                }
            }) { base ->
                assertThatThrownBy { client.streamOrgAlerts("t", "acme", base) }
                    .isInstanceOf(GithubAppClientService.GithubApiException::class.java).hasMessageContaining("different host")
            }
        }
        assertThat(foreignHits.get()).isZero()
        assertThatThrownBy { client.streamOrgAlerts("t", "ac/me", "https://api.github.com") }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `per-repository reads count critical high medium and low`() {
        val body = "[${listOf("critical", "high", "high", "medium", "low", "low", "low").mapIndexed { i, sev -> alertJson(i + 1, sev, 1) }.joinToString(",")}]"
        withServer({ s -> s.createContext("/repos/acme/web/dependabot/alerts") { ex -> reply(ex, 200, body) } }) { base ->
            val counts = client.countOpenDependabotAlerts("t", "acme", "web", base)
            assertThat(listOf(counts.critical, counts.high, counts.medium, counts.low)).containsExactly(1, 2, 1, 3)
            assertThat(counts.alerts).hasSize(7)
        }
    }

    @Test
    fun `dependabot enabled check maps 204 to true, 404 to false and 403 to unknown`() {
        val statuses = mapOf("on" to 204, "off" to 404, "denied" to 403)
        withServer({ s ->
            statuses.forEach { (repo, status) ->
                s.createContext("/repos/acme/$repo/vulnerability-alerts") { ex -> reply(ex, status, if (status == 204) "" else """{"message":"x"}""") }
            }
        }) { base ->
            assertThat(client.isDependabotEnabled("t", "acme", "on", base)).isTrue()
            assertThat(client.isDependabotEnabled("t", "acme", "off", base)).isFalse()
            assertThat(client.isDependabotEnabled("t", "acme", "denied", base)).isNull()
        }
    }

    @Test
    fun `connection test reports installations with granted, missing required and missing optional permissions`() {
        withServer({ s ->
            s.createContext("/app/installations") { ex ->
                reply(ex, 200, """[
                  {"id":1,"account":{"login":"acme","type":"Organization"},"permissions":{"metadata":"read","vulnerability_alerts":"read","contents":"read"}},
                  {"id":2,"account":{"login":"jdoe","type":"User"},"permissions":{"metadata":"read"}}
                ]""")
            }
        }) { base ->
            val report = client.testConnection(config.copy(privateKeyPem = pem, apiBaseUrl = base, allowedOrganizations = "acme"))

            val acme = report.first { it.accountLogin == "acme" }
            assertThat(acme.imported).isTrue()
            assertThat(acme.permissionsGranted).containsExactly("metadata:read", "vulnerability_alerts:read", "contents:read")
            assertThat(acme.permissionsMissing).isEmpty()
            assertThat(acme.optionalMissing).containsExactly("administration", "members")
            val user = report.first { it.accountLogin == "jdoe" }
            assertThat(user.imported).isFalse()
            assertThat(user.permissionsMissing).containsExactly("vulnerability_alerts")
            assertThat(user.optionalMissing).containsExactly("contents", "administration")
        }
    }

    @Test
    fun `permission helpers treat read write and admin as granted`() {
        assertThat(GithubPermissions.hasRead(mapOf("metadata" to "write"), "metadata")).isTrue()
        assertThat(GithubPermissions.hasRead(mapOf("metadata" to "none"), "metadata")).isFalse()
        assertThat(GithubPermissions.hasRead(emptyMap(), "metadata")).isFalse()
    }
}
