package com.secman.service

import com.secman.domain.GithubAppConfig
import com.secman.domain.GithubWebhookDelivery
import com.secman.domain.GithubWebhookRouting
import com.secman.domain.GithubWebhookStatus
import com.secman.repository.GithubAppConfigRepository
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant

/** Totals of one drain pass, for the log and the tests. */
data class GithubWebhookDrainResult(
    val claimed: Int = 0,
    val done: Int = 0,
    val ignored: Int = 0,
    val failed: Int = 0,
    val coalesced: Int = 0,
    val requeued: Int = 0,
    val purged: Int = 0
)

/**
 * Drains the webhook queue: claims a bounded batch of QUEUED deliveries and processes each one by
 * re-reading GitHub (see [GithubWebhookRefreshService]); the delivery body never decides a count or an owner.
 *
 * - It does not take the import lease. A running import and a webhook refresh both write a repository
 *   under the per-repository row lock, and each writes a fresher read than what it replaces.
 * - Deliveries of a connection that is disabled, or of an installation the connection does not import
 *   (pin or allowed organizations), end IGNORED, so a webhook cannot widen what the import reads.
 * - Several deliveries for the same repository in one batch refresh it once: the refresh happens after
 *   all of them were received, so it already reflects them.
 * - A claimed row stuck in PROCESSING (a restart mid-run) is queued again after [STALE_AFTER].
 */
@Singleton
open class GithubWebhookWorker(
    private val store: GithubWebhookStore,
    private val refresh: GithubWebhookRefreshService,
    private val configs: GithubAppConfigRepository,
    private val client: GithubAppClientService,
    private val hostPolicy: GithubApiHostPolicy,
    private val settings: GithubWebhookSettings
) {
    private val log = LoggerFactory.getLogger(GithubWebhookWorker::class.java)

    /** Installations a connection imports, read at most once per pass. */
    private class PassState {
        val installations = HashMap<Long, Map<Long, GithubAppClientService.InstallationDto>>()
        val refreshed = HashSet<Pair<Long, Long>>()
        var result = GithubWebhookDrainResult()
    }

    /** One pass; never throws, so the scheduler keeps firing. */
    open fun drain(now: Instant = Instant.now()): GithubWebhookDrainResult {
        val requeued = store.requeueStale(now.minus(STALE_AFTER))
        val purged = store.purgeBefore(now.minus(Duration.ofDays(settings.retentionDays)))
        val state = PassState()
        state.result = GithubWebhookDrainResult(requeued = requeued, purged = purged)
        val batch = store.claimBatch(settings.drainBatch, now)
        state.result = state.result.copy(claimed = batch.size)
        for (delivery in batch) {
            val outcome = processSafely(delivery, state)
            store.finish(delivery.id!!, outcome.status, outcome.detail, Instant.now())
            state.result = tally(state.result, outcome)
            log.info(
                "GitHub webhook processed: delivery={} event={} connection={} outcome={}",
                delivery.deliveryId, delivery.event, delivery.connectionId, outcome.status
            )
        }
        return state.result
    }

    private fun tally(result: GithubWebhookDrainResult, outcome: GithubWebhookOutcome) = when {
        outcome.detail == COALESCED -> result.copy(done = result.done + 1, coalesced = result.coalesced + 1)
        outcome.status == GithubWebhookStatus.DONE -> result.copy(done = result.done + 1)
        outcome.status == GithubWebhookStatus.IGNORED -> result.copy(ignored = result.ignored + 1)
        else -> result.copy(failed = result.failed + 1)
    }

    private fun processSafely(delivery: GithubWebhookDelivery, state: PassState): GithubWebhookOutcome = try {
        processDelivery(delivery, state)
    } catch (e: GithubAppClientService.GithubRateLimitedException) {
        log.warn("GitHub webhook {}: rate limited", delivery.deliveryId)
        GithubWebhookOutcome(GithubWebhookStatus.FAILED, "rate limited")
    } catch (e: GithubAppClientService.GithubApiException) {
        log.warn("GitHub webhook {}: GitHub read failed (HTTP {})", delivery.deliveryId, e.status)
        GithubWebhookOutcome(GithubWebhookStatus.FAILED, if (e.status > 0) "GitHub read failed (HTTP ${e.status})" else "GitHub read failed")
    } catch (e: Exception) {
        log.error("GitHub webhook {} failed", delivery.deliveryId, e)
        GithubWebhookOutcome(GithubWebhookStatus.FAILED, "processing error")
    }

    /** Routes one claimed delivery to the matching GitHub re-read; ignores connections and installations this instance does not import. */
    private fun processDelivery(delivery: GithubWebhookDelivery, state: PassState): GithubWebhookOutcome {
        val config = configs.findById(delivery.connectionId).orElse(null)
            ?: return GithubWebhookOutcome(GithubWebhookStatus.IGNORED, "connection no longer exists")
        if (!config.isActive) return GithubWebhookOutcome(GithubWebhookStatus.IGNORED, "connection disabled")
        hostPolicy.requireAllowed(config.effectiveApiBaseUrl())
        val repoId = delivery.repoGithubId
        if (delivery.routing == GithubWebhookRouting.REDISCOVER) {
            return refresh.markForRediscovery(config, requireNotNull(repoId))
        }
        val installation = installationOf(config, delivery.installationId, state)
            ?: return GithubWebhookOutcome(GithubWebhookStatus.IGNORED, "installation not imported by this connection")
        return when (delivery.routing) {
            GithubWebhookRouting.REFRESH_REPO -> refreshOnce(config, installation, requireNotNull(repoId), state)
            GithubWebhookRouting.INSTALLATION_REPOS ->
                refresh.refreshInstallationRepositories(config, installation, parseIds(delivery.repoIds))
            else -> GithubWebhookOutcome(GithubWebhookStatus.IGNORED, "unsupported routing")
        }
    }

    private fun refreshOnce(
        config: GithubAppConfig,
        installation: GithubAppClientService.InstallationDto,
        repoId: Long,
        state: PassState
    ): GithubWebhookOutcome {
        if (!state.refreshed.add(config.id!! to repoId)) return GithubWebhookOutcome(GithubWebhookStatus.DONE, COALESCED)
        return refresh.refreshRepository(config, installation, repoId)
    }

    private fun installationOf(
        config: GithubAppConfig,
        installationId: Long?,
        state: PassState
    ): GithubAppClientService.InstallationDto? {
        if (installationId == null) return null
        val imported = state.installations.getOrPut(config.id!!) {
            client.selectInstallations(config, client.listInstallations(config)).associateBy { it.installationId }
        }
        return imported[installationId]
    }

    private fun parseIds(csv: String?): List<Long> =
        csv?.split(',')?.mapNotNull { it.trim().toLongOrNull() }?.filter { it > 0 }.orEmpty()

    companion object {
        val STALE_AFTER: Duration = Duration.ofMinutes(15)
        const val COALESCED = "coalesced with an earlier delivery of this pass"
    }
}
