package com.secman.service

import com.secman.repository.GithubRepoNotificationRepository
import io.micronaut.data.model.Pageable
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.ZoneOffset

/** Counts of one delivery pass; [statuses] lines up with the mails given to [GithubNotificationOutbox.deliver]. */
data class DeliveryReport(
    val sent: Int = 0,
    val failed: Int = 0,
    val alreadySent: Int = 0,
    val skippedFailed: Int = 0,
    val sentRecipients: List<String> = emptyList(),
    val failedRecipients: List<String> = emptyList(),
    val statuses: List<String> = emptyList()
)

/**
 * Reserve, send, mark (design 3.8 and 6.3). A mail is reserved with `INSERT IGNORE` on its event key
 * and claimed before SMTP starts, each in its own short transaction; the send runs outside any
 * transaction and its outcome is marked afterwards. An event that already exists reserves nothing, so an
 * identical send in the same period mails nobody again. This is the only place GitHub notifications leave
 * SecMan, for the three policies, the oversight mail and the 30-day alert alike.
 */
@Singleton
open class GithubNotificationOutbox(
    private val notifications: GithubRepoNotificationRepository,
    private val email: EmailService,
    private val templates: EmailTemplateRenderer
) {
    private val log = LoggerFactory.getLogger(GithubNotificationOutbox::class.java)

    /** Sends [mails] of [policy] for [period]; nothing is written for a mail whose event already exists. */
    open fun deliver(policy: NotificationPolicy, period: String, mails: List<PlannedMail>, actor: String, sendId: String): DeliveryReport {
        var report = DeliveryReport()
        val statuses = ArrayList<String>(mails.size)
        for (mail in mails) {
            val key = eventKey(policy, mail.recipient, period, mail.repoIds, mail.fingerprint)
            val reserved = notifications.reserve(
                key, policy.name, period, mail.recipient, mail.kind, mail.repoIds.sorted().joinToString(",").ifEmpty { null },
                actor, sendId, mail.subject.take(300), mail.text, mail.html, now()
            ) == 1
            val existing = notifications.findByEventKey(key).orElse(null)
            val outcome = when {
                existing == null -> "FAILED"
                !reserved && existing.status == "SENT" -> "ALREADY_SENT"
                !reserved -> "SKIPPED"
                else -> attempt(existing.id!!, retry = false, mail.recipient, mail.subject, mail.text, mail.html, actor, sendId)
            }
            statuses.add(outcome)
            report = report.count(outcome, mail.recipient)
        }
        return report.copy(statuses = statuses)
    }

    /** Resends the FAILED rows of [policy] and [period] that are below [MAX_ATTEMPTS] and whose recipient [allowed] accepts. */
    open fun retryFailed(policy: NotificationPolicy, period: String, allowed: (String) -> Boolean, actor: String, sendId: String): DeliveryReport {
        var report = DeliveryReport()
        val rows = notifications.findRetryable(policy.name, period, MAX_ATTEMPTS, Pageable.from(0, RETRY_BATCH))
        for (row in rows) {
            if (!allowed(row.recipient) || row.bodyText == null || row.bodyHtml == null) {
                report = report.copy(skippedFailed = report.skippedFailed + 1)
                continue
            }
            val outcome = attempt(row.id!!, retry = true, row.recipient, row.subject ?: "", row.bodyText!!, row.bodyHtml!!, actor, sendId)
            report = report.count(outcome, row.recipient)
        }
        return report
    }

    /** The newest period (send id) of an owner mail of [policy]; used to find the last NEW_CRITICAL send to retry. */
    open fun newestPeriod(policy: NotificationPolicy): String? =
        notifications.findNewestPeriods(policy.name, Pageable.from(0, 1)).firstOrNull()

    /** When the last owner mail of [policy] was sent, in UTC; null when there was none. */
    open fun lastSent(policy: NotificationPolicy): java.time.Instant? =
        notifications.lastSentAt(policy.name)?.toInstant(ZoneOffset.UTC)

    private fun attempt(id: Long, retry: Boolean, recipient: String, subject: String, text: String, html: String, actor: String, sendId: String): String {
        if (notifications.claim(id, retry, MAX_ATTEMPTS, actor, sendId, now()) != 1) return "SKIPPED"
        val detail = try {
            val images = if (html.contains("cid:${EmailTemplateRenderer.LOGO_CID}")) templates.loadLogoInlineImage() else emptyMap()
            if (email.sendEmailWithInlineImages(recipient, subject, text, html, images).get()) null else "NOT_ACCEPTED"
        } catch (e: Exception) {
            log.warn("GitHub notification send failed, recipientDomain={}, exceptionType={}", OwnerEmails.domainOf(recipient), e.javaClass.simpleName)
            "SEND_ERROR"
        }
        if (detail == null) notifications.markSent(id, now()) else notifications.markFailed(id, detail)
        return if (detail == null) "SENT" else "FAILED"
    }

    private fun DeliveryReport.count(outcome: String, recipient: String): DeliveryReport = when (outcome) {
        "SENT" -> copy(sent = sent + 1, sentRecipients = sentRecipients + recipient)
        "FAILED" -> copy(failed = failed + 1, failedRecipients = failedRecipients + recipient)
        "ALREADY_SENT" -> copy(alreadySent = alreadySent + 1)
        else -> copy(skippedFailed = skippedFailed + 1)
    }

    private fun now(): LocalDateTime = LocalDateTime.now(ZoneOffset.UTC)

    companion object {
        const val MAX_ATTEMPTS = 5
        private const val RETRY_BATCH = 500

        /** SHA-256 of `policy|recipient|period|sorted repo ids|content hash`; stable for the same content. */
        fun eventKey(policy: NotificationPolicy, recipient: String, period: String, repoIds: List<Long>, fingerprint: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest("${policy.name}|${recipient.trim().lowercase()}|$period|${repoIds.sorted().joinToString(",")}|$fingerprint".toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
