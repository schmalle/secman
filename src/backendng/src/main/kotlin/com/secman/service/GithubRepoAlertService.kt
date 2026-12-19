package com.secman.service

import com.secman.domain.AlertsStatus
import com.secman.domain.ExecutionStatus
import com.secman.domain.GithubRepository
import com.secman.repository.GithubRepoAlertExceptionRepository
import com.secman.repository.GithubRepoFindingSnapshotRepository
import com.secman.repository.GithubRepositoryRepository
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import io.micronaut.serde.annotation.Serdeable
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import com.secman.util.EmailAddressValidator
import java.time.Instant
import java.util.UUID
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * Alerts GitHub repo owners whose open high+critical Dependabot alert count
 * has NOT decreased over the last [thresholdDays] days (default 30).
 *
 * Baseline = the newest [com.secman.domain.GithubRepoFindingSnapshot] at
 * least `thresholdDays` old. A repo alerts when
 * `current(high+critical) > 0 && current >= baseline`. Repos without a
 * sufficiently old snapshot are skipped (reported, not alerted) — avoids
 * false alerts during the first month after rollout. Repos with an active
 * [com.secman.domain.GithubRepoAlertException] are skipped; repos without effective
 * recipients (see [GithubRepoRecipientService]: manual owner, confirmed contacts, custom property or
 * inferred contacts) are reported as unmapped.
 *
 * Pure DB operation — no GitHub call. Mails go through [GithubNotificationOutbox] as policy NON_DECREASE
 * (an identical second send in the same ISO week mails nobody again). Triggered by
 * `POST /api/cli/github-repo-alerts/send` (CLI `alert-github-repo-owners`,
 * MCP `send_github_repo_alerts`).
 */
