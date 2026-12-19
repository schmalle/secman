package com.secman.dto

import com.fasterxml.jackson.annotation.JsonProperty
import io.micronaut.serde.annotation.Serdeable
import java.time.Instant

/*
 * Wire shapes of `POST /api/integrations/v1/dependabot-snapshots` (contract `dependabot-snapshot-v1.json`).
 * Every field is nullable with a default so a missing field becomes a field-keyed 422 from the validator
 * instead of a deserialisation error; there is no polymorphism and no `@JsonTypeInfo` anywhere.
 */

/** One page of a collector run. */
data class DependabotSnapshotRequest(
    val schemaVersion: Int? = null,
    val scannerId: Long? = null,
    val instance: String? = null,
    val collectedAt: String? = null,
    val complete: Boolean? = null,
    val repositories: List<DependabotRepositoryInput>? = null
)

/** One repository of a page: identity, alert status, counts, alerts and the raw owner evidence. */
data class DependabotRepositoryInput(
    val githubRepoId: Long? = null,
    val fullName: String? = null,
    val archived: Boolean? = null,
    val visibility: String? = null,
    val defaultBranch: String? = null,
    val pushedAt: String? = null,
    val alertsStatus: String? = null,
    val counts: DependabotCountsInput? = null,
    val alerts: List<DependabotAlertInput>? = null,
    val ownerEvidence: DependabotOwnerEvidenceInput? = null
)

/** Open alert counts by severity; only meaningful when the status is OK. */
data class DependabotCountsInput(val critical: Int? = null, val high: Int? = null, val medium: Int? = null, val low: Int? = null)

/** One open Dependabot alert as the collector read it. */
data class DependabotAlertInput(
    val number: Int? = null,
    val severity: String? = null,
    @param:JsonProperty("package") val packageName: String? = null,
    val ecosystem: String? = null,
    val ghsaId: String? = null,
    val cveId: String? = null,
    val manifestPath: String? = null,
    val vulnerableVersionRange: String? = null,
    val firstPatchedVersion: String? = null,
    val htmlUrl: String? = null,
    val createdAt: String? = null
)

/** Raw evidence only; SecMan applies its own rules and never reads a resolved recipient from here. */
data class DependabotOwnerEvidenceInput(
    val customProperties: Map<String, String?>? = null,
    val codeowners: DependabotCodeownersInput? = null,
    val teamMaintainers: Map<String, List<DependabotUserInput>>? = null,
    val admins: List<DependabotUserInput>? = null,
    val signedCommitters: List<DependabotCommitterInput>? = null
)

/** The CODEOWNERS file the collector selected: its repository path and text. */
data class DependabotCodeownersInput(val path: String? = null, val text: String? = null)

/** A GitHub account by login and numeric id. */
data class DependabotUserInput(val login: String? = null, val id: Long? = null)

/** A signature-verified committer: login, id, address, commit count in the lookback and the last commit time. */
data class DependabotCommitterInput(
    val login: String? = null,
    val id: Long? = null,
    val email: String? = null,
    val commits: Int? = null,
    val lastAt: String? = null
)

/** What the collector gets back: the totals of this page and the run it belongs to. */
@Serdeable
data class DependabotSnapshotAck(
    val scannerId: Long,
    val collectedAt: Instant,
    val accepted: Int,
    val duplicates: Int,
    val removed: Int,
    val runId: Long,
    /** Repositories of this page that could not be written (name clash with another repository, for example). */
    val failed: Int = 0
)

/** R32: one registered collector with its last submission. */
@Serdeable
data class DependabotCollectorDto(
    val scannerId: Long,
    val name: String,
    val githubInstance: String?,
    val enabled: Boolean,
    val serviceUserId: Long,
    val lastSubmissionAt: Instant?,
    val lastCollectedAt: Instant?,
    val lastRunId: Long?,
    val lastRunStatus: String?,
    val lastRunRepositories: Int,
    val repositories: Long
)
