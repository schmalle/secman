package com.secman.service

import com.secman.domain.GithubRepoNotification
import com.secman.domain.User
import com.secman.repository.GithubRepoNotificationRepository
import com.secman.repository.UserRepository
import com.secman.util.EmailAddressValidator
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * The manual notification command behind the CLI `notify-github-repo-owners`, the MCP tools and the UI
 * (design 6). There is no scheduler: nothing is mailed unless one of those entry points runs. A preview
 * builds the same plan as a send and stops before the outbox, so what it shows is what a send mails.
 */
@Singleton
open class GithubNotificationService(
    private val planner: GithubNotificationPlanner,
    private val outbox: GithubNotificationOutbox,
    private val mails: GithubNotificationMailBuilder,
    private val users: UserRepository,
    private val notifications: GithubRepoNotificationRepository,
    private val settings: GithubNotifySettings
) {
    private val log = LoggerFactory.getLogger(GithubNotificationService::class.java)

    /** Validates a request; an [IllegalArgumentException] carries a message that is safe to show. */
    open fun query(request: NotificationRequest): NotificationQuery {
        val policy = NotificationPolicy.parse(request.policy) ?: throw IllegalArgumentException("policy must be digest, non-decrease or new-critical")
        val minimum = if (request.minSeverity == null) NotifySeverity.parse(settings.minSeverity) ?: "high" else
            NotifySeverity.parse(request.minSeverity) ?: throw IllegalArgumentException("minSeverity must be critical, high or medium (low is never notified)")
        require(request.onlyRepositoryId == null || request.onlyRepositoryId > 0) { "onlyRepositoryId must be positive" }
        val call = RecipientCall(normalizeDomains(request.allowedDomains), settings.serverCeilingDomains())
        return NotificationQuery(policy, minimum, call, request.onlyRepositoryId, request.force)
    }

    /** The plan of a send, rendered as a result; writes nothing. */
    open fun preview(request: NotificationRequest, actor: String): NotificationResult {
        val query = query(request)
        val now = Instant.now()
        val plan = planner.plan(query, now)
        val oversight = oversightFor(plan, query)
        val period = periodOf(query.policy, null, now)
        val planned = (plan.ownerMails + oversight.mails).map { PlannedMailDto(it.kind, it.recipient, it.subject, it.repositories, "WOULD_SEND") }
        audit(actor, query, true, plan, oversight, DeliveryReport())
        return result("DRY_RUN", true, null, period, plan, oversight, DeliveryReport(), planned)
    }

    /** Plans, reserves in the outbox and sends; with `retryFailed` only resends the failed mails of the current period. */
    open fun send(request: NotificationRequest, actor: String): NotificationResult {
        val query = query(request)
        val now = Instant.now()
        val sendId = UUID.randomUUID().toString()
        if (request.retryFailed) return retry(query, actor, sendId, now)
        val plan = planner.plan(query, now)
        val oversight = oversightFor(plan, query)
        val period = periodOf(query.policy, sendId, now)
        val all = plan.ownerMails + oversight.mails
        val report = outbox.deliver(query.policy, period, all, actor, sendId)
        val planned = all.mapIndexed { i, mail -> PlannedMailDto(mail.kind, mail.recipient, mail.subject, mail.repositories, report.statuses[i]) }
        audit(actor, query, false, plan, oversight, report)
        return result(statusOf(report, false), false, sendId, period, plan, oversight, report, planned)
    }

    /** One page of the outbox log; an empty [policy] or [status] means no filter. */
    open fun list(policy: String?, status: String?, page: Int, size: Int): GithubNotificationLogPage {
        require(page >= 0 && size in 1..200) { "Invalid page or size" }
        val policyFilter = policy?.takeIf { it.isNotBlank() }?.let { NotificationPolicy.parse(it)?.name ?: throw IllegalArgumentException("Unknown policy") } ?: ""
        val statusFilter = status?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: ""
        require(statusFilter.isEmpty() || statusFilter in STATUSES) { "Unknown status" }
        val result = notifications.search(policyFilter, statusFilter, Pageable.from(page, size, Sort.unsorted()))
        return GithubNotificationLogPage(result.content.map(::entry), result.totalSize, page, size)
    }

    private fun retry(query: NotificationQuery, actor: String, sendId: String, now: Instant): NotificationResult {
        val period = if (query.policy == NotificationPolicy.NEW_CRITICAL) outbox.newestPeriod(query.policy) ?: "" else periodOf(query.policy, null, now)
        val report = outbox.retryFailed(query.policy, period, { allowed(it, query.call) }, actor, sendId)
        log.info(
            "AUDIT operation=GITHUB_NOTIFY_RETRY actor={} policy={} period={} sent={} failed={} skipped={}",
            EmailAddressValidator.sanitizeForEcho(actor), query.policy, period, report.sent, report.failed, report.skippedFailed
        )
        val plan = NotificationPlan(query, 0, emptyList(), emptyMap(), emptyList(), emptyList(), emptyList())
        return result(statusOf(report, false), false, sendId, period, plan, Oversight(emptyList(), emptyList(), false), report, emptyList(), retried = report.sent + report.failed)
    }

    /** The oversight mails of a run and whether nobody can receive them. */
    private class Oversight(val mails: List<PlannedMail>, val recipients: List<String>, val undeliverable: Boolean)

    /** One oversight mail per enabled ADMIN or SECCHAMPION whose address passes the domain filter (design 6.2). */
    private fun oversightFor(plan: NotificationPlan, query: NotificationQuery): Oversight {
        if (!plan.hasOversight) return Oversight(emptyList(), emptyList(), false)
        val recipients = users.findByRolesContainingAny(listOf(User.Role.ADMIN, User.Role.SECCHAMPION))
            .filter { it.enabled }
            .mapNotNull { OwnerEmails.normalize(it.email) }
            .filter { allowed(it, query.call) }
            .distinct().sorted()
        val sections = limited(plan.oversightSections)
        val body = mails.oversight(OVERSIGHT_SCOPE, sections, mails.reviewUrl())
        val fingerprint = contentFingerprint(sections.entries.joinToString("|") { "${it.key}=${it.value.joinToString(";")}" })
        val messages = recipients.map { PlannedMail("OVERSIGHT", it, body.subject, body.text, body.html, emptyList(), emptyList(), fingerprint) }
        return Oversight(messages, recipients, recipients.isEmpty())
    }

    /** At most max-repos-per-mail lines per section; the rest is summarised. */
    private fun limited(sections: Map<String, List<String>>): Map<String, List<String>> = sections.mapValues { (_, lines) ->
        val max = settings.maxReposPerMail.coerceAtLeast(1)
        if (lines.size <= max) lines else lines.take(max) + "... and ${lines.size - max} more (see the SecMan GitHub repositories page)"
    }

    private fun allowed(email: String, call: RecipientCall) = OwnerEmails.inDomains(email, call.allowedDomains) && OwnerEmails.inDomains(email, call.serverCeilingDomains)

    private fun periodOf(policy: NotificationPolicy, sendId: String?, now: Instant): String =
        if (policy == NotificationPolicy.NEW_CRITICAL) sendId ?: "next-send" else isoWeekPeriod(now)

    private fun statusOf(report: DeliveryReport, dryRun: Boolean): String = when {
        dryRun -> "DRY_RUN"
        report.failed > 0 && report.sent == 0 -> "FAILURE"
        report.failed > 0 -> "PARTIAL_FAILURE"
        else -> "SUCCESS"
    }

    private fun result(
        status: String, dryRun: Boolean, sendId: String?, period: String, plan: NotificationPlan, oversight: Oversight,
        report: DeliveryReport, planned: List<PlannedMailDto>, retried: Int = 0
    ) = NotificationResult(
        status = status, policy = plan.query.policy.wire, dryRun = dryRun, sendId = sendId, period = period,
        minSeverity = plan.query.minSeverity, reposSelected = plan.selected, ownerMails = plan.ownerMails.size,
        oversightMails = oversight.mails.size, sent = report.sent, failed = report.failed, alreadySent = report.alreadySent,
        skippedFailed = report.skippedFailed, retried = retried, oversightUndeliverable = oversight.undeliverable,
        oversightRecipients = oversight.recipients, unownedRepos = plan.unownedRepos, rejectedByDomain = plan.rejectedByDomain,
        exceptedRepos = plan.exceptedRepos, oversight = plan.oversightSections.filterValues { it.isNotEmpty() }, mails = planned
    )

    private fun audit(actor: String, query: NotificationQuery, dryRun: Boolean, plan: NotificationPlan, oversight: Oversight, report: DeliveryReport) {
        val domains = (plan.ownerMails + oversight.mails).map { OwnerEmails.domainOf(it.recipient) }.toSortedSet()
        log.info(
            "AUDIT operation=GITHUB_NOTIFY actor={} policy={} dryRun={} selected={} ownerMails={} oversightMails={} sent={} failed={} alreadySent={} unowned={} recipientDomains={}",
            EmailAddressValidator.sanitizeForEcho(actor), query.policy, dryRun, plan.selected, plan.ownerMails.size,
            oversight.mails.size, report.sent, report.failed, report.alreadySent, plan.unownedRepos.size, domains
        )
    }

    private fun entry(row: GithubRepoNotification) = GithubNotificationLogEntry(
        id = row.id!!, policy = row.policy, period = row.period, kind = row.kind, recipient = row.recipient,
        status = row.status, attempts = row.attempts, repoCount = row.repoIds?.split(',')?.count { it.isNotBlank() } ?: 0,
        detail = row.detail, actor = row.actor, sendId = row.sendId,
        lastAttemptAt = row.lastAttemptAt?.toInstant(ZoneOffset.UTC), sentAt = row.sentAt?.toInstant(ZoneOffset.UTC),
        createdAt = row.createdAt.toInstant(ZoneOffset.UTC)
    )

    companion object {
        private const val OVERSIGHT_SCOPE = "SecMan GitHub repositories"
        private val STATUSES = setOf("PENDING", "SENT", "FAILED", "REJECTED_DOMAIN")
        private val DOMAIN = Regex("[a-z0-9-]+(\\.[a-z0-9-]+)+")

        /**
         * Lower-cased, de-duplicated exact domains. Null stays null (no restriction); an empty list allows nothing
         * (contract rules R12 and R13). A value that is not a plain domain is refused rather than silently dropped.
         */
        fun normalizeDomains(raw: List<String>?): List<String>? {
            if (raw == null) return null
            val cleaned = raw.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            cleaned.forEach { require(DOMAIN.matches(it) && it.length <= 255) { "Invalid domain in allowedDomains" } }
            return cleaned.distinct()
        }
    }
}
