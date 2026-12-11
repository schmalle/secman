package com.secman.service

import com.secman.domain.User
import com.secman.dto.IntegrationPrivacyNotificationAck
import com.secman.dto.IntegrationPrivacyNotificationRequest
import com.secman.dto.PrivacyTraceLocation
import com.secman.repository.AssetRepository
import com.secman.repository.UserRepository
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory

/**
 * Mails a source scanner's personal-data inventory through SecMan's own email backend
 * ([EmailSender]: the active SMTP or Amazon SES configuration), so scanners hold no mail credentials.
 *
 * Only the scanner's assigned service user may call it, only for a subject whose asset it can access
 * (the same check as `POST /runs`), and only to enabled SecMan users holding DPMANAGER. The payload
 * carries rules, categories, file paths and line numbers; it never carries source text or data values.
 * Mail is sent after the authorization transaction has finished, never inside one.
 */
@Singleton
open class IntegrationPrivacyNotificationService(
    private val writer: IntegrationRunWriter,
    private val users: UserRepository,
    private val assets: AssetRepository,
    private val emailSender: EmailSender,
    private val renderer: EmailTemplateRenderer,
    private val limiter: AccountOnboardingRateLimiter
) {
    private val log = LoggerFactory.getLogger(IntegrationPrivacyNotificationService::class.java)

    /**
     * Mails the inventory to registered data protection managers only. Authorization runs first so an
     * outsider learns nothing from validation; recipients are resolved to users so the source checker
     * cannot turn SecMan's mail backend into a relay for arbitrary addresses.
     */
    fun send(request: IntegrationPrivacyNotificationRequest, auth: Authentication): IntegrationPrivacyNotificationAck {
        writer.authorize(request.scannerId, request.subjectId, auth)
        validate(request)
        val recipients = request.recipients.map { address ->
            users.findByEmailIgnoreCase(address.trim()).orElse(null)
                ?.takeIf { it.enabled && it.hasRole(User.Role.DPMANAGER) }
                ?: invalid("Every recipient must be an enabled SecMan user with the DPMANAGER role")
        }.distinctBy { it.id }
        if (!limiter.tryAcquire(AccountOnboardingRateLimiter.Bucket.PRIVACY_NOTIFICATION, "scanner:${request.scannerId}")) {
            throw HttpStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many privacy notifications for this scanner")
        }
        val subjectName = subjectName(request.subjectId)
        val message = render(request, subjectName)
        val delivered = recipients.count { user ->
            emailSender.sendEmail(message.copy(to = user.email)).success
        }
        val failed = recipients.size - delivered
        log.info("Privacy inventory mailed: actor={} scannerId={} subjectId={} recipientIds={} delivered={} failed={}",
            logSafe(auth.name), request.scannerId, request.subjectId, recipients.map { it.id }, delivered, failed)
        return IntegrationPrivacyNotificationAck(request.scannerId, request.subjectId, delivered, failed)
    }

    private fun subjectName(subjectId: Long): String =
        writer.subjectAssetId(subjectId)?.let { assets.findById(it).orElse(null)?.name } ?: "subject $subjectId"

    /** Builds one message for every recipient; each value is bounded and HTML-escaped in the HTML part. */
    internal fun render(request: IntegrationPrivacyNotificationRequest, subjectName: String): EmailSender.EmailMessage {
        val inventory = request.inventory
        // Ordered: caller-supplied values are substituted last so they cannot expand another placeholder.
        val values = linkedMapOf(
            "traces" to inventory.traces.toString(),
            "specialCategories" to yesNo(inventory.specialCategories),
            "lifecycleEvidence" to yesNo(inventory.lifecycleEvidence),
            "dataInRepository" to yesNo(inventory.dataInRepository),
            "scanStatus" to (request.scanStatus ?: "unknown"),
            "revision" to (request.revision ?: "unknown"),
            "subject" to plain(subjectName, 200),
            "categories" to inventory.categories.entries.sortedBy { it.key }
                .joinToString("\n") { "- ${it.key}: ${it.value} file(s)" }.ifEmpty { "- none" },
            "locations" to locations(request.locations)
        )
        return EmailSender.EmailMessage(
            to = "",
            subject = "SecMan personal-data inventory: ${plain(subjectName, 150)}",
            htmlBody = renderer.render(renderer.readHtml(TEMPLATE), values, escape = true),
            plainTextBody = renderer.render(renderer.readText(TEMPLATE), values, escape = false)
        )
    }

    private fun locations(rows: List<PrivacyTraceLocation>): String =
        rows.joinToString("\n") { row ->
            "- [${row.severity}] ${row.rule} ${row.category} ${plain(row.file, MAX_PATH)}" + (row.line?.let { ":$it" } ?: "")
        }.ifEmpty { "- none" }

    /** Accepts only counts, closed vocabularies and file:line pairs, so no scanner or model free text reaches mail. */
    internal fun validate(request: IntegrationPrivacyNotificationRequest) {
        if (request.recipients.isEmpty() || request.recipients.size > MAX_RECIPIENTS) invalid("1 to $MAX_RECIPIENTS recipients are required")
        if (request.recipients.any { it.length > 254 || !EMAIL.matches(it.trim()) }) invalid("Recipients must be plain email addresses")
        if (request.locations.size > MAX_LOCATIONS) invalid("At most $MAX_LOCATIONS locations are accepted")
        val inventory = request.inventory
        if (inventory.traces < 0 || inventory.categories.size > MAX_CATEGORIES ||
            inventory.categories.any { !CATEGORY.matches(it.key) || it.value < 0 }) invalid("Invalid inventory summary")
        if (request.revision != null && !REVISION.matches(request.revision)) invalid("Revision must be a commit hash")
        if (request.scanStatus != null && request.scanStatus !in SCAN_STATUSES) invalid("Unknown scan status")
        request.locations.forEach { row ->
            if (!RULE.matches(row.rule) || !CATEGORY.matches(row.category) || row.severity !in SEVERITIES ||
                row.file.isBlank() || row.file.length > MAX_PATH || (row.line != null && row.line < 1)) {
                invalid("Invalid trace location")
            }
        }
    }

    private fun yesNo(value: Boolean) = if (value) "yes" else "no"
    private fun plain(value: String, max: Int) = value.filterNot { it.isISOControl() }.take(max)
    private fun invalid(message: String): Nothing = throw HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, message)

    companion object {
        const val TEMPLATE = "integration-privacy-inventory"
        const val MAX_RECIPIENTS = 5
        const val MAX_LOCATIONS = 500
        const val MAX_CATEGORIES = 20
        const val MAX_PATH = 1024
        private val EMAIL = Regex("[A-Za-z0-9._%+-]{1,64}@(?:[A-Za-z0-9-]{1,63}\\.)+[A-Za-z]{2,24}")
        private val RULE = Regex("PDP-[A-Z]{2,12}(?:-[A-Z]{2,12}){0,3}")
        private val CATEGORY = Regex("[a-z][a-z-]{0,39}")
        private val REVISION = Regex("[0-9a-f]{7,64}")
        private val SEVERITIES = setOf("info", "low", "medium")
        private val SCAN_STATUSES = setOf("COMPLETE", "PARTIAL", "FAILED", "BLOCKED", "PREFLIGHT", "INTERRUPTED")
    }
}
