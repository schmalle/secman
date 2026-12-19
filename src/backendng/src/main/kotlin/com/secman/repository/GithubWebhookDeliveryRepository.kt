package com.secman.repository

import com.secman.domain.GithubWebhookDelivery
import io.micronaut.data.annotation.Query
import io.micronaut.data.jpa.repository.JpaRepository
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.micronaut.data.annotation.Repository
import java.time.Instant

/** Webhook delivery rows; every read is paged or bounded. */
@Repository
interface GithubWebhookDeliveryRepository : JpaRepository<GithubWebhookDelivery, Long> {

    fun existsByDeliveryId(deliveryId: String): Boolean

    fun findByDeliveryId(deliveryId: String): java.util.Optional<GithubWebhookDelivery>

    fun countByStatus(status: String): Long

    /** Oldest first, for the worker; the pageable carries the batch size. */
    fun findByStatusOrderByIdAsc(status: String, pageable: Pageable): List<GithubWebhookDelivery>

    /** Newest first, for the admin view. */
    fun findAllOrderByIdDesc(pageable: Pageable): Page<GithubWebhookDelivery>

    /** The newest delivery of one connection, for the status report. */
    fun findFirstByConnectionIdOrderByIdDesc(connectionId: Long): GithubWebhookDelivery?

    /** Guarded claim: succeeds (1) for exactly one worker, because only a QUEUED row matches. */
    @Query("UPDATE GithubWebhookDelivery d SET d.status = 'PROCESSING', d.claimedAt = :now WHERE d.id = :id AND d.status = 'QUEUED'")
    fun claim(id: Long, now: Instant): Int

    /** Puts rows whose worker vanished (a restart mid-run) back in the queue. */
    @Query("UPDATE GithubWebhookDelivery d SET d.status = 'QUEUED', d.claimedAt = NULL WHERE d.status = 'PROCESSING' AND d.claimedAt < :before")
    fun requeueStale(before: Instant): Int

    @Query("DELETE FROM GithubWebhookDelivery d WHERE d.receivedAt < :cutoff")
    fun purgeReceivedBefore(cutoff: Instant): Int
}
