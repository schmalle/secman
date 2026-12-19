package com.secman.service

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.net.InetAddress
import java.util.stream.Stream

/** Classifier table, name and link rules and the API host policy (no DNS, resolver injected). */
class GithubApiSafetyTest {

    // ------------------------------------------------------------------
    // Classifier: the normative table of design section 4.2
    // ------------------------------------------------------------------

    companion object {
        /** status, x-ratelimit-remaining, retry-after, message, expected class. */
        @JvmStatic
        fun responseTable(): Stream<Arguments> = Stream.of(
            Arguments.of(200, null, null, null, GithubResponseClass.OK),
            Arguments.of(204, null, null, null, GithubResponseClass.OK),
            Arguments.of(429, null, null, null, GithubResponseClass.RATE_LIMITED),
            Arguments.of(429, "5", "10", null, GithubResponseClass.RATE_LIMITED),
            Arguments.of(403, "0", null, "rate limit exceeded", GithubResponseClass.RATE_LIMITED),
            Arguments.of(403, "12", "30", "secondary rate limit", GithubResponseClass.RATE_LIMITED),
            Arguments.of(403, null, "5", null, GithubResponseClass.RATE_LIMITED),
            Arguments.of(404, null, null, "Not Found", GithubResponseClass.DISABLED),
            Arguments.of(403, "10", null, "Dependabot alerts are disabled for this repository.", GithubResponseClass.DISABLED),
            Arguments.of(403, "10", null, "Resource not accessible by integration", GithubResponseClass.FORBIDDEN),
            Arguments.of(403, null, null, null, GithubResponseClass.FORBIDDEN),
            Arguments.of(401, null, null, "Bad credentials", GithubResponseClass.ERROR),
            Arguments.of(422, null, null, null, GithubResponseClass.ERROR),
            Arguments.of(500, null, null, null, GithubResponseClass.ERROR),
            Arguments.of(502, null, null, null, GithubResponseClass.ERROR),
            Arguments.of(503, null, null, null, GithubResponseClass.ERROR),
            Arguments.of(301, null, null, null, GithubResponseClass.ERROR)
        )
    }

    @ParameterizedTest(name = "[{index}] status={0} remaining={1} retryAfter={2} -> {4}")
    @MethodSource("responseTable")
    fun `classifier follows the response table`(
        status: Int, remaining: String?, retryAfter: String?, message: String?, expected: GithubResponseClass
    ) {
        assertThat(GithubResponseClassifier.classify(status, remaining, retryAfter, message)).isEqualTo(expected)
    }

    // ------------------------------------------------------------------
    // Names and links
    // ------------------------------------------------------------------

    @Test
    fun `owner and repo names follow the normative patterns`() {
        listOf("octo", "octo-cat", "a1", "9lives", "jdoe_corp").forEach { assertThat(GithubNames.isValidOwner(it)).isTrue() }
        listOf("", "-x", "_x", "a b", "a/b", "a..b", "../x", "a%2fb").forEach { assertThat(GithubNames.isValidOwner(it)).isFalse() }
        listOf("repo", "re_po", "re.po", "-repo", ".github", "a-b_c.d").forEach { assertThat(GithubNames.isValidRepo(it)).isTrue() }
        listOf("", ".", "..", "a b", "a/b", "re?po", "a#b").forEach { assertThat(GithubNames.isValidRepo(it)).isFalse() }
        assertThat(GithubNames.encodeSegment("a b")).isEqualTo("a%20b")
        assertThat(GithubNames.encodeSegment("repo.name")).isEqualTo("repo.name")
    }

    @Test
    fun `same origin compares scheme host and effective port`() {
        val base = "https://api.github.com"
        assertThat(GithubUrls.sameOrigin(base, "https://api.github.com/repos/o/r/dependabot/alerts?after=1")).isTrue()
        assertThat(GithubUrls.sameOrigin(base, "https://API.GITHUB.COM:443/x")).isTrue()
        assertThat(GithubUrls.sameOrigin(base, "http://api.github.com/x")).isFalse()
        assertThat(GithubUrls.sameOrigin(base, "https://evil.example.com/x")).isFalse()
        assertThat(GithubUrls.sameOrigin(base, "https://api.github.com:8443/x")).isFalse()
        assertThat(GithubUrls.sameOrigin(base, "https://api.github.com.evil.example/x")).isFalse()
        assertThat(GithubUrls.sameOrigin(base, "https://user@evil.example/x")).isFalse()
        assertThat(GithubUrls.sameOrigin(base, "not a url")).isFalse()
        assertThat(GithubUrls.sameOrigin("https://ghe.corp.example/api/v3", "https://ghe.corp.example/api/v3/x")).isTrue()
    }