@Singleton
open class GithubRepoAlertService(
    private val githubRepositoryRepository: GithubRepositoryRepository,
    private val snapshotRepository: GithubRepoFindingSnapshotRepository,
    private val exceptionRepository: GithubRepoAlertExceptionRepository,
    private val outbox: GithubNotificationOutbox,
    private val recipientService: GithubRepoRecipientService,
    private val notifySettings: GithubNotifySettings
) {
    private val logger = LoggerFactory.getLogger(GithubRepoAlertService::class.java)

    @Serdeable
    data class AlertedRepo(
        val fullName: String,
        val htmlUrl: String?,
        /** First effective recipient (kept for existing consumers); all of them are in [recipients]. */
        val ownerEmail: String?,
        val recipients: List<String> = emptyList(),
        val currentCritical: Int,
        val currentHigh: Int,
        val baselineCritical: Int?,
        val baselineHigh: Int?,
        val baselineDate: Instant?,
        val repositoryId: Long = 0
    )

    @Serdeable
    data class AlertResult(
        val status: ExecutionStatus,
        val thresholdDays: Int,
        val reposEvaluated: Int,
        val reposAlerted: Int,
        val reposExcepted: List<String>,
        val reposSkippedInsufficientHistory: List<String>,
        val unmappedRepos: List<String>,
        val emailsSent: Int,
        val emailsFailed: Int,
        val recipients: List<String>,
        val failedRecipients: List<String>,
        val alertedRepos: List<AlertedRepo>,
        /** Recipients whose identical mail was already sent in this ISO week. */
        val alreadySent: Int = 0
    )

    /** What the 30-day rule says about one repository. */
    enum class Decision { ALERT, SKIP_NO_HISTORY, IMPROVING }

    open fun sendGithubRepoAlerts(
        dryRun: Boolean = false,
        thresholdDays: Int = 30,
        force: Boolean = false,
        onlyEmail: String? = null,
        allowedDomains: List<String>? = null,
        actor: String = "system"
    ): AlertResult {
        require(thresholdDays >= 1) { "thresholdDays must be >= 1" }
        val now = Instant.now()
        val call = RecipientCall(allowedDomains, notifySettings.serverCeilingDomains())
        val found = evaluate(now, thresholdDays, force, onlyEmail, call)

        val byOwner = found.alerted
            .flatMap { repo -> repo.recipients.map { it to repo } }
            .groupBy({ it.first }, { it.second })
        val delivery = if (dryRun) DeliveryReport() else outbox.deliver(
            NotificationPolicy.NON_DECREASE, isoWeekPeriod(now), byOwner.map { (email, repos) -> mailFor(email, repos, thresholdDays) },
            actor, UUID.randomUUID().toString()
        )
        val status = when {
            dryRun -> ExecutionStatus.DRY_RUN
            delivery.failed > 0 && delivery.sent == 0 -> ExecutionStatus.FAILURE
            delivery.failed > 0 -> ExecutionStatus.PARTIAL_FAILURE
            else -> ExecutionStatus.SUCCESS
        }
        logger.info(
            "AUDIT operation=GITHUB_REPO_ALERT actor={} status={} evaluated={} alerted={} excepted={} skipped={} unmapped={} sent={} failed={} alreadySent={} recipientDomains={}",
            EmailAddressValidator.sanitizeForEcho(actor), status, found.evaluated, found.alerted.size, found.excepted.size,
            found.skippedHistory.size, found.unmapped.size, delivery.sent, delivery.failed, delivery.alreadySent,
            byOwner.keys.map(OwnerEmails::domainOf).toSortedSet()
        )
        return AlertResult(
            status = status,
            thresholdDays = thresholdDays,
            reposEvaluated = found.evaluated,
            reposAlerted = found.alerted.size,
            reposExcepted = found.excepted,
            reposSkippedInsufficientHistory = found.skippedHistory,
            unmappedRepos = found.unmapped,
            emailsSent = delivery.sent,
            emailsFailed = delivery.failed,
            recipients = delivery.sentRecipients,
            failedRecipients = delivery.failedRecipients,
            alertedRepos = found.alerted,
            alreadySent = delivery.alreadySent
        )
    }

    /** The rule of the 30-day alert for one repository; shared with the NON_DECREASE notification policy. */
    fun decide(current: Int, baseline: Int?, force: Boolean): Decision = when {
        current <= 0 -> Decision.IMPROVING
        force -> Decision.ALERT
        baseline == null -> Decision.SKIP_NO_HISTORY
        current < baseline -> Decision.IMPROVING
        else -> Decision.ALERT
    }

    /** The mail of one recipient covering [repos], ready for the outbox. */
    internal fun mailFor(email: String, repos: List<AlertedRepo>, thresholdDays: Int): PlannedMail = PlannedMail(
        kind = "OWNER",
        recipient = email,
        subject = "SecMan: GitHub repos with non-decreasing high/critical vulnerabilities",
        text = renderTextEmail(email, repos, thresholdDays),
        html = renderHtmlEmail(email, repos, thresholdDays),
        repoIds = repos.map { it.repositoryId },
        repositories = repos.map { it.fullName },
        fingerprint = contentFingerprint(thresholdDays, repos.sortedBy { it.repositoryId }.joinToString(";") { "${it.repositoryId}:${it.currentCritical}:${it.currentHigh}" })
    )

    /** What one pass over the repositories found. */
    private class Evaluation(
        var evaluated: Int = 0,
        val excepted: MutableList<String> = mutableListOf(),
        val skippedHistory: MutableList<String> = mutableListOf(),
        val unmapped: MutableList<String> = mutableListOf(),
        val alerted: MutableList<AlertedRepo> = mutableListOf()
    )

    /** Pages the repos and batch-loads exceptions and baselines per page: no findAll(), no per-repo queries. */
    private fun evaluate(now: Instant, thresholdDays: Int, force: Boolean, onlyEmail: String?, call: RecipientCall): Evaluation {
        val cutoff = now.minus(thresholdDays.toLong(), ChronoUnit.DAYS)
        val found = Evaluation()
        var pageNumber = 0
        do {
            val page = loadPage(pageNumber)
            val repos = page.content
                .filter { it.removedAt == null && !it.archived && it.alertsStatus == AlertsStatus.READ_OK }
                .filter { onlyEmail == null || recipientService.storedRecipients(it).any { r -> r.equals(onlyEmail, ignoreCase = true) } }
            found.evaluated += repos.size
            evaluatePage(repos, now, cutoff, force, call, found)
            pageNumber++
        } while (pageNumber < page.totalPages)
        return found
    }

    private fun evaluatePage(repos: List<GithubRepository>, now: Instant, cutoff: Instant, force: Boolean, call: RecipientCall, found: Evaluation) {
        val ids = repos.mapNotNull { it.id }
        val exceptionsByRepo = if (ids.isEmpty()) emptyMap() else
            exceptionRepository.findByGithubRepositoryIdIn(ids).groupBy { it.githubRepositoryId }
        val active = repos.filter { r ->
            val isExcepted = exceptionsByRepo[r.id].orEmpty().any { it.isActive(now) }
            if (isExcepted) found.excepted.add(r.fullName)
            !isExcepted && r.criticalCount + r.highCount > 0
        }
        val baselines = if (active.isEmpty()) emptyMap() else
            snapshotRepository.findBaselines(active.map { it.id!! }, cutoff)
                .groupBy { it.githubRepositoryId }
                .mapValues { (_, rows) -> rows.maxBy { it.id ?: 0L } }
        for (repo in active) {
            val baseline = baselines[repo.id]
            when (decide(repo.criticalCount + repo.highCount, baseline?.let { it.criticalCount + it.highCount }, force)) {
                Decision.SKIP_NO_HISTORY -> found.skippedHistory.add(repo.fullName)
                Decision.IMPROVING -> Unit
                Decision.ALERT -> found.alerted.add(alertedRepo(repo, baseline, call, found.unmapped))
            }
        }
    }

    /** Builds the alert row of [repo]; a repo without effective recipients is also added to [unmapped]. */
    internal fun alertedRepo(repo: GithubRepository, baseline: com.secman.domain.GithubRepoFindingSnapshot?, call: RecipientCall, unmapped: MutableList<String>): AlertedRepo {
        val recipients = recipientService.viewOf(repo, call).recipients
        if (recipients.isEmpty()) unmapped.add(repo.fullName)
        return AlertedRepo(
            fullName = repo.fullName,
            htmlUrl = repo.htmlUrl,
            ownerEmail = recipients.firstOrNull(),
            recipients = recipients,
            currentCritical = repo.criticalCount,
            currentHigh = repo.highCount,
            baselineCritical = baseline?.criticalCount,
            baselineHigh = baseline?.highCount,
            baselineDate = baseline?.snapshotAt,
            repositoryId = repo.id ?: 0
        )
    }

    private fun loadPage(pageNumber: Int): Page<GithubRepository> =
        githubRepositoryRepository.findAll(Pageable.from(pageNumber, PAGE_SIZE, Sort.of(Sort.Order.asc("id"))))

    // ------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------

    private val dateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC)

    /** HTML body for one owner; internal so the escaping can be tested without sending mail. */
    internal fun renderHtmlEmail(email: String, repos: List<AlertedRepo>, thresholdDays: Int): String {
        val template = javaClass.getResourceAsStream("/email-templates/github-repo-alert.html")
            ?.readAllBytes()?.decodeToString()
            ?: throw IllegalStateException("github-repo-alert.html template not found")

        val rows = repos.joinToString("\n") { r ->
            val name = if (isHttpsUrl(r.htmlUrl)) {
                "<a href=\"${escapeHtml(r.htmlUrl!!)}\">${escapeHtml(r.fullName)}</a>"
            } else {
                escapeHtml(r.fullName)
            }
            """<tr>
                <td>$name</td>
                <td style="text-align:center;">${r.currentCritical}</td>
                <td style="text-align:center;">${r.currentHigh}</td>
                <td style="text-align:center;">${r.baselineCritical ?: "N/A"}</td>
                <td style="text-align:center;">${r.baselineHigh ?: "N/A"}</td>
                <td style="text-align:center;">${r.baselineDate?.let { dateFormat.format(it) } ?: "N/A"}</td>
            </tr>"""
        }
        return template
            .replace("\${userEmail}", escapeHtml(email))
            .replace("\${repoCount}", repos.size.toString())
            .replace("\${thresholdDays}", thresholdDays.toString())
            .replace("\${repoTableRows}", rows)
    }

    /** Plain-text body of the alert mail of one owner. */
    internal fun renderTextEmail(email: String, repos: List<AlertedRepo>, thresholdDays: Int): String {
        val template = javaClass.getResourceAsStream("/email-templates/github-repo-alert.txt")
            ?.readAllBytes()?.decodeToString()
            ?: throw IllegalStateException("github-repo-alert.txt template not found")

        val rows = repos.joinToString("\n") { r ->
            val baselineText = if (r.baselineDate != null) {
                "(was ${r.baselineCritical} critical / ${r.baselineHigh} high on ${dateFormat.format(r.baselineDate)})"
            } else {
                "(no baseline snapshot yet - forced alert)"
            }
            "- ${r.fullName}: now ${r.currentCritical} critical / ${r.currentHigh} high $baselineText" +
                (r.htmlUrl?.let { "\n  $it" } ?: "")
        }
        return template
            .replace("\${userEmail}", email)
            .replace("\${repoCount}", repos.size.toString())
            .replace("\${thresholdDays}", thresholdDays.toString())
            .replace("\${repoTableText}", rows)
    }

    /** Only https links are rendered as anchors; anything else is shown as plain text. */
    private fun isHttpsUrl(url: String?): Boolean = url != null && url.startsWith("https://", ignoreCase = true)

    private fun escapeHtml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    private companion object {
        const val PAGE_SIZE = 200
    }
}
