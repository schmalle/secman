package com.secman.repository

import com.secman.domain.GithubRepoDependabotAlert
import io.micronaut.data.annotation.Repository
import io.micronaut.data.jpa.repository.JpaRepository

/**
 * Repository for per-repo Dependabot alert rows. A successful read upserts the rows of one
 * repository by alert number and deletes the ones that are no longer open (current state only).
 */
@Repository
interface GithubRepoDependabotAlertRepository : JpaRepository<GithubRepoDependabotAlert, Long> {

    fun findByGithubRepositoryId(githubRepositoryId: Long): List<GithubRepoDependabotAlert>

    /** One severity of a repository's open alerts, newest update first (MCP/REST read). */
    fun findByGithubRepositoryIdAndSeverityIgnoreCase(
        githubRepositoryId: Long,
        severity: String
    ): List<GithubRepoDependabotAlert>

    /** Open alerts of many repositories at the given severities (lower case), for one notification batch. */
    fun findByGithubRepositoryIdInAndSeverityIn(
        githubRepositoryIds: Collection<Long>,
        severities: Collection<String>
    ): List<GithubRepoDependabotAlert>

    fun deleteByGithubRepositoryId(githubRepositoryId: Long): Long
}