    // ------------------------------------------------------------------
    // Host policy (resolver injected, no DNS)
    // ------------------------------------------------------------------

    private fun policy(allowed: String, private: String = "", ip: String = "140.82.112.5"): GithubApiHostPolicy =
        GithubApiHostPolicy(allowed, private).also {
            it.resolver = { _ -> arrayOf(InetAddress.getByName(ip)) }
        }

    @Test
    fun `default allowlist accepts api github com and rejects other hosts`() {
        val hostPolicy = policy("api.github.com")
        assertThat(hostPolicy.validate("https://api.github.com").host).isEqualTo("api.github.com")
        assertThatThrownBy { hostPolicy.validate("https://ghe.corp.example/api/v3") }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("allowed-hosts")
    }

    @Test
    fun `https only and no credentials, port, fragment or query`() {
        val hostPolicy = policy("api.github.com,ghe.corp.example")
        listOf(
            "http://api.github.com", "ftp://api.github.com", "api.github.com",
            "https://user:pw@api.github.com", "https://api.github.com:8443",
            "https://api.github.com#frag", "https://api.github.com/api/v3?x=1"
        ).forEach { url ->
            assertThatThrownBy { hostPolicy.validate(url) }.isInstanceOf(IllegalArgumentException::class.java)
        }
    }

    @Test
    fun `tenant and GHES hosts are plain allowlist entries and the api v3 path is accepted`() {
        val hostPolicy = policy("api.github.com, api.tenant.ghe.com ,ghe.corp.example")
        assertThat(hostPolicy.validate("https://api.tenant.ghe.com").host).isEqualTo("api.tenant.ghe.com")
        assertThat(hostPolicy.validate("https://GHE.corp.example/api/v3").path).isEqualTo("/api/v3")
    }

    @Test
    fun `private addresses need the host in the private list as well`() {
        val internal = "10.1.2.3"
        assertThatThrownBy { policy("ghe.corp.example", ip = internal).validate("https://ghe.corp.example/api/v3") }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("non-public")
        assertThat(
            policy("ghe.corp.example", "ghe.corp.example", internal).validate("https://ghe.corp.example/api/v3").host
        ).isEqualTo("ghe.corp.example")
        // listed as private but not allowed: still refused
        assertThatThrownBy { policy("api.github.com", "ghe.corp.example", internal).validate("https://ghe.corp.example/api/v3") }
            .isInstanceOf(IllegalArgumentException::class.java)
        // another allowed host does not inherit the opt-in
        assertThatThrownBy {
            policy("api.github.com,ghe.corp.example", "ghe.corp.example", internal).validate("https://api.github.com")
        }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `private opt-in never admits link-local or metadata addresses`() {
        listOf("169.254.169.254", "0.0.0.0", "224.0.0.1", "fe80::1").forEach { ip ->
            assertThatThrownBy { policy("ghe.corp.example", "ghe.corp.example", ip).validate("https://ghe.corp.example") }
                .isInstanceOf(IllegalArgumentException::class.java)
        }
    }

    @Test
    fun `one private answer among public ones rejects a non-private host and unresolved hosts are rejected`() {
        val mixed = GithubApiHostPolicy("api.github.com", "").also {
            it.resolver = { _ -> arrayOf(InetAddress.getByName("140.82.112.5"), InetAddress.getByName("127.0.0.1")) }
        }
        assertThatThrownBy { mixed.validate("https://api.github.com") }.isInstanceOf(IllegalArgumentException::class.java)
        val unresolved = GithubApiHostPolicy("api.github.com", "").also {
            it.resolver = { _ -> throw java.net.UnknownHostException("nope") }
        }
        assertThatThrownBy { unresolved.validate("https://api.github.com") }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("resolved")
    }

    @Test
    fun `requireAllowed reports a rejected url as configuration state`() {
        assertThatThrownBy { policy("api.github.com").requireAllowed("https://evil.example") }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("rejected")
    }
}
