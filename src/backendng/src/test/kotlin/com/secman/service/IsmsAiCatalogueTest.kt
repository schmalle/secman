package com.secman.service

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** Document catalogue loading and validation. */
class IsmsAiCatalogueTest {
    private val catalogue = IsmsAiCatalogue()

    @Test
    fun `the resource loads with unique codes and document codes`() {
        val entries = catalogue.entries
        assertThat(entries.size).isBetween(28, 45)
        assertThat(entries.map { it.code }).doesNotHaveDuplicates()
        assertThat(entries.map { it.docCode }).doesNotHaveDuplicates()
        assertThat(entries).allSatisfy {
            assertThat(it.title).isNotBlank()
            assertThat(it.purpose).isNotBlank()
            assertThat(it.docCode).matches("^[A-Za-z0-9._-]{1,40}$")
        }
    }

    @Test
    fun `the mandatory documented information of ISO 27001 is present`() {
        val mandatoryClauses = catalogue.entries.filter { it.mandatory }.map { it.clause }
        assertThat(mandatoryClauses).contains("4.3", "5.2", "6.1.2", "6.1.3", "6.1.3 d", "6.2", "7.2", "8.1", "9.1", "9.2", "9.3", "10.2")
        assertThat(catalogue.entries.filterNot { it.mandatory }).isNotEmpty()
    }

    @Test
    fun `entries can be found by code and by document code`() {
        assertThat(catalogue.find("infosec-policy")?.clause).isEqualTo("5.2")
        assertThat(catalogue.findByDocCode(catalogue.find("access-control-policy")!!.docCode)?.code).isEqualTo("access-control-policy")
        assertThat(catalogue.find("nope")).isNull()
    }

    @Test
    fun `a malformed catalogue is refused`() {
        val header = "code\tdocCode\tdocType\tclause\tmandatory\ttitle\tpurpose\n"
        assertThatThrownBy { IsmsAiCatalogue.parse(header + "a\tD-1\tPOLICY\t5.2\ttrue\tT") }.isInstanceOf(IllegalStateException::class.java)
        assertThatThrownBy {
            IsmsAiCatalogue.parse(header + "a\tD-1\tPOLICY\t5.2\ttrue\tT\tP\na\tD-2\tPOLICY\t5.2\ttrue\tT\tP")
        }.isInstanceOf(IllegalStateException::class.java)
    }
}
