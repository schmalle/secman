package com.secman.service

import com.secman.domain.NotificationLog
import com.secman.domain.NotificationType
import com.secman.domain.PqcObservation
import com.secman.dto.PqcSendRecipient
import com.secman.dto.PqcSendRequest
import com.secman.dto.PqcSendResponse
import com.secman.repository.NotificationLogRepository
import com.secman.repository.UserRepository
import com.secman.util.EmailAddressValidator
import io.micronaut.context.annotation.Value
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One status mail per owner about systems that are not or only partly post-quantum ready.
 *
 * With a cloud account the recipients come from [AwsAccountRecipientResolver]. Without an account,
 * or when it resolves to nobody, the asset owner counts, and only when it names an existing SecMan
 * user, because any editor of an asset can type an address into that field. Only endpoints observed
 * within the maximum age are considered. Deliberately not transactional: it sends SMTP.
 */
@Singleton
open class PqcOwnerMailService(
    private val store: PqcOwnerMailStore,
    private val recipientResolver: AwsAccountRecipientResolver,
    private val users: UserRepository,
    private val logs: NotificationLogRepository,
    private val email: EmailService,
    private val templates: EmailTemplateRenderer,
    private val settings: AppSettingsService,
    @Value("\${secman.pqc.owner-mail.reminder-days:30}") private val reminderDays: Long,
    @Value("\${secman.pqc.owner-mail.max-age-days:30}") private val maxAgeDays: Long
) {
    private val log = LoggerFactory.getLogger(PqcOwnerMailService::class.java)
    // shortcut: guards one JVM only; needs a database lock if the backend ever runs more than once.
    private val running = AtomicBoolean()

    /** What one run found due, before anything is sent. */
    private class Plan {
        var considered = 0
        val unmapped = mutableListOf<String>()
        val byRecipient = LinkedHashMap<String, MutableList<PqcMailAsset>>()
    }

    /** Sends (or with `dryRun` previews) the mails that are due now. A concurrent call gets 409. */
    open fun send(request: PqcSendRequest, actor: String): PqcSendResponse {
        val only = request.onlyEmail?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (only != null && !EmailAddressValidator.isValidRecipient(only))
            throw HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid recipient address")
        if (!running.compareAndSet(false, true))
            throw HttpStatusException(HttpStatus.CONFLICT, "A PQC notification run is already active")
        try {
            val plan = plan(only, request.force)
            val results = plan.byRecipient.map { (address, assets) ->
                if (request.dryRun) PqcSendRecipient(address, assets.size, false, null) else deliver(address, assets)
            }
            val sent = results.count { it.sent }
            val failed = results.count { it.failureReason != null }
            log.info("PQC owner mail run: actor={} dryRun={} force={} assets={} recipients={} sent={} failed={} unmapped={}",
                logSafe(actor), request.dryRun, request.force, plan.considered, results.size, sent, failed, plan.unmapped.size)
            return PqcSendResponse(if (failed == 0) "SUCCESS" else "PARTIAL", request.dryRun, plan.considered,
                results.size, sent, failed, plan.unmapped.take(50), results)
        } finally {
            running.set(false)
        }
    }

    private fun plan(only: String?, force: Boolean): Plan {
        val plan = Plan()
        val now = Instant.now()
        val reminderCutoff = now.minus(Duration.ofDays(reminderDays))
        val byAccount = HashMap<String, List<String>>()
        val byOwner = HashMap<String, List<String>>()
        var after = 0L
        do {
            val batch = store.batch(after, now.minus(Duration.ofDays(maxAgeDays)), BATCH_SIZE)
            for (asset in batch.assets) {
                plan.considered++
                val account = asset.cloudAccountId?.trim().orEmpty()
                val mapped = if (account.isEmpty()) emptyList()
                    else byAccount.getOrPut(account) { valid(recipientResolver.resolveAwsAccountRecipients(account)) }
                val recipients = mapped.ifEmpty {
                    val owner = asset.owner?.trim().orEmpty()
                    byOwner.getOrPut(owner) { valid(listOfNotNull(userEmail(owner))) }
                }
                if (recipients.isEmpty()) plan.unmapped += logSafe(asset.name)
                val changed = asset.endpoints.maxOfOrNull { it.statusChangedAt } ?: Instant.EPOCH
                recipients.filter { only == null || it == only }.forEach { address ->
                    val last = batch.lastMailed[asset.assetId to address]
                    if (force || last == null || last < changed || last <= reminderCutoff)
                        plan.byRecipient.getOrPut(address) { mutableListOf() }.add(asset)
                }
            }
            after = batch.assets.lastOrNull()?.assetId ?: after
        } while (batch.assets.size == BATCH_SIZE)
        return plan
    }

    private fun userEmail(owner: String): String? =
        if (owner.isEmpty()) null
        else users.findByUsername(owner).or { users.findByEmailIgnoreCase(owner) }.orElse(null)?.email

    private fun valid(addresses: Collection<String>): List<String> =
        addresses.map { it.trim().lowercase() }.filter { EmailAddressValidator.isValidRecipient(it) }.distinct()

    /** Sends one mail and records it at once, so an interrupted run can simply be repeated. */
    private fun deliver(address: String, assets: List<PqcMailAsset>): PqcSendRecipient {
        val delivered = try {
            val (text, html) = bodies(assets)
            email.sendEmail(address, "Action required: ${assets.size} system(s) are not post-quantum ready", text, html)
                .get(EMAIL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (e: Exception) {
            log.warn("PQC owner mail to {} failed ({})", masked(address), e.javaClass.simpleName)
            false
        }
        val failure = if (delivered) null else "Email delivery failed"
        logs.saveAll(assets.map {
            NotificationLog(assetId = it.assetId, assetName = it.name, ownerEmail = address,
                notificationType = NotificationType.PQC_STATUS, status = if (delivered) "SENT" else "FAILED",
                errorMessage = failure)
        })
        return PqcSendRecipient(address, assets.size, delivered, failure)
    }

    /** The text and HTML part; at most [MAX_ROWS] endpoint rows, with the totals stated. */
    private fun bodies(assets: List<PqcMailAsset>): Pair<String, String> {
        val total = assets.sumOf { it.endpoints.size }
        val rows = assets.asSequence().flatMap { asset -> asset.endpoints.asSequence().map { cells(asset, it) } }
            .take(MAX_ROWS).toList()
        val values = mapOf(
            "assetCount" to assets.size.toString(),
            "truncation" to if (total > rows.size) "Showing ${rows.size} of $total affected endpoints." else "",
            "link" to settings.getBaseUrl() + "/vulnerabilities/pqc"
        )
        val text = templates.render(templates.readText(TEMPLATE), values, escape = false)
            .replace("{rows}", rows.joinToString("\n") { it.joinToString(" | ") })
        val html = templates.render(templates.readHtml(TEMPLATE), values, escape = true)
            .replace("{rows}", rows.joinToString("\n") { row ->
                row.joinToString("", "<tr>", "</tr>") { "<td>${templates.escapeHtml(it)}</td>" }
            })
        return text to html
    }

    private fun cells(asset: PqcMailAsset, endpoint: PqcObservation): List<String> {
        val (status, change) = when (endpoint.status) {
            "NO_TLS13" -> "No TLS 1.3" to "Enable TLS 1.3 with X25519MLKEM768"
            "CLASSICAL_ONLY" -> "Classical key exchange only" to "Enable X25519MLKEM768"
            else -> "Post-quantum offered, classical preferred" to "Prefer X25519MLKEM768"
        }
        return listOf(logSafe(asset.name), "${endpoint.host}:${endpoint.port}", status,
            CHECKED_AT.format(endpoint.observedAt), change)
    }

    private fun masked(address: String) = address.take(1) + "***" + address.substring(address.indexOf('@'))

    private companion object {
        const val TEMPLATE = "pqc-owner-status"
        const val BATCH_SIZE = 500
        const val MAX_ROWS = 200
        const val EMAIL_TIMEOUT_SECONDS = 60L
        val CHECKED_AT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC)
    }
}
