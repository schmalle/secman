package com.secman.domain

/**
 * Catalogue of events a user can subscribe to for chat delivery (Slack, Telegram, …).
 *
 * Deliberately a closed enum rather than free-form strings: the per-user subscription
 * table stores the enum name, the UI renders the catalogue generically from [entries],
 * and an unknown value coming in over the API is rejected instead of silently persisted
 * as a subscription that never fires.
 *
 * Adding a new reportable event is a two-step change: add a constant here, and publish a
 * [com.secman.event.ChatNotificationEvent] with it from wherever the event actually
 * completes. Nothing else — the settings APIs, the settings UI and the dispatcher all
 * derive from this enum, for every channel.
 */
enum class NotificationEventType(
    val displayName: String,
    val description: String
) {
    CROWDSTRIKE_REPORT_COMPLETED(
        "New CrowdStrike report completed",
        "A CrowdStrike vulnerability import run finished. Reports how many servers were " +
            "processed and how many vulnerabilities were imported."
    ),

    AWS_ACCOUNT_IMPORT_COMPLETED(
        "New AWS account import completed",
        "An AWS account / user-mapping import finished. Reports how many mappings were " +
            "processed and which AWS accounts SecMan had never seen before."
    ),

    INTEGRATION_SCAN_FAILED(
        "Integration scan failed or partial",
        "A registered integration submitted an unsuccessful scan. Details remain in the access-controlled Integration Results page."
    ),

    INTEGRATION_STALE(
        "Integration coverage stale",
        "A registered integration has targets past their configured freshness threshold."
    ),

    CROWDSTRIKE_RECONCILE_ABORTED(
        "CrowdStrike reconcile sweep aborted",
        "A post-import stale-row reconcile sweep was refused by a safety brake " +
            "(suspected empty/partial import or an untranslatable clock skew). No rows " +
            "were deleted — the import run should be investigated."
    ),

    INACTIVE_USER_CLEANUP_COMPLETED(
        "Inactive user cleanup finished",
        "The nightly inactive-user cleanup ran. Reports how many accounts were deleted, " +
            "warned or skipped, and whether the safety brake stopped the deletions."
    ),

    ISMS_ITEMS_OVERDUE(
        "ISMS items overdue",
        "Daily reminder that ISMS document reviews, corrective actions or risk treatments are past " +
            "their due date. Details stay in the access-controlled ISMS dashboard."
    ),

    PQC_READINESS_DEGRADED(
        "Post-quantum readiness got worse",
        "A scanned endpoint moved from a post-quantum key exchange to a classical one. Details stay " +
            "behind the access-controlled post-quantum readiness page."
    );

    companion object {
        /**
         * Parse an API-supplied event type name. Returns null for unknown or blank
         * values so callers can turn it into a 400 rather than a silent no-op.
         */
        fun fromNameOrNull(raw: String?): NotificationEventType? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            return entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
        }
    }
}
