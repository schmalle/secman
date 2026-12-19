package com.secman.service

import com.secman.domain.GithubWebhookDelivery
import com.secman.domain.GithubWebhookStatus
import com.secman.repository.GithubRepositoryRepository
import com.secman.repository.GithubWebhookDeliveryRepository
import io.micronaut.data.model.Pageable
import io.micronaut.transaction.annotation.Transactional
import jakarta.inject.Singleton
import java.time.Instant

/**
 * Short database transactions of the webhook queue: claiming, finishing and cleaning delivery rows and
 * the two single-repository writes a delivery can cause. No HTTP call ever happens inside one of them.
 */
@Singleton
open class GithubWebhookStore(
    private val deliveries: GithubWebhookDeliveryRepository,
    private val repositories: GithubRepositoryRepository
) {
    /**
     * Claims up to [limit] QUEUED rows, oldest first. The guarded update succeeds for exactly one worker
     * per row, so two backend instances never process the same delivery.
     */
    @Transactional
    open fun claimBatch(limit: Int, now: Instant): List<GithubWebhookDelivery> =
        deliveries.findByStatusOrderByIdAsc(GithubWebhookStatus.QUEUED, Pageable.from(0, limit))
            .filter { deliveries.claim(it.id!!, now) == 1 }
            .map { it.copy(status = GithubWebhookStatus.PROCESSING, claimedAt = now) }

    /** Ends a claimed delivery; [detail] is a short client-safe code. */
    @Transactional
    open fun finish(id: Long, status: String, detail: String?, now: Instant) {
        val row = deliveries.findById(id).orElse(null) ?: return
        deliveries.update(row.copy(status = status, detail = detail?.take(MAX_DETAIL), processedAt = now))
    }

    /** Re-queues rows whose worker disappeared; returns how many. */
    @Transactional
    open fun requeueStale(before: Instant): Int = deliveries.requeueStale(before)

    /** Deletes deliveries received before [cutoff]; returns how many. */
    @Transactional
    open fun purgeBefore(cutoff: Instant): Int = deliveries.purgeReceivedBefore(cutoff)

    /** Marks the one repository removed; false when it was unknown or already removed. */
    @Transactional
    open fun markRepositoryRemoved(connectionId: Long, instance: String, repoId: Long, now: Instant): Boolean =
        repositories.markRemovedByRepoId(connectionId, instance, repoId, now) > 0

    /** Forgets the last owner resolution of the one repository; false when it is not stored. */
    @Transactional
    open fun clearOwnerDiscovery(connectionId: Long, instance: String, repoId: Long): Boolean =
        repositories.clearOwnerDiscovery(connectionId, instance, repoId) > 0

    private companion object {
        const val MAX_DETAIL = 255
    }
}
