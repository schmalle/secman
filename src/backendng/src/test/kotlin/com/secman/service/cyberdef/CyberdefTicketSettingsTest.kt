package com.secman.service.cyberdef

import com.secman.domain.CyberdefSeverity
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration

/** Unit tests for the operator settings: SLA windows, override domains and link building. */
class CyberdefTicketSettingsTest {
    private fun settings(
        critical: Long = 2, high: Long = 7, medium: Long = 30, low: Long = 90, info: Long = 0,
        baseUrl: String = "https://secman.example.test", domains: String = "", reminder: Long = 7
    ) = CyberdefTicketSettings(critical, high, medium, low, info, false, false, 50, 600, baseUrl, domains, reminder)

    @Test
    fun `the production defaults give 2, 7, 30 and 90 days and no deadline for INFO`() {
        val settings = settings()

        assertThat(CyberdefSeverity.entries.map { settings.slaDays(it) }).containsExactly(2L, 7L, 30L, 90L, null)
        assertThat(settings.slaFor(CyberdefSeverity.CRITICAL)).isEqualTo(Duration.ofDays(2))
        assertThat(settings.slaFor(CyberdefSeverity.INFO)).isNull()
    }

    @Test
    fun `zero and negative day counts both mean no deadline`() {
        val settings = settings(critical = 0, high = -1, medium = -30, low = 1, info = 5)

        assertThat(settings.slaDays(CyberdefSeverity.CRITICAL)).isNull()
        assertThat(settings.slaFor(CyberdefSeverity.HIGH)).isNull()
        assertThat(settings.slaDays(CyberdefSeverity.MEDIUM)).isNull()
        assertThat(settings.slaFor(CyberdefSeverity.LOW)).isEqualTo(Duration.ofDays(1))
        assertThat(settings.slaDays(CyberdefSeverity.INFO)).isEqualTo(5L)
    }

    @Test
    fun `override domains are trimmed, lower-cased, stripped of a leading at sign and deduplicated`() {
        val settings = settings(domains = " @SOC.Example , corp.example,, soc.example ,@,  ")

        assertThat(settings.overrideAllowedDomains).containsExactlyInAnyOrder("soc.example", "corp.example")
    }

    @Test
    fun `an empty or blank override list allows no domain`() {
        assertThat(settings(domains = "").overrideAllowedDomains).isEmpty()
        assertThat(settings(domains = " , ,").overrideAllowedDomains).isEmpty()
    }

    @Test
    fun `ticket links drop any trailing slashes of the base url`() {
        val settings = settings(baseUrl = "https://secman.example.test///")

        assertThat(settings.ticketUrl(42)).isEqualTo("https://secman.example.test/security-tickets/42")
        assertThat(settings.ticketListUrl()).isEqualTo("https://secman.example.test/security-tickets")
        assertThat(settings(baseUrl = "http://localhost:4321").ticketUrl(7)).isEqualTo("http://localhost:4321/security-tickets/7")
    }

    @Test
    fun `the reminder interval is exposed as configured`() {
        assertThat(settings(reminder = 0).reminderIntervalDays).isZero()
        assertThat(settings(reminder = 14).reminderIntervalDays).isEqualTo(14L)
    }
}
