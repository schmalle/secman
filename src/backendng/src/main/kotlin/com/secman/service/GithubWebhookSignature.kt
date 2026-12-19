package com.secman.service

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Verification of GitHub's `X-Hub-Signature-256` header (HMAC-SHA256 over the exact raw body bytes).
 *
 * This is the only control on the public webhook endpoint, so the rules are strict: the header must be
 * `sha256=` plus exactly 64 hex digits (no other algorithm, no whitespace), the HMAC is computed over
 * the bytes as received, and the two digests are compared with [MessageDigest.isEqual], which does
 * not stop at the first differing byte.
 */
object GithubWebhookSignature {
    private const val PREFIX = "sha256="
    private const val HEX_LENGTH = 64
    private const val ALGORITHM = "HmacSHA256"

    /** The digest bytes of a well-formed header value, or null when it is missing or malformed. */
    fun parseHeader(header: String?): ByteArray? {
        if (header == null || header.length != PREFIX.length + HEX_LENGTH || !header.startsWith(PREFIX)) return null
        val hex = header.substring(PREFIX.length)
        if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        return ByteArray(HEX_LENGTH / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    /** HMAC-SHA256 of [body] under [secret]; also used on a decoy key so an unusable connection costs the same time. */
    fun hmac(secret: ByteArray, body: ByteArray): ByteArray {
        val mac = Mac.getInstance(ALGORITHM)
        mac.init(SecretKeySpec(secret, ALGORITHM))
        return mac.doFinal(body)
    }

    /** The header value GitHub would send for [body] signed with [secret]; used by tests and the example script's twin. */
    fun headerFor(secret: String, body: ByteArray): String =
        PREFIX + hmac(secret.toByteArray(Charsets.UTF_8), body).joinToString("") { "%02x".format(it) }

    /**
     * True when [header] is a well-formed signature of [body] under [secret]. A blank secret never
     * verifies, so a connection without a webhook secret cannot be reached by guessing.
     */
    fun verify(secret: String?, body: ByteArray, header: String?): Boolean {
        val provided = parseHeader(header)
        if (secret.isNullOrBlank() || provided == null) return false
        val expected = hmac(secret.toByteArray(Charsets.UTF_8), body)
        return MessageDigest.isEqual(expected, provided)
    }
}
