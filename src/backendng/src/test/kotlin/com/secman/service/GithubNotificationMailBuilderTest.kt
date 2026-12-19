package com.secman.service

import com.secman.config.AppConfig
import com.secman.domain.GithubRepoDependabotAlert
import com.secman.domain.GithubRepository
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

/** The three mails render from the shared templates with every value escaped and links limited to https. */
class GithubNotificationMailBuilderTest {

    private val templates = EmailTemplateRenderer()
    private val builder = GithubNotificationMailBuilder(templates, AppConfig())
    private val now = Instant.parse("2026-12-19T10:00:00Z")

    private fun repo(name: String = "org/app", url: String? = "https://github.com/org/app") = GithubRepository(
        id = 1, githubRepoId = 1, githubInstance = "github.com", name = "app", owner = "org", fullName = name, htmlUrl = url,
        criticalCount = 1, highCount = 2, mediumCount = 3
    )

    private fun alert(number: Int, url: String?, pkg: String = "lodash") = GithubRepoDependabotAlert(
        id = number.toLong(), githubRepositoryId = 1, alertNumber = number, packageName = pkg, ecosystem = "npm", severity = "high",
        firstPatchedVersion = "4.17.21", htmlUrl = url, alertCreatedAt = now.minusSeconds(3 * 86400L)
    )

    private val facts = DigestFacts("first digest", 12, null, "CODEOWNERS")

    @Test
    fun `a digest fills every placeholder and links the alert and the repository page`() {
        val mail = builder.digest(repo(), listOf(alert(7, "https://github.com/org/app/security/dependabot/7")), "high", facts, now)

        assertThat(mail.subject).isEqualTo("[Dependabot] org/app: 1 critical, 2 high, 3 medium open alerts")
        assertThat(mail.text).contains("Open alerts at or above high: 3").contains("Oldest open critical alert: 12 days")
            .contains("HIGH     lodash (npm), fixed in 4.17.21, open 3 days  https://github.com/org/app/security/dependabot/7")
            .contains("Open the repository's Dependabot page: https://github.com/org/app/security/dependabot")
        assertThat(mail.html).contains("<a href=\"https://github.com/org/app/security/dependabot/7\">alert 7</a>")
        assertThat(mail.text + mail.html).doesNotContain("\${")
    }

    @Test
    fun `values are escaped in the html and links need the instance host over https`() {
        val evil = repo(name = "org/<script>alert(1)</script>", url = "javascript:alert(1)")
        val mail = builder.digest(
            evil,
            listOf(alert(1, "http://github.com/x"), alert(2, "https://evil.example/x"), alert(3, "https://github.com/a b"), alert(4, "javascript:1", pkg = "<img src=x onerror=1>")),
            "high", facts, now
        )

        assertThat(mail.html).doesNotContain("<script>").doesNotContain("<img").doesNotContain("javascript:").doesNotContain("evil.example")
        assertThat(mail.html).contains("&lt;script&gt;alert(1)&lt;/script&gt;").contains("&lt;img src=x onerror=1&gt;")
        assertThat(mail.html).doesNotContain("<a href=\"http://")
        assertThat(mail.text).doesNotContain("evil.example").doesNotContain("javascript:")
    }

    @Test
    fun `a value cannot inject another placeholder or a line break into a header line`() {
        val sneaky = repo(name = "org/\${instance}\nBcc: x@evil.example")
        val mail = builder.digest(sneaky, emptyList(), "high", facts, now)

        assertThat(mail.subject).doesNotContain("\n")
        assertThat(mail.text).contains("org/\${instance} Bcc: x@evil.example").doesNotContain("org/github.com")
        assertThat(mail.text).contains("  none")
    }

    @Test
    fun `new critical lists the alerts and the oversight mail escapes lines and links the SecMan page`() {
        val critical = builder.newCritical(repo(), listOf(alert(9, "https://github.com/org/app/security/dependabot/9")), "set by an administrator", now)
        assertThat(critical.subject).isEqualTo("[Dependabot] org/app: 1 new critical alert(s)")
        assertThat(critical.text).contains("1 critical alert(s) appeared since the last notice")

        val oversight = builder.oversight("SecMan GitHub repositories", mapOf(OversightSections.UNOWNED to listOf("org/<b>x</b> (github.com)"), OversightSections.NOT_IMPROVING to emptyList()), "https://secman.example.test/github-repos")
        assertThat(oversight.html).contains("<h3>Repositories without an owner</h3>").contains("org/&lt;b&gt;x&lt;/b&gt;").doesNotContain("Alerts not improving")
        assertThat(oversight.text).contains("  - org/<b>x</b> (github.com)").contains("https://secman.example.test/github-repos")
    }

    @Test
    fun `the dollar renderer is single pass, escapes values and fails on a missing value`() {
        assertThat(templates.renderDollar("a \${x} b \${y}", mapOf("x" to "\${y}", "y" to "<&>"), escape = true)).isEqualTo("a \${y} b &lt;&amp;&gt;")
        assertThat(templates.renderDollar("\${x}", mapOf("x" to "<"), mapOf("x" to "<tr/>"), escape = true)).isEqualTo("<tr/>")
        assertThatThrownBy { templates.renderDollar("\${missing}", emptyMap(), escape = false) }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `the templates are the same bytes as the secman_source ones when that checkout is present`() {
        val source = Path.of("..", "..", "extensions", "secman_source", "src", "secman", "dependabot", "templates")
        val here = Path.of("src", "main", "resources", "email-templates")
        if (!Files.isDirectory(source) || !Files.isDirectory(here)) return
        for (name in listOf("digest", "new-critical", "oversight")) for (ext in listOf("txt", "html")) {
            assertThat(Files.readAllBytes(here.resolve("github-repo-$name.$ext"))).describedAs("$name.$ext").isEqualTo(Files.readAllBytes(source.resolve("github-repo-$name.$ext")))
        }
    }
}
