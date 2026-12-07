package com.secman.repository

import com.secman.domain.IsmsManagementReview
import com.secman.domain.IsmsReviewParticipant
import io.micronaut.data.annotation.Query
import io.micronaut.data.annotation.Repository
import io.micronaut.data.jpa.repository.JpaRepository
import io.micronaut.data.model.Pageable
import java.util.Optional

/** Persistence for management review participants; every list is bounded by the 200-recipient cap or a page. */
@Repository
interface IsmsReviewParticipantRepository : JpaRepository<IsmsReviewParticipant, Long> {
    fun findByReviewIdOrderByIdAsc(reviewId: Long): List<IsmsReviewParticipant>

    fun findByReviewIdAndUserId(reviewId: Long, userId: Long): Optional<IsmsReviewParticipant>

    /** The existing rows of one review for a set of recipients, so an invitation round reads them in one query. */
    fun findByReviewIdAndUserIdIn(reviewId: Long, userIds: Collection<Long>): List<IsmsReviewParticipant>

    fun findByIdIn(ids: Collection<Long>): List<IsmsReviewParticipant>

    fun existsByReviewIdAndUserId(reviewId: Long, userId: Long): Boolean

    fun deleteByReviewId(reviewId: Long)

    /** The caller's own rows for reviews that are still DRAFT, newest review first. */
    @Query(
        """
        SELECT p FROM IsmsReviewParticipant p, IsmsManagementReview r
        WHERE p.reviewId = r.id AND p.userId = :userId AND r.status = com.secman.domain.IsmsReviewStatus.DRAFT
        ORDER BY r.reviewDate DESC, r.id DESC
        """
    )
    fun findOpenByUserId(userId: Long, pageable: Pageable): List<IsmsReviewParticipant>

    /** Batch lookup of the reviews behind a page of participant rows. */
    @Query("SELECT r FROM IsmsManagementReview r WHERE r.id IN :ids")
    fun findReviewsByIds(ids: Collection<Long>): List<IsmsManagementReview>
}
