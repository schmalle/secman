package com.secman.service

import com.secman.domain.AlertsStatus
import com.secman.domain.GithubRepoContact
import com.secman.domain.GithubRepoDependabotAlert
import com.secman.domain.GithubRepoFindingSnapshot
import com.secman.domain.GithubRepository
import com.secman.repository.GithubRepoAlertExceptionRepository
import com.secman.repository.GithubRepoContactRepository
import com.secman.repository.GithubRepoDependabotAlertRepository
import com.secman.repository.GithubRepoFindingSnapshotRepository
import com.secman.repository.GithubRepositoryRepository
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import jakarta.inject.Singleton
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Decides which repositories are mailed under a policy and to whom (design 5.5 and 6.1-6.2). The same
 * plan serves the preview and the send, so a dry run is the send minus the outbox. Repositories are read
 * page by page and every per-repository fact (exceptions, snapshots, alerts, contacts) is loaded in one
 * query per page; nothing queries inside the repository loop.
 */
@Singleton
open class GithubNotificationPlanner(
    private val repositories: GithubRepositoryRepository,
    private val alerts: GithubRepoDependabotAlertRepository,
    private val snapshots: GithubRepoFindingSnapshotRepository,
    private val exceptions: GithubRepoAlertExceptionRepository,
    private val contacts: GithubRepoContactRepository,
    private val recipientService: GithubRepoRecipientService,
    private val alertService: GithubRepoAlertService,
    private val mails: GithubNotificationMailBuilder,
    private val outbox: GithubNotificationOutbox,
    private val settings: GithubNotifySettings
) {
    /** What one run accumulates. */
    private class Run(val query: NotificationQuery, val now: Instant, val since: Instant?) {
        val sections: Map<String, MutableList<String>> = OversightSections.ORDER.associateWith { mutableListOf() }
        val owner = mutableListOf<PlannedMail>()
        val nonDecrease = LinkedHashMap<String, MutableList<GithubRepoAlertService.AlertedRepo>>()
        val excepted = mutableListOf<String>()
        val unowned = mutableListOf<String>()
        val rejected = mutableListOf<String>()
        var selected = 0
    }

    /** The facts of one page of readable repositories. */
    private class PageFacts(
        val nonDecrease: Map<Long, GithubRepoFindingSnapshot>,
        val escalation: Map<Long, GithubRepoFindingSnapshot>,
        val lastDigest: Map<Long, GithubRepoFindingSnapshot>,
        val alerts: Map<Long, List<GithubRepoDependabotAlert>>
    )

    /** A repository that qualifies under the policy, with what its mail needs. */
    private class Candidate(
        val repo: GithubRepository,
        val alerts: List<GithubRepoDependabotAlert>,
        val baseline: GithubRepoFindingSnapshot?,
        /** The snapshot at the time of the previous digest, for the "change since" line. */
        val previous: GithubRepoFindingSnapshot? = null
    )

    /** Builds the plan of [query]: pages the repositories, then routes each qualifying one to its owners or to oversight. */
    open fun plan(query: NotificationQuery, now: Instant): NotificationPlan {
        val policy = query.policy
        val since = if (policy == NotificationPolicy.DIGEST || policy == NotificationPolicy.NEW_CRITICAL) outbox.lastSent(policy) else null
        val run = Run(query, now, since)
        if (query.onlyRepositoryId != null) {
            planPage(run, listOfNotNull(repositories.findById(query.onlyRepositoryId).orElse(null)))
        } else {
            var pageNumber = 0
            do {
                val page = repositories.findAll(Pageable.from(pageNumber, PAGE_SIZE, Sort.of(Sort.Order.asc("id"))))
                planPage(run, page.content)
                pageNumber++
            } while (pageNumber < page.totalPages)
        }
        run.nonDecrease.forEach { (email, repos) -> run.owner.add(alertService.mailFor(email, repos, settings.nonDecreaseDays)) }
        return NotificationPlan(query, run.selected, run.owner, run.sections.mapValues { it.value.toList() }, run.excepted, run.unowned, run.rejected)
    }

    private fun planPage(run: Run, page: List<GithubRepository>) {
        val live = page.filter { it.removedAt == null && !it.archived }
        val exceptedIds = if (live.isEmpty()) emptySet() else
            exceptions.findByGithubRepositoryIdIn(live.mapNotNull { it.id }).filter { it.isActive(run.now) }.map { it.githubRepositoryId }.toSet()
        live.filter { it.id in exceptedIds }.forEach { run.excepted.add(it.fullName) }
        val active = live.filter { it.id !in exceptedIds }
        active.filter { it.alertsStatus in UNREADABLE }
            .forEach { run.sections.getValue(OversightSections.UNREADABLE).add("${label(it)}: ${it.alertsStatus}") }
        val readable = active.filter { it.alertsStatus == AlertsStatus.READ_OK }
        if (readable.isEmpty()) return
        val facts = loadFacts(run, readable)
        noteNotImproving(run, readable, facts)
        val candidates = readable.mapNotNull { candidateOf(run, it, facts) }
        run.selected += candidates.size
        val rows = if (candidates.isEmpty()) emptyMap() else
            contacts.findByGithubRepositoryIdIn(candidates.map { it.repo.id!! }).groupBy { it.githubRepositoryId }
        candidates.forEach { route(run, it, rows[it.repo.id].orEmpty()) }
    }

    private fun loadFacts(run: Run, repos: List<GithubRepository>): PageFacts {
        val open = repos.filter { it.criticalCount + it.highCount + it.mediumCount > 0 }.mapNotNull { it.id }
        fun baselines(cutoff: Instant?): Map<Long, GithubRepoFindingSnapshot> =
            if (open.isEmpty() || cutoff == null) emptyMap() else
                snapshots.findBaselines(open, cutoff).groupBy { it.githubRepositoryId }.mapValues { (_, rows) -> rows.maxBy { it.id ?: 0L } }
        val policy = run.query.policy
        val severities = if (policy == NotificationPolicy.NEW_CRITICAL) listOf("critical") else NotifySeverity.from(run.query.minSeverity)
        val alertRows = if (open.isEmpty() || policy == NotificationPolicy.NON_DECREASE) emptyMap() else
            alerts.findByGithubRepositoryIdInAndSeverityIn(open, severities).groupBy { it.githubRepositoryId }
        return PageFacts(
            nonDecrease = baselines(run.now.minus(settings.nonDecreaseDays.toLong(), ChronoUnit.DAYS)),
            escalation = baselines(run.now.minus(settings.escalateAfterDays.toLong(), ChronoUnit.DAYS)),
            lastDigest = if (policy == NotificationPolicy.DIGEST) baselines(run.since) else emptyMap(),
            alerts = alertRows
        )
    }

    private fun noteNotImproving(run: Run, repos: List<GithubRepository>, facts: PageFacts) {
        val severities = NotifySeverity.from(run.query.minSeverity)
        for (repo in repos) {
            val current = severities.sumOf { count(repo, it) }
            val baseline = facts.escalation[repo.id]?.let { snapshotCount(it, severities) }
            if (current > 0 && baseline != null && current >= baseline) {
                run.sections.getValue(OversightSections.NOT_IMPROVING)
                    .add("${label(repo)}: $current open now, $baseline ${settings.escalateAfterDays}+ days ago")
            }
        }
    }

    private fun candidateOf(run: Run, repo: GithubRepository, facts: PageFacts): Candidate? {
        val open = facts.alerts[repo.id].orEmpty()
        return when (run.query.policy) {
            NotificationPolicy.DIGEST ->
                if (NotifySeverity.from(run.query.minSeverity).sumOf { count(repo, it) } > 0) Candidate(repo, open, facts.nonDecrease[repo.id], facts.lastDigest[repo.id]) else null
            NotificationPolicy.NEW_CRITICAL -> {
                val fresh = open.filter { it.severity.equals("critical", true) && (run.since == null || (it.firstSeenAt != null && it.firstSeenAt!!.isAfter(run.since))) }
                if (fresh.isEmpty()) null else Candidate(repo, fresh, null)
            }
            NotificationPolicy.NON_DECREASE -> {
                val baseline = facts.nonDecrease[repo.id]
                val decision = alertService.decide(repo.criticalCount + repo.highCount, baseline?.let { it.criticalCount + it.highCount }, run.query.force)
                if (decision == GithubRepoAlertService.Decision.ALERT) Candidate(repo, emptyList(), baseline) else null
            }
        }
    }

    private fun route(run: Run, candidate: Candidate, rows: List<GithubRepoContact>) {
        val repo = candidate.repo
        val view = recipientService.viewOf(repo, run.query.call)
        if (repo.ownerPropertyInvalid) run.sections.getValue(OversightSections.INVALID_PROPERTY).add(label(repo))
        if (view.unowned) {
            noteUnowned(run, repo, view, rows)
            return
        }
        val details = recipientService.detailsOf(repo, rows).associateBy { it.email }
        for (recipient in view.recipients) {
            val reason = reasonOf(details[recipient])
            when (run.query.policy) {
                NotificationPolicy.DIGEST -> run.owner.add(digestMail(run, candidate, recipient, reason))
                NotificationPolicy.NEW_CRITICAL -> run.owner.add(newCriticalMail(run, candidate, recipient, reason))
                NotificationPolicy.NON_DECREASE -> run.nonDecrease.getOrPut(recipient) { mutableListOf() }
                    .add(alertService.alertedRepo(repo, candidate.baseline, run.query.call, mutableListOf()))
            }
        }
    }

    private fun noteUnowned(run: Run, repo: GithubRepository, view: RecipientView, rows: List<GithubRepoContact>) {
        run.unowned.add(repo.fullName)
        if (view.rejectedByDomain.isNotEmpty()) {
            run.rejected.add(repo.fullName)
            run.sections.getValue(OversightSections.REJECTED).add("${label(repo)}: ${view.rejectedByDomain.joinToString(", ")}")
            return
        }
        val best = recipientService.currentContacts(repo, rows).firstOrNull { it.email.isNotEmpty() }
        val suffix = best?.let { " (best candidate ${it.email}, ${it.source}, ${it.confidence})" } ?: ""
        run.sections.getValue(OversightSections.UNOWNED).add(label(repo) + suffix)
    }

    private fun digestMail(run: Run, candidate: Candidate, recipient: String, reason: String): PlannedMail {
        val repo = candidate.repo
        val minimum = run.query.minSeverity
        val severities = NotifySeverity.from(minimum)
        val shown = candidate.alerts.sortedWith(compareBy({ severities.indexOf(it.severity.lowercase()) }, { it.alertNumber })).take(TOP_ALERTS)
        val total = severities.sumOf { count(repo, it) }
        val oldest = candidate.alerts.filter { it.severity.equals("critical", true) }.maxOfOrNull { mails.ageDays(it, run.now) }
        val stalled = candidate.baseline?.let { snapshotCount(it, severities) }?.takeIf { total >= it }?.let {
            "Not improving: $total open now, $it ${settings.nonDecreaseDays} or more days ago."
        }
        val facts = DigestFacts(changeText(run, candidate, severities), oldest, stalled, reason)
        val mail = mails.digest(repo, shown, minimum, facts, run.now)
        return PlannedMail(
            "OWNER", recipient, mail.subject, mail.text, mail.html, listOf(repo.id!!), listOf(repo.fullName),
            contentFingerprint(minimum, repo.criticalCount, repo.highCount, repo.mediumCount, shown.joinToString(",") { it.alertNumber.toString() })
        )
    }

    private fun newCriticalMail(run: Run, candidate: Candidate, recipient: String, reason: String): PlannedMail {
        val repo = candidate.repo
        val fresh = candidate.alerts.sortedBy { it.alertNumber }
        val mail = mails.newCritical(repo, fresh, reason, run.now)
        return PlannedMail(
            "OWNER", recipient, mail.subject, mail.text, mail.html, listOf(repo.id!!), listOf(repo.fullName),
            contentFingerprint(fresh.joinToString(",") { it.alertNumber.toString() })
        )
    }

    /** Change since the previous digest, from the snapshot taken then (design 6.1). */
    private fun changeText(run: Run, candidate: Candidate, severities: List<String>): String {
        if (run.since == null) return "first digest"
        val before = candidate.previous ?: return "no earlier snapshot to compare with"
        val parts = severities.mapNotNull { level ->
            val delta = count(candidate.repo, level) - snapshotCount(before, listOf(level))
            if (delta != 0) "$level ${"%+d".format(delta)}" else null
        }
        return parts.joinToString(", ").ifEmpty { "no change" }
    }

    private fun reasonOf(detail: RecipientDetail?): String = when {
        detail == null -> "owner evidence in SecMan"
        detail.source == "MANUAL" -> "set by an administrator"
        detail.confidence == "AUTHORITATIVE" && detail.source != "CUSTOM_PROPERTY" -> "confirmed by an administrator"
        else -> REASONS[detail.source] ?: "owner evidence in SecMan"
    }

    private fun count(repo: GithubRepository, severity: String): Int = when (severity) {
        "critical" -> repo.criticalCount
        "high" -> repo.highCount
        else -> repo.mediumCount
    }

    private fun snapshotCount(snapshot: GithubRepoFindingSnapshot, severities: List<String>): Int = severities.sumOf {
        when (it) {
            "critical" -> snapshot.criticalCount
            "high" -> snapshot.highCount
            else -> snapshot.mediumCount
        }
    }

    private fun label(repo: GithubRepository) = "${repo.fullName} (${repo.githubInstance})"

    private companion object {
        const val PAGE_SIZE = 100
        const val TOP_ALERTS = 10
        val UNREADABLE = setOf(AlertsStatus.DISABLED, AlertsStatus.FORBIDDEN, AlertsStatus.ERROR)
        val REASONS = mapOf(
            "CUSTOM_PROPERTY" to "owner property of the repository",
            "APP_REGISTER" to "application register",
            "CODEOWNERS" to "CODEOWNERS",
            "REPO_ADMIN" to "repository administrator",
            "COMMIT_ACTIVITY" to "recent committer with signed commits",
            "ORG_MAPPING" to "organization mapping"
        )
    }
}
