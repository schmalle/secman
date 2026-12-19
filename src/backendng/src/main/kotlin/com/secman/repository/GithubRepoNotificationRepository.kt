package com.secman.repository

import com.secman.domain.GithubRepoNotification
import io.micronaut.data.annotation.Query
import io.micronaut.data.annotation.Repository
import io.micronaut.data.jpa.repository.JpaRepository
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import java.time.LocalDateTime
import java.util.Optional

/**
 * Outbox of the GitHub owner notifications. Reserve with [reserve] (INSERT IGNORE on the unique event
 * key), claim, send outside any transaction, then [finish]; the pattern of OwnerMailNotificationRepository.
 */
@Repository
interface GithubRepoNotificationRepository : JpaRepository<GithubRepoNotification, Long> {

    fun findByEventKey(eventKey: String): Optional<GithubRepoNotification>

    /** 1 when the row was reserved, 0 when an identical event already exists. Every value is bound. */
    @Query(
        value = """
        INSERT IGNORE INTO github_repo_notification
            (event_key, policy, period, recipient, kind, repo_ids, status, attempts, actor, send_id,
             subject, body_text, body_html, created_at)
        VALUES (:eventKey, :policy, :period, :recipient, :kind, :repoIds, 'PENDING', 0, :actor, :sendId,
                :subject, :bodyText, :bodyHtml, :now)
        """,
        nativeQuery = true
    )
    fun reserve(
        eventKey: String, policy: String, period: String, recipient: String, kind: String, repoIds: String?,
        actor: String?, sendId: String?, subject: String, bodyText: String, bodyHtml: String, now: LocalDateTime
    ): Int

    /** Takes a fresh PENDING row (never attempted) or, with [retry], a FAILED one below [maxAttempts]. */
    @Query(
        """UPDATE GithubRepoNotification n SET n.status = 'PENDING', n.attempts = n.attempts + 1,
           n.lastAttemptAt = :now, n.actor = :actor, n.sendId = :sendId
           WHERE n.id = :id AND n.attempts < :maxAttempts
           AND ((:retry = false AND n.status = 'PENDING' AND n.attempts = 0)
                OR (:retry = true AND n.status = 'FAILED'))"""
    )
    fun claim(id: Long, retry: Boolean, maxAttempts: Int, actor: String?, sendId: String?, now: LocalDateTime): Int

    /** Marks the claimed row sent and drops the stored bodies. */
    @Query(
        """UPDATE GithubRepoNotification n SET n.status = 'SENT', n.detail = NULL, n.sentAt = :now,
           n.bodyText = NULL, n.bodyHtml = NULL WHERE n.id = :id AND n.status = 'PENDING'"""
    )
    fun markSent(id: Long, now: LocalDateTime): Int

    /** Marks the claimed row failed with a short code; the bodies stay for a retry. */
    @Query("UPDATE GithubRepoNotification n SET n.status = 'FAILED', n.detail = :detail WHERE n.id = :id AND n.status = 'PENDING'")
    fun markFailed(id: Long, detail: String): Int

    /** Marks a row as refused by the domain filter without sending (retry of a narrowed call). */
    @Query("UPDATE GithubRepoNotification n SET n.status = 'REJECTED_DOMAIN', n.detail = 'DOMAIN_NOT_ALLOWED' WHERE n.id = :id AND n.status = 'FAILED'")
    fun rejectDomain(id: Long): Int

    /** FAILED rows of one policy and period that may still be retried, oldest first. */
    @Query(
        """SELECT n FROM GithubRepoNotification n WHERE n.policy = :policy AND n.period = :period
           AND n.status = 'FAILED' AND n.attempts < :maxAttempts ORDER BY n.id ASC"""
    )
    fun findRetryable(policy: String, period: String, maxAttempts: Int, pageable: Pageable): List<GithubRepoNotification>

    /** The period (send id) of the newest row of a policy; used to find the last NEW_CRITICAL send. */
    @Query("SELECT n.period FROM GithubRepoNotification n WHERE n.policy = :policy AND n.kind = 'OWNER' ORDER BY n.id DESC")
    fun findNewestPeriods(policy: String, pageable: Pageable): List<String>

    /** When the last mail of [policy] was sent (SENT owner rows only); null when none was. */
    @Query("SELECT MAX(n.sentAt) FROM GithubRepoNotification n WHERE n.policy = :policy AND n.kind = 'OWNER' AND n.status = 'SENT'")
    fun lastSentAt(policy: String): LocalDateTime?

    /** One page of the log; an empty [policy] or [status] means no filter. */
    @Query(
        value = """SELECT n FROM GithubRepoNotification n
                   WHERE (:policy = '' OR n.policy = :policy) AND (:status = '' OR n.status = :status)
                   ORDER BY n.id DESC""",
        countQuery = """SELECT COUNT(n) FROM GithubRepoNotification n
                   WHERE (:policy = '' OR n.policy = :policy) AND (:status = '' OR n.status = :status)"""
    )
    fun search(policy: String, status: String, pageable: Pageable): Page<GithubRepoNotification>
}
