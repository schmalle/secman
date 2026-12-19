package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/** The owner-evidence collectors against a stub GitHub API: parsing, precedence, pinning and degradation. */
class GithubEvidenceClientTest {

    private lateinit var server: HttpServer
    private val requests = CopyOnWriteArrayList<String>()
    private val settings = GithubOwnerDiscoverySettings(true, "owner-email,security-contact", "", 180, 3, "", 7, 180, 2048, 500)
    private val client = GithubEvidenceClient(GithubAppClientService(ObjectMapper()), settings)
    private lateinit var base: String

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
    }

    @AfterEach
    fun stop() = server.stop(0)

    private fun route(path: String, status: Int = 200, body: String = "[]", link: String? = null) {
        server.createContext(path) { ex: HttpExchange ->
            requests.add(ex.requestURI.toString())
            link?.let { ex.responseHeaders.add("Link", it) }
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) }
            ex.close()
        }
    }

    private fun ctx() = EvidenceContext("token", base)

    private fun file(text: String, size: Int = text.length) =
        """{"type":"file","encoding":"base64","size":$size,"content":"${Base64.getMimeEncoder().encodeToString(text.toByteArray())}"}"""

    @Test
    fun `custom property values map strings, nulls and arrays`() {
        route("/repos/acme/payments/properties/values", body = """[{"property_name":"owner-email","value":"a@corp.example"},{"property_name":"tags","value":["x","y"]},{"property_name":"empty","value":null}]""")
        val result = client.customProperties(ctx(), "acme", "payments")
        assertThat(result.values).containsEntry("owner-email", "a@corp.example").containsEntry("tags", "x,y").containsEntry("empty", null)
        assertThat(result.forbidden).isFalse()
    }

    @Test
    fun `custom properties 404 means none defined and 403 means forbidden and is noted`() {
        route("/repos/acme/none/properties/values", status = 404, body = """{"message":"Not Found"}""")
        route("/repos/acme/locked/properties/values", status = 403, body = """{"message":"Resource not accessible by integration"}""")
        val context = ctx()
        assertThat(client.customProperties(context, "acme", "none")).isEqualTo(PropertyEvidence())
        assertThat(client.customProperties(context, "acme", "locked").forbidden).isTrue()
        assertThat(context.notes.missingPermission).containsExactly("custom-properties")
    }

    @Test
    fun `CODEOWNERS uses the first existing location and does not read the later ones`() {
        route("/repos/acme/payments/contents/.github/CODEOWNERS", status = 404, body = """{"message":"Not Found"}""")
        route("/repos/acme/payments/contents/CODEOWNERS", body = file("* dev@corp.example\n"))
        route("/repos/acme/payments/contents/docs/CODEOWNERS", body = file("* other@corp.example\n"))

        val found = client.codeowners(ctx(), "acme", "payments", "main")

        assertThat(found?.path).isEqualTo("CODEOWNERS")
        assertThat(found?.text).isEqualTo("* dev@corp.example\n")
        assertThat(requests.filter { it.contains("docs/CODEOWNERS") }).isEmpty()
        assertThat(requests.first { it.contains("CODEOWNERS") }).endsWith("?ref=main")
    }

    @Test
    fun `a CODEOWNERS file above the size cap is skipped and noted`() {
        route("/repos/acme/big/contents/.github/CODEOWNERS", body = file("x", size = 100_000))
        val context = ctx()
        assertThat(client.codeowners(context, "acme", "big", null)).isNull()
        assertThat(context.notes.errors).contains("codeowners-too-large")
    }

    @Test
    fun `a missing Contents permission gives no CODEOWNERS and is noted without the body`() {
        route("/repos/acme/x/contents/.github/CODEOWNERS", status = 403, body = """{"message":"secret detail"}""")
        val context = ctx()
        assertThat(client.codeowners(context, "acme", "x", "main")).isNull()
        assertThat(context.notes.missingPermission).containsExactly("codeowners")
    }

    @Test
    fun `admin collaborators follow a same-origin Link and never a foreign one`() {
        server.createContext("/repos/acme/payments/collaborators") { ex ->
            requests.add(ex.requestURI.toString())
            val second = (ex.requestURI.query ?: "").contains("page=2")
            val body = if (second) """[{"login":"bob","id":2}]""" else """[{"login":"Alice","id":1}]"""
            if (!second) ex.responseHeaders.add("Link", "<$base/repos/acme/payments/collaborators?page=2>; rel=\"next\"")
            ex.sendResponseHeaders(200, body.length.toLong())
            ex.responseBody.use { it.write(body.toByteArray()) }
        }
        assertThat(client.adminCollaborators(ctx(), "acme", "payments").map { it.login }).containsExactly("Alice", "bob")

        route("/repos/acme/evil/collaborators", body = """[{"login":"a","id":1}]""", link = "<https://attacker.example/x?page=2>; rel=\"next\"")
        assertThat(client.adminCollaborators(ctx(), "acme", "evil")).hasSize(1)
        assertThat(requests.none { it.contains("attacker") }).isTrue()
    }

    @Test
    fun `teams with access are reported as org slash slug with their permission`() {
        route("/repos/Acme/payments/teams", body = """[{"slug":"Platform","permission":"admin"},{"slug":"readers","permission":"pull"},{"slug":"bad slug","permission":"admin"}]""")
        assertThat(client.teamsWithAccess(ctx(), "Acme", "payments"))
            .containsExactly(TeamPermission("acme/platform", "admin"), TeamPermission("acme/readers", "pull"))
    }

    @Test
    fun `an unreadable teams answer is a missing permission and does not fail`() {
        route("/repos/acme/payments/teams", status = 403, body = "{}")
        val context = ctx()
        assertThat(client.teamsWithAccess(context, "acme", "payments")).isEmpty()
        assertThat(context.notes.missingPermission).containsExactly("teams")
    }

    @Test
    fun `a server error is noted as an error`() {
        route("/repos/acme/payments/collaborators", status = 500, body = "{}")
        val context = ctx()
        assertThat(client.adminCollaborators(context, "acme", "payments")).isEmpty()
        assertThat(context.notes.errors).containsExactly("collaborators")
    }

    @Test
    fun `team maintainers are read with role maintainer`() {
        route("/orgs/acme/teams/platform/members", body = """[{"login":"carol","id":3}]""")
        assertThat(client.teamMaintainers(ctx(), "acme", "platform")).containsExactly(GhUser("carol", 3))
        assertThat(requests.single()).contains("role=maintainer")
    }

    @Test
    fun `commits are parsed with committer, verification and bot flags`() {
        route(
            "/repos/acme/payments/commits",
            body = """[
              {"sha":"a1","author":{"login":"alice","type":"User"},"committer":{"login":"alice","id":1001},
               "commit":{"committer":{"date":"2026-12-14T06:00:00Z","email":"alice@corp.example"},"verification":{"verified":true,"reason":"valid"}}},
              {"sha":"a2","author":{"login":"x","type":"User"},"committer":null,
               "commit":{"committer":{"date":"2026-12-13T06:00:00Z","email":"x@corp.example"},"verification":{"verified":false,"reason":"unsigned"}}}
            ]"""
        )
        val commits = client.commits(ctx(), "acme", "payments", "main", Instant.parse("2026-06-01T00:00:00Z"), 3)

        assertThat(commits).hasSize(1)
        assertThat(commits[0]).extracting("committerLogin", "committerId", "verified", "verificationReason", "committerEmail")
            .containsExactly("alice", 1001L, true, "valid", "alice@corp.example")
        assertThat(requests.single()).contains("sha=main").contains("since=2026-06-01T00%3A00%3A00Z").contains("per_page=100")
    }

    @Test
    fun `commit paging stops at the configured page limit`() {
        server.createContext("/repos/acme/payments/commits") { ex ->
            requests.add(ex.requestURI.toString())
            ex.responseHeaders.add("Link", "<$base/repos/acme/payments/commits?n=${requests.size + 1}>; rel=\"next\"")
            ex.sendResponseHeaders(200, 2)
            ex.responseBody.use { it.write("[]".toByteArray()) }
        }
        client.commits(ctx(), "acme", "payments", null, Instant.now(), 2)
        assertThat(requests).hasSize(2)
    }

    @Test
    fun `SCIM users give login to primary e-mail and an unavailable endpoint degrades to nothing`() {
        route("/scim/v2/organizations/acme/Users", body = """{"totalResults":2,"Resources":[
            {"userName":"Jdoe","emails":[{"value":"j@x.example","primary":false},{"value":"jane@corp.example","primary":true}]},
            {"userName":"no-mail","emails":[]}]}""")
        assertThat(client.scimUsers(ctx(), "acme")).containsExactly(IdentityLinkRef("jdoe", "jane@corp.example", "SCIM"))

        route("/scim/v2/organizations/other/Users", status = 404, body = "{}")
        val context = ctx()
        assertThat(client.scimUsers(context, "other")).isEmpty()
        assertThat(context.notes.missingPermission).containsExactly("scim")
    }

    @Test
    fun `invalid owner and repository names never reach a URL`() {
        assertThatThrownBy { client.customProperties(ctx(), "acme", "..") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { client.adminCollaborators(ctx(), "ac me", "repo") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { client.teamMaintainers(ctx(), "acme", "../x") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(requests).isEmpty()
    }
}
