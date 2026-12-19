package com.secman.dto

import com.secman.domain.GithubImportRun
import io.micronaut.serde.annotation.Serdeable
import java.time.Instant

/** API view of an import run; [errors] is the decoded list of sanitised one-line messages. */
@Serdeable
data class GithubImportRunDto(
    val id: Long?,
    val trigger: String,
    val actor: String?,
    val startedAt: Instant,
    val finishedAt: Instant?,
    val status: String,
    val reposSeen: Int,
    val reposOk: Int,
    val reposFailed: Int,
    val reposRemoved: Int,
    val alertsOpen: Int,
    val rateLimited: Boolean,
    val errors: List<String>
) {
    companion object {
        fun of(run: GithubImportRun, errors: List<String>) = GithubImportRunDto(
            id = run.id, trigger = run.trigger.name, actor = run.actor, startedAt = run.startedAt,
            finishedAt = run.finishedAt, status = run.status.name, reposSeen = run.reposSeen,
            reposOk = run.reposOk, reposFailed = run.reposFailed, reposRemoved = run.reposRemoved,
            alertsOpen = run.alertsOpen, rateLimited = run.rateLimited, errors = errors
        )
    }
}
