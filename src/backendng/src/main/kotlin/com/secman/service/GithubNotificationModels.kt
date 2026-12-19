package com.secman.service

import io.micronaut.serde.annotation.Serdeable
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.IsoFields

/** Hex SHA-256 of [parts], joined with a separator that cannot occur in them. */
fun contentFingerprint(vararg parts: Any?): String =
    MessageDigest.getInstance("SHA-256").digest(parts.joinToString("\u0001") { it?.toString() ?: "" }.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

/** The ISO week of [now] in UTC, e.g. `2026-W51`: the outbox period of DIGEST and NON_DECREASE. */
fun isoWeekPeriod(now: Instant): String {
    val date = now.atOffset(ZoneOffset.UTC)
    return "%d-W%02d".format(date.get(IsoFields.WEEK_BASED_YEAR), date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR))
}

/** The three manual notification policies (design 6.1). */
enum class NotificationPolicy(val wire: String) {
    DIGEST("digest"), NON_DECREASE("non-decrease"), NEW_CRITICAL("new-critical");

    companion object {
        /** Accepts `digest`, `non-decrease`, `NON_DECREASE` and so on; null for anything else. */
        fun parse(raw: String?): NotificationPolicy? {
            val key = raw?.trim()?.replace('-', '_')?.uppercase() ?: return null
            return entries.firstOrNull { it.name == key }
        }
    }
}

/** Severities a mail may be about. `low` is never notified. */
object NotifySeverity {
    private val ORDER = listOf("critical", "high", "medium")

    /** The lower-case level for [raw], or null when it is not one of critical, high or medium. */
    fun parse(raw: String?): String? = raw?.trim()?.lowercase()?.takeIf { it in ORDER }

    /** [minimum] and everything more severe. */
    fun from(minimum: String): List<String> = ORDER.take(ORDER.indexOf(minimum) + 1)
}

/** Body of the preview and send calls (REST, MCP). `allowedDomains` null = no restriction, empty = nothing allowed. */
@Serdeable
data class NotificationRequest(
    val policy: String = "",
    val minSeverity: String? = null,
    val allowedDomains: List<String>? = null,
    val onlyRepositoryId: Long? = null,
    val retryFailed: Boolean = false,
    val force: Boolean = false
)

/** A validated request. */
data class NotificationQuery(
    val policy: NotificationPolicy,
    val minSeverity: String,
    val call: RecipientCall,
    val onlyRepositoryId: Long? = null,
    val force: Boolean = false
)

/** One mail the run will send (or did): the owner or oversight message with everything the outbox needs. */
data class PlannedMail(
    val kind: String,
    val recipient: String,
    val subject: String,
    val text: String,
    val html: String,
    val repoIds: List<Long>,
    val repositories: List<String>,
    /** Stable digest of what the mail is about (counts, alert numbers); not the age text, so the event key survives a day. */
    val fingerprint: String
)

/** Oversight section titles, shared by the planner and the oversight mail. */
object OversightSections {
    const val UNOWNED = "Repositories without an owner"
    const val REJECTED = "Owner addresses rejected by the domain filter"
    const val INVALID_PROPERTY = "Repositories with an invalid owner custom property"
    const val NOT_IMPROVING = "Alerts not improving"
    const val UNREADABLE = "Repositories whose alerts could not be read"
    val ORDER = listOf(UNOWNED, REJECTED, INVALID_PROPERTY, NOT_IMPROVING, UNREADABLE)
}

/** What a run would mail; built identically for a preview and a send. */
data class NotificationPlan(
    val query: NotificationQuery,
    val selected: Int,
    val ownerMails: List<PlannedMail>,
    val oversightSections: Map<String, List<String>>,
    val exceptedRepos: List<String>,
    val unownedRepos: List<String>,
    val rejectedByDomain: List<String>
) {
    val hasOversight: Boolean get() = oversightSections.values.any { it.isNotEmpty() }
}

/** One mail of a result: who, what about, and its delivery state. */
@Serdeable
data class PlannedMailDto(val kind: String, val recipient: String, val subject: String, val repositories: List<String>, val status: String)

/** The result of a preview or a send. Recipient addresses appear here (an ADMIN-class response) but never in logs. */
@Serdeable
data class NotificationResult(
    val status: String,
    val policy: String,
    val dryRun: Boolean,
    val sendId: String?,
    val period: String,
    val minSeverity: String,
    val reposSelected: Int,
    val ownerMails: Int,
    val oversightMails: Int,
    val sent: Int,
    val failed: Int,
    val alreadySent: Int,
    val skippedFailed: Int,
    val retried: Int,
    val oversightUndeliverable: Boolean,
    val oversightRecipients: List<String>,
    val unownedRepos: List<String>,
    val rejectedByDomain: List<String>,
    val exceptedRepos: List<String>,
    val oversight: Map<String, List<String>>,
    val mails: List<PlannedMailDto>
)

/** One row of the outbox log. */
@Serdeable
data class GithubNotificationLogEntry(
    val id: Long,
    val policy: String,
    val period: String,
    val kind: String,
    val recipient: String,
    val status: String,
    val attempts: Int,
    val repoCount: Int,
    val detail: String?,
    val actor: String?,
    val sendId: String?,
    val lastAttemptAt: Instant?,
    val sentAt: Instant?,
    val createdAt: Instant
)

/** A page of the outbox log. */
@Serdeable
data class GithubNotificationLogPage(val content: List<GithubNotificationLogEntry>, val totalElements: Long, val page: Int, val size: Int)
