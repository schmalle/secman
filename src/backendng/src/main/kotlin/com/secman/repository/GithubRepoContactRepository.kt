package com.secman.repository

import com.secman.domain.GithubContactStatus
import com.secman.domain.GithubRepoContact
import io.micronaut.data.annotation.Query
import io.micronaut.data.annotation.Repository
import io.micronaut.data.jpa.repository.JpaRepository
import java.time.Instant

/** Candidate owners of repositories; reads are batched per page of repositories. */
@Repository
interface GithubRepoContactRepository : JpaRepository<GithubRepoContact, Long> {

    fun findByGithubRepositoryId(githubRepositoryId: Long): List<GithubRepoContact>

    /** Batch read for a page of repositories (no per-repository query). */
    fun findByGithubRepositoryIdIn(githubRepositoryIds: Collection<Long>): List<GithubRepoContact>

    fun findByIdAndGithubRepositoryId(id: Long, githubRepositoryId: Long): GithubRepoContact?

    /** Retention: suggestions not seen since [cutoff]. Manual decisions (CONFIRMED, REJECTED) are kept. */
    @Query("DELETE FROM GithubRepoContact c WHERE c.status = :status AND c.lastSeenAt < :cutoff")
    fun deleteByStatusAndLastSeenBefore(status: GithubContactStatus, cutoff: Instant): Int
}
