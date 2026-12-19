package com.secman.service

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** Strictness of the one control on the public webhook endpoint: header shape, HMAC over the exact bytes, constant-time compare. */
class GithubWebhookSignatureTest {

    private val secret = "fake-${java.util.UUID.randomUUID()}"
    private val body = """{"action":"created","repository":{"id":42}}""".toByteArray()

    @Test
    fun `a signature made with the secret over the exact body verifies`() {
        assertThat(GithubWebhookSignature.verify(secret, body, GithubWebhookSignature.headerFor(secret, body))).isTrue()
    }

    @Test
    fun `GitHub's documented sample verifies`() {
        // The example from GitHub's "Validating webhook deliveries" page.
        val header = "sha256=757107ea0eb2509fc211221cce984b8a37570b6d7586c22c46f4379c8b043e17"
        assertThat(GithubWebhookSignature.verify("It's a Secret to Everybody", "Hello, World!".toByteArray(), header)).isTrue()
    }

    @Test
    fun `upper-case hex digits are accepted`() {
        val header = GithubWebhookSignature.headerFor(secret, body)
        val upper = "sha256=" + header.removePrefix("sha256=").uppercase()
        assertThat(GithubWebhookSignature.verify(secret, body, upper)).isTrue()
    }

    @Test
    fun `a different secret does not verify`() {
        assertThat(GithubWebhookSignature.verify("another-secret", body, GithubWebhookSignature.headerFor(secret, body))).isFalse()
    }

    @Test
    fun `changing one byte of the body breaks the signature`() {
        val header = GithubWebhookSignature.headerFor(secret, body)
        val tampered = body.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        assertThat(GithubWebhookSignature.verify(secret, tampered, header)).isFalse()
        assertThat(GithubWebhookSignature.verify(secret, body + 0x20, header)).isFalse()
    }

    @Test
    fun `a missing header does not verify`() {
        assertThat(GithubWebhookSignature.verify(secret, body, null)).isFalse()
        assertThat(GithubWebhookSignature.verify(secret, body, "")).isFalse()
    }

    @Test
    fun `malformed headers do not verify`() {
        val good = GithubWebhookSignature.headerFor(secret, body)
        val digest = good.removePrefix("sha256=")
        listOf(
            "sha1=$digest",
            "SHA256=$digest",
            digest,
            "sha256=",
            "sha256=${digest.dropLast(2)}",
            "sha256=${digest}00",
            "sha256=${digest.dropLast(1)}g",
            " $good",
            "$good ",
            "sha256= ${digest.drop(1)}"
        ).forEach { assertThat(GithubWebhookSignature.verify(secret, body, it)).describedAs(it).isFalse() }
    }

    @Test
    fun `a blank secret never verifies, not even a correct signature of another key`() {
        assertThat(GithubWebhookSignature.verify(null, body, GithubWebhookSignature.headerFor("x", body))).isFalse()
        assertThat(GithubWebhookSignature.verify("  ", body, GithubWebhookSignature.headerFor("  ", body))).isFalse()
    }

    @Test
    fun `the digests are compared with MessageDigest isEqual and not with equals`() {
        val source = listOf(
            Path.of("src/main/kotlin/com/secman/service/GithubWebhookSignature.kt"),
            Path.of("src/backendng/src/main/kotlin/com/secman/service/GithubWebhookSignature.kt")
        ).firstOrNull { Files.exists(it) }
        if (source == null) return
        val code = Files.readString(source).lines().filterNot { it.trim().startsWith("*") || it.trim().startsWith("//") }.joinToString("\n")
        assertThat(code).contains("MessageDigest.isEqual(expected, provided)")
        assertThat(code).doesNotContain("contentEquals").doesNotContain("expected == provided").doesNotContain("expected.equals")
    }
}
