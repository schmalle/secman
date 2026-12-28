package com.secman.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Instant

/** Unit tests for the derived ticket key and the list columns of [CyberdefTicket]. */
class CyberdefTicketTest {
    private fun ticket(id: Long? = 42, createdAt: Instant = Instant.parse("2026-03-01T10:00:00Z")) =
        CyberdefTicket(id = id, createdAt = createdAt)

    @Test
    fun `the key is the UTC year and the id padded to six digits`() {
        assertThat(ticket(42).ticketKey).isEqualTo("CD-2026-000042")
        assertThat(CyberdefTicket.keyOf(1, Instant.parse("2026-03-01T10:00:00Z"))).isEqualTo("CD-2026-000001")
        assertThat(CyberdefTicket.keyOf(999_999, Instant.parse("2026-03-01T10:00:00Z"))).isEqualTo("CD-2026-999999")
    }

    @Test
    fun `an id of more than six digits is not truncated`() {
        assertThat(CyberdefTicket.keyOf(1_234_567, Instant.parse("2026-03-01T10:00:00Z"))).isEqualTo("CD-2026-1234567")
        assertThat(CyberdefTicket.idFromKey("CD-2026-1234567")).isEqualTo(1_234_567L)
    }

    @Test
    fun `the year is taken in UTC at the year boundary`() {
        assertThat(CyberdefTicket.keyOf(5, Instant.parse("2026-12-31T23:59:59Z"))).isEqualTo("CD-2026-000005")
        assertThat(CyberdefTicket.keyOf(5, Instant.parse("2027-01-01T00:00:00Z"))).isEqualTo("CD-2027-000005")
        assertThat(CyberdefTicket.keyOf(5, Instant.parse("2026-12-31T23:59:59.999999999Z"))).isEqualTo("CD-2026-000005")
    }

    @Test
    fun `a ticket without an id has no key`() {
        assertThat(ticket(id = null).ticketKey).isNull()
    }

    @Test
    fun `a key round-trips to its id in any case and with surrounding whitespace`() {
        assertThat(CyberdefTicket.idFromKey("CD-2026-000042")).isEqualTo(42L)
        assertThat(CyberdefTicket.idFromKey("cd-2026-000042")).isEqualTo(42L)
        assertThat(CyberdefTicket.idFromKey("  Cd-2026-000042\n")).isEqualTo(42L)
    }

    @ParameterizedTest
    @ValueSource(strings = [
        "", "   ", "garbage", "CD-2026-42", "CD-2026-00004", "CD-26-000042", "CD-20260-000042", "XX-2026-000042",
        "CD-2026-000042x", "CD-2026-000042; DROP TABLE x", "CD-2026-00004a", "CD 2026 000042", "CD-2026--00042", "CD-2026-0000 42",
        "CD-2026-000042\nCD-2026-000043", "CD-2026-９９９９９９"
    ])
    fun `anything that is not a key yields no id`(text: String) {
        assertThat(CyberdefTicket.idFromKey(text)).isNull()
    }

    @Test
    fun `an id too large for a long yields no id instead of throwing`() {
        assertThat(CyberdefTicket.idFromKey("CD-2026-99999999999999999999")).isNull()
        assertThat(CyberdefTicket.idFromKey("CD-2026-9223372036854775807")).isEqualTo(Long.MAX_VALUE)
    }

    @Test
    fun `cves are split on commas and blanks are dropped`() {
        assertThat(ticket().apply { cveIds = "CVE-2026-1111,,CVE-2026-2222," }.cveList()).containsExactly("CVE-2026-1111", "CVE-2026-2222")
        assertThat(ticket().apply { cveIds = " , " }.cveList()).isEmpty()
        assertThat(ticket().apply { cveIds = null }.cveList()).isEmpty()
    }

    @Test
    fun `references are split on newlines and blank lines are dropped`() {
        val withBlanks = ticket().apply { referenceUrls = "https://a.example.test/x\n\n  \nhttps://b.example.test/y\n" }

        assertThat(withBlanks.referenceList()).containsExactly("https://a.example.test/x", "https://b.example.test/y")
        assertThat(ticket().apply { referenceUrls = null }.referenceList()).isEmpty()
        assertThat(ticket().apply { referenceUrls = "" }.referenceList()).isEmpty()
    }
}
