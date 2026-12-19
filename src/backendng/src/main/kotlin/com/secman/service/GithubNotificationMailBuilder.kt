package com.secman.service

import com.secman.config.AppConfig
import com.secman.domain.GithubRepoDependabotAlert
import com.secman.domain.GithubRepository
import jakarta.inject.Singleton
import java.time.Duration
import java.time.Instant

/** Subject, plain text and HTML of one mail. */
data class RenderedMail(val subject: String, val text: String, val html: String)

/** Values of a digest or non-decrease mail that are not read from the repository row. */
data class DigestFacts(val change: String, val oldestCritical: Int?, val stagnation: String?, val ownerReason: String)

/**
 * Renders the digest, new-critical and oversight mails from the byte-identical secman_source templates
 * (`github-repo-*.txt|html`). Every value is HTML-escaped by [EmailTemplateRenderer.renderDollar]; the
 * caller-built row fragments escape their own cells; a link is rendered only when it points to
 * `https://<instance host>/` or, for the SecMan page, to the configured SecMan base URL.
 */
@Singleton
open class GithubNotificationMailBuilder(
    private val templates: EmailTemplateRenderer,
    private val appConfig: AppConfig
) {
    /** Digest mail of one repository for one recipient. */
    fun digest(repo: GithubRepository, alerts: List<GithubRepoDependabotAlert>, minSeverity: String, facts: DigestFacts, now: Instant): RenderedMail {
        val rows = alertRows(repo.githubInstance, alerts, now)
        val values = base(repo, minSeverity, facts.ownerReason) + mapOf(
            "total" to NotifySeverity.from(minSeverity).sumOf { countOf(repo, it) }.toString(),
            "critical" to repo.criticalCount.toString(), "high" to repo.highCount.toString(), "medium" to repo.mediumCount.toString(),
            "change" to facts.change,
            "oldest_critical" to (facts.oldestCritical?.let { "$it days" } ?: "none"),
            "stagnation" to (facts.stagnation ?: "")
        )
        val subject = "[Dependabot] ${repo.fullName}: ${repo.criticalCount} critical, ${repo.highCount} high, ${repo.mediumCount} medium open alerts"
        return render("github-repo-digest", subject, values, mapOf("alert_rows" to rows))
    }

    /** New-critical mail of one repository for one recipient. */
    fun newCritical(repo: GithubRepository, alerts: List<GithubRepoDependabotAlert>, ownerReason: String, now: Instant): RenderedMail {
        val values = base(repo, "critical", ownerReason) + mapOf("count" to alerts.size.toString())
        val subject = "[Dependabot] ${repo.fullName}: ${alerts.size} new critical alert(s)"
        return render("github-repo-new-critical", subject, values, mapOf("alert_rows" to alertRows(repo.githubInstance, alerts, now)))
    }

    /** Oversight mail; [sections] maps a title to its lines, already limited by the caller. */
    fun oversight(instances: String, sections: Map<String, List<String>>, reviewUrl: String): RenderedMail {
        val shown = sections.filterValues { it.isNotEmpty() }
        val text = shown.entries.joinToString("\n") { (title, lines) -> "$title\n" + lines.joinToString("\n") { "  - ${cleanLine(it)}" } + "\n" } +
            "\nReview and confirm owners in SecMan: $reviewUrl\n"
        val markup = shown.entries.joinToString("\n") { (title, lines) ->
            "<h3>${escape(title)}</h3><ul>" + lines.joinToString("") { "<li>${escape(it)}</li>" } + "</ul>"
        } + "\n<p><a href=\"${escape(reviewUrl)}\">Review and confirm owners in SecMan</a></p>"
        return render("github-repo-oversight", "[Dependabot] owner oversight for $instances", mapOf("instance" to instances), mapOf("sections" to Pair(text, markup)))
    }

    /** The SecMan page where owners are reviewed. */
    fun reviewUrl(): String = appConfig.frontend.baseUrl.trimEnd('/') + "/github-repos"

    private fun base(repo: GithubRepository, minSeverity: String, ownerReason: String): Map<String, String> = mapOf(
        "repository" to repo.fullName,
        "instance" to repo.githubInstance,
        "repository_url" to link(repo.githubInstance, repo.htmlUrl?.let { "$it/security/dependabot" }),
        "minimum_severity" to minSeverity,
        "oversight_contact" to "the SecMan administrators",
        "owner_reason" to ownerReason
    )

    private fun render(template: String, subject: String, values: Map<String, String>, fragments: Map<String, Pair<String, String>>): RenderedMail {
        val clean = values.mapValues { cleanLine(it.value) }
        val textFragments = HashMap<String, String>()
        val htmlFragments = HashMap<String, String>()
        for ((key, fragment) in fragments) {
            textFragments[key] = fragment.first
            htmlFragments[key] = fragment.second
        }
        val text = templates.renderDollar(templates.readText(template), clean, textFragments, escape = false)
        val html = templates.renderDollar(templates.readHtml(template), clean, htmlFragments, escape = true)
        return RenderedMail(cleanLine(subject).take(200), text, html)
    }

    /** The text and HTML rows of the alert table; a row links to its alert only for an `https://<instance>/` URL. */
    internal fun alertRows(instance: String, alerts: List<GithubRepoDependabotAlert>, now: Instant): Pair<String, String> {
        val text = ArrayList<String>()
        val markup = ArrayList<String>()
        for (alert in alerts) {
            val age = ageDays(alert, now)
            val fixed = alert.firstPatchedVersion?.takeIf { it.isNotBlank() } ?: "n/a"
            val url = link(instance, alert.htmlUrl)
            val pkg = "${alert.packageName} (${alert.ecosystem})"
            text.add("  ${alert.severity.uppercase().padEnd(8)} ${cleanLine(pkg)}, fixed in ${cleanLine(fixed)}, open $age days" + if (url.isNotEmpty()) "  $url" else "")
            val anchor = if (url.isNotEmpty()) "<a href=\"${escape(url)}\">alert ${alert.alertNumber}</a>" else ""
            markup.add("<tr>" + listOf(alert.severity, pkg, fixed, "$age days").joinToString("") { "<td>${escape(it)}</td>" } + "<td>$anchor</td></tr>")
        }
        return (text.joinToString("\n").ifEmpty { "  none" }) to markup.joinToString("\n")
    }

    /** Days an alert has been open: from GitHub's creation time, else from when SecMan first saw it. */
    fun ageDays(alert: GithubRepoDependabotAlert, now: Instant): Int {
        val since = alert.alertCreatedAt ?: alert.firstSeenAt ?: return 0
        return Duration.between(since, now).toDays().coerceAtLeast(0).toInt()
    }

    private fun link(instance: String, url: String?): String =
        if (url != null && url.startsWith("https://$instance/") && url.none { it.isISOControl() || it == ' ' }) url else ""

    private fun countOf(repo: GithubRepository, severity: String): Int = when (severity) {
        "critical" -> repo.criticalCount
        "high" -> repo.highCount
        else -> repo.mediumCount
    }

    private fun escape(value: String): String = templates.escapeHtml(value).replace("'", "&#x27;")

    private fun cleanLine(value: String): String = value.replace(Regex("\\p{Cntrl}"), " ").trim()
}
