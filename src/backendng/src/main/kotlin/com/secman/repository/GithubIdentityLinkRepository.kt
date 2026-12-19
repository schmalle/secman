package com.secman.repository

import com.secman.domain.GithubIdentityLink
import com.secman.domain.GithubIdentitySource
import io.micronaut.data.annotation.Repository
import io.micronaut.data.jpa.repository.JpaRepository
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable

/** Identity links; lookups are batched by login so one discovery page needs one query. */
@Repository
interface GithubIdentityLinkRepository : JpaRepository<GithubIdentityLink, Long> {

    fun findByGithubInstanceAndGithubLoginAndSource(instance: String, login: String, source: GithubIdentitySource): GithubIdentityLink?

    fun findByGithubInstanceAndGithubUserIdAndSource(instance: String, userId: Long, source: GithubIdentitySource): GithubIdentityLink?

    /** Batch lookup of the logins one discovery page needs. */
    fun findByGithubInstanceAndGithubLoginIn(instance: String, logins: Collection<String>): List<GithubIdentityLink>

    fun findByGithubLoginContainsIgnoreCaseOrEmailContainsIgnoreCase(login: String, email: String, pageable: Pageable): Page<GithubIdentityLink>
}
