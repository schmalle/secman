package com.secman.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

/** Column detection, limits and delegation of the identity link CSV parser. */
class CSVGithubIdentityLinkParserTest {

    private val identities = mockk<GithubIdentityLinkService>()
    private val parser = CSVGithubIdentityLinkParser(identities)

    private fun csv(content: String): File = Files.createTempFile("identity_test_", ".csv").toFile().also {
        it.writeText(content)
        it.deleteOnExit()
    }

    @Test
    fun `reads instance, login and email in any column order and with a BOM or semicolons`() {
        val rows = slot<List<GithubIdentityRow>>()
        every { identities.importRows(capture(rows), "admin", GithubIdentityLinkService.MAX_CSV_ROWS) } returns GithubIdentityImportResult(2, 0, 0, emptyList())

        val result = parser.parse(csv("\uFEFFemail;login;instance\njane@corp.example;jdoe;github.com\nbob@corp.example;bob;ghe.corp.example\n"), "admin")

        assertThat(result.created).isEqualTo(2)
        assertThat(rows.captured).containsExactly(
            GithubIdentityRow("github.com", "jdoe", "jane@corp.example"), GithubIdentityRow("ghe.corp.example", "bob", "bob@corp.example")
        )
    }

    @Test
    fun `a missing column or an empty file is refused`() {
        assertThatThrownBy { parser.parse(csv("login,email\njdoe,j@corp.example\n"), "admin") }.hasMessageContaining("instance")
        assertThatThrownBy { parser.parse(csv(""), "admin") }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `more than five thousand rows are refused before anything is stored`() {
        val body = buildString {
            append("instance,login,email\n")
            repeat(5001) { append("github.com,u$it,u$it@corp.example\n") }
        }
        assertThatThrownBy { parser.parse(csv(body), "admin") }.hasMessageContaining("5000")
    }
}
