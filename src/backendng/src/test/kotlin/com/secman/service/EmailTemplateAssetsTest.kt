package com.secman.service

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Mail clients block remote images and show a broken-image box for a `cid:` part that is not
 * attached. Templates may therefore reference only the bundled logo, by CID.
 */
class EmailTemplateAssetsTest {

    private val templates = File("src/main/resources/email-templates")
        .listFiles { f -> f.extension == "html" }.orEmpty()

    private val remoteAsset = Regex("""(?:src\s*=|url\()\s*["']?\s*(?:https?:)?//""", RegexOption.IGNORE_CASE)
    private val cidRef = Regex("""cid:([A-Za-z0-9_.-]+)""")

    @Test
    fun `templates are found`() {
        assertThat(templates).isNotEmpty
    }

    @Test
    fun `no template loads a remote image or stylesheet asset`() {
        val offenders = templates.filter { remoteAsset.containsMatchIn(it.readText()) }.map { it.name }
        assertThat(offenders).isEmpty()
    }

    @Test
    fun `templates reference only the attached logo CID`() {
        val offenders = templates.filter { f ->
            cidRef.findAll(f.readText()).any { it.groupValues[1] != "secman-logo" }
        }.map { it.name }
        assertThat(offenders).isEmpty()
    }

    @Test
    fun `the logo resource exists`() {
        assertThat(javaClass.getResourceAsStream("/email-templates/SecManLogo.png")).isNotNull
    }
}
