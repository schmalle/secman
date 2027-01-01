package com.secman.service.awsip

import java.net.Inet4Address
import java.net.InetAddress

/** Strict literal parsing of public IP addresses; never resolves a name. */
object PublicAddress {
    private val IPV4 = Regex("(0|[1-9]\\d{0,2})(\\.(0|[1-9]\\d{0,2})){3}")
    private val IPV6_CHARS = Regex("[0-9a-fA-F:.]+")

    /** Address and prefix length of every range that is not publicly routable. */
    private val SPECIAL_V4 = listOf(
        "0.0.0.0" to 8, "10.0.0.0" to 8, "100.64.0.0" to 10, "127.0.0.0" to 8, "169.254.0.0" to 16,
        "172.16.0.0" to 12, "192.0.0.0" to 24, "192.0.2.0" to 24, "192.168.0.0" to 16, "198.18.0.0" to 15,
        "198.51.100.0" to 24, "203.0.113.0" to 24, "224.0.0.0" to 4, "240.0.0.0" to 4,
    )
    private val SPECIAL_V6 = listOf("2001::" to 23, "2001:db8::" to 32, "3fff::" to 20)
    private val GLOBAL_V6 = "2000::" to 3

    /** Why a literal was or was not accepted. */
    sealed interface Result
    /** A public address in canonical form. */
    data class Public(val canonical: String) : Result
    /** Not a strict literal. */
    data object Invalid : Result
    /** A literal outside the public space. */
    data object NotPublic : Result

    /** Canonical form is what the register compares. */
    fun parse(literal: String): Result {
        val v6 = ':' in literal
        if (if (v6) !IPV6_CHARS.matches(literal) else !IPV4.matches(literal)) return Invalid
        val address = try { InetAddress.ofLiteral(literal) } catch (_: IllegalArgumentException) { return Invalid }
        // A v4-mapped literal parses as IPv4 and is never a public address of its own.
        if (v6 && address is Inet4Address) return NotPublic
        val bytes = address.address
        val public = if (v6) inRange(bytes, GLOBAL_V6) && SPECIAL_V6.none { inRange(bytes, it) }
        else SPECIAL_V4.none { inRange(bytes, it) }
        if (!public) return NotPublic
        return Public(if (v6) compress(bytes) else address.hostAddress)
    }

    private fun inRange(bytes: ByteArray, range: Pair<String, Int>): Boolean {
        val network = InetAddress.ofLiteral(range.first).address
        return (0 until range.second).all { bit ->
            val mask = 0x80 shr (bit % 8)
            (bytes[bit / 8].toInt() and mask) == (network[bit / 8].toInt() and mask)
        }
    }

    /** RFC 5952: lower case, no leading zeros, the first longest run of two or more zero groups as `::`. */
    private fun compress(bytes: ByteArray): String {
        val groups = (0 until 8).map { ((bytes[2 * it].toInt() and 0xff) shl 8) or (bytes[2 * it + 1].toInt() and 0xff) }
        var start = -1
        var length = 1
        var run = 0
        groups.forEachIndexed { index, group ->
            run = if (group == 0) run + 1 else 0
            if (run > length) { length = run; start = index - run + 1 }
        }
        fun join(part: List<Int>) = part.joinToString(":") { Integer.toHexString(it) }
        if (start < 0) return join(groups)
        return join(groups.subList(0, start)) + "::" + join(groups.subList(start + length, 8))
    }
}
