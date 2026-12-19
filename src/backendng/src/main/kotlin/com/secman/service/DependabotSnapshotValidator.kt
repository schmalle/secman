package com.secman.service

import com.secman.dto.*
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import jakarta.inject.Singleton
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeParseException

/** A validated repository of a snapshot page; evidence is already reduced to the resolver's input types. */
class ValidatedCollectedRepo(
    val githubRepoId: Long,
    val owner: String,
    val name: String,
    val fullName: String,
    val htmlUrl: String,
    val archived: Boolean,
    val visibility: String?,
    val defaultBranch: String?,
    val pushedAt: Instant?,
    val alertsStatus: String,
    val critical: Int, val high: Int, val medium: Int, val low: Int,
    val alerts: List<ValidatedCollectedAlert>,
    val evidence: CollectedEvidence
)

/** A validated open alert; the link is kept only when it points at the scanner's own instance. */
class ValidatedCollectedAlert(
    val number: Int, val severity: String, val packageName: String, val ecosystem: String,
    val ghsaId: String?, val cveId: String?, val manifestPath: String?, val vulnerableVersionRange: String?,
    val firstPatchedVersion: String?, val htmlUrl: String?, val createdAt: Instant?
)

/** Evidence as the owner resolution reads it; signed committers become verified commits (see [GithubCollectorEvidence]). */
class CollectedEvidence(
    val properties: PropertyEvidence,
    val codeowners: CodeownersFile?,
    val teams: Map<String, List<GhUser>>,
    val admins: List<GhUser>,
    val committers: List<CollectedCommitter>
) {
    /** True when the page carried no evidence at all for the repository. */
    val isEmpty: Boolean get() = properties.values.isNullOrEmpty() && codeowners == null && teams.isEmpty() && admins.isEmpty() && committers.isEmpty()

    companion object { val EMPTY = CollectedEvidence(PropertyEvidence(), null, emptyMap(), emptyList(), emptyList()) }
}

/** A signed committer after validation (address normalised, count and date checked). */
class CollectedCommitter(val login: String, val id: Long?, val email: String, val commits: Int, val lastAt: Instant)

/** A page that passed validation: ready to be written. */
class ValidatedSnapshot(
    val scannerId: Long, val instance: String, val collectedAt: Instant, val complete: Boolean,
    val repositories: List<ValidatedCollectedRepo>
)

/**
 * Validates one snapshot page against the contract. Core fields (schema version, instance, times, repository
 * identity, counts, severities, status) are strict: any violation is a 422 naming the field path, never the
 * value. Evidence is advisory and is bounded instead of rejected: an invalid entry or an entry over its limit is
 * dropped, because one odd CODEOWNERS file must not block a whole run. An alert URL that is not an https link on
 * the scanner's own instance is dropped (the alert is kept, its link is not).
 */
@Singleton
class DependabotSnapshotValidator(private val settings: GithubOwnerDiscoverySettings) {

    /** Validates [request] for the scanner bound to [scannerInstance]; throws a 422 naming the first offending field. */
    fun validate(request: DependabotSnapshotRequest, scannerInstance: String, now: Instant = Instant.now()): ValidatedSnapshot {
        if (request.schemaVersion != SCHEMA_VERSION) invalid("schemaVersion")
        val scannerId = request.scannerId?.takeIf { it > 0 } ?: invalid("scannerId")
        val instance = GithubCollectorNames.normalizeInstance(request.instance) ?: invalid("instance")
        if (instance != scannerInstance) invalid("instance")
        val collectedAt = instant(request.collectedAt, "collectedAt")
        if (collectedAt.isAfter(now.plus(CLOCK_SKEW))) invalid("collectedAt")
        val complete = request.complete ?: invalid("complete")
        val repositories = request.repositories ?: invalid("repositories")
        if (repositories.size > MAX_REPOSITORIES) invalid("repositories")
        val seen = HashSet<Long>()
        val validated = repositories.mapIndexed { index, repo -> repository(repo, "repositories[$index]", instance).also {
            if (!seen.add(it.githubRepoId)) invalid("repositories[$index].githubRepoId")
        } }
        return ValidatedSnapshot(scannerId, instance, collectedAt, complete, validated)
    }

    private fun repository(input: DependabotRepositoryInput, path: String, instance: String): ValidatedCollectedRepo {
        val id = input.githubRepoId?.takeIf { it > 0 } ?: invalid("$path.githubRepoId")
        val fullName = input.fullName ?: invalid("$path.fullName")
        val (owner, name) = splitName(fullName) ?: invalid("$path.fullName")
        val status = input.alertsStatus?.takeIf { it in com.secman.domain.AlertsStatus.ALL } ?: invalid("$path.alertsStatus")
        val counts = input.counts ?: invalid("$path.counts")
        val severities = listOf(counts.critical, counts.high, counts.medium, counts.low).mapIndexed { i, v ->
            v?.takeIf { it in 0..MAX_COUNT } ?: invalid("$path.counts.${SEVERITY_NAMES[i]}")
        }
        val alerts = (input.alerts ?: emptyList()).take(MAX_ALERTS).mapIndexed { i, a -> alert(a, "$path.alerts[$i]", instance) }
        if (alerts.map { it.number }.toSet().size != alerts.size) invalid("$path.alerts")
        checkAgainstAlerts(alerts, severities, path)
        return ValidatedCollectedRepo(
            id, owner, name, fullName, "https://$instance/$fullName", input.archived ?: false,
            bounded(input.visibility, 16, "$path.visibility"), bounded(input.defaultBranch, 255, "$path.defaultBranch"),
            input.pushedAt?.let { instant(it, "$path.pushedAt") }, status,
            severities[0], severities[1], severities[2], severities[3], alerts, evidence(input.ownerEvidence)
        )
    }

    /** A count may exceed its alert list (the list is capped), but a list may never hold more than the count says. */
    private fun checkAgainstAlerts(alerts: List<ValidatedCollectedAlert>, counts: List<Int>, path: String) {
        if (alerts.isEmpty()) return
        SEVERITY_NAMES.forEachIndexed { i, severity ->
            if (alerts.count { it.severity == severity } > counts[i]) invalid("$path.counts.$severity")
        }
    }

    private fun alert(a: DependabotAlertInput, path: String, instance: String): ValidatedCollectedAlert {
        val severity = a.severity?.lowercase()?.takeIf { it in SEVERITY_NAMES } ?: invalid("$path.severity")
        return ValidatedCollectedAlert(
            a.number?.takeIf { it > 0 } ?: invalid("$path.number"), severity,
            bounded(a.packageName, 255, "$path.package", required = true)!!, bounded(a.ecosystem, 50, "$path.ecosystem", required = true)!!,
            bounded(a.ghsaId, 64, "$path.ghsaId"), bounded(a.cveId, 32, "$path.cveId"), bounded(a.manifestPath, 1024, "$path.manifestPath"),
            bounded(a.vulnerableVersionRange, 255, "$path.vulnerableVersionRange"), bounded(a.firstPatchedVersion, 255, "$path.firstPatchedVersion"),
            instanceLink(a.htmlUrl, instance), a.createdAt?.let { instant(it, "$path.createdAt") }
        )
    }

    private fun evidence(input: DependabotOwnerEvidenceInput?): CollectedEvidence {
        input ?: return CollectedEvidence.EMPTY
        val properties = input.customProperties.orEmpty().entries.take(MAX_PROPERTIES)
            .filter { it.key.length in 1..MAX_PROPERTY_NAME && it.key.none(Char::isISOControl) }
            .associate { it.key to it.value?.take(MAX_PROPERTY_VALUE)?.filterNot(Char::isISOControl) }
        val codeowners = input.codeowners?.let { file ->
            val text = file.text
            if (file.path in OwnerContract.CODEOWNERS_PATHS && text != null && text.toByteArray().size <= settings.maxCodeownersBytes) CodeownersFile(file.path!!, text) else null
        }
        val teams = input.teamMaintainers.orEmpty().entries.take(MAX_TEAMS)
            .filter { teamSlug(it.key) }.associate { it.key.lowercase() to users(it.value, MAX_TEAM_MEMBERS) }
        return CollectedEvidence(PropertyEvidence(properties), codeowners, teams, users(input.admins.orEmpty(), MAX_ADMINS), committers(input.signedCommitters.orEmpty()))
    }

    private fun users(list: List<DependabotUserInput>, max: Int): List<GhUser> =
        list.mapNotNull { u -> u.login?.takeIf { GithubNames.isValidOwner(it) && it.length <= 39 }?.let { GhUser(it, u.id?.takeIf { id -> id > 0 }) } }.take(max)

    private fun committers(list: List<DependabotCommitterInput>): List<CollectedCommitter> = list.mapNotNull { c ->
        val login = c.login?.takeIf { GithubNames.isValidOwner(it) && it.length <= 39 } ?: return@mapNotNull null
        val email = OwnerEmails.normalize(c.email) ?: return@mapNotNull null
        val lastAt = try { c.lastAt?.let(Instant::parse) } catch (_: DateTimeParseException) { null } ?: return@mapNotNull null
        CollectedCommitter(login, c.id?.takeIf { it > 0 }, email, (c.commits ?: 0).coerceIn(0, MAX_COMMITS), lastAt)
    }.filter { it.commits > 0 }.take(MAX_COMMITTERS)

    private fun teamSlug(slug: String): Boolean =
        slug.count { it == '/' } == 1 && slug.split('/').let { (org, team) -> GithubNames.isValidOwner(org) && team.isNotEmpty() && team.length <= 100 && GithubNames.isValidRepo(team) }

    /** https link on the scanner's own instance, else null (the link is dropped, the alert stays). */
    private fun instanceLink(url: String?, instance: String): String? {
        if (url.isNullOrBlank() || url.length > 1024 || url.any(Char::isISOControl)) return null
        return try {
            val uri = URI(url)
            val authority = uri.host?.lowercase()?.let { it + if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}" }
            url.takeIf { uri.scheme == "https" && uri.rawUserInfo == null && authority == instance }
        } catch (_: Exception) { null }
    }

    private fun splitName(fullName: String): Pair<String, String>? {
        if (fullName.length > 512 || fullName.count { it == '/' } != 1) return null
        val (owner, name) = fullName.split('/')
        return if (GithubNames.isValidOwner(owner) && owner.length <= 100 && GithubNames.isValidRepo(name) && name.length <= 255) owner to name else null
    }

    private fun bounded(value: String?, max: Int, path: String, required: Boolean = false): String? {
        if (value.isNullOrBlank()) { if (required) invalid(path) else return null }
        if (value.length > max || value.any(Char::isISOControl)) invalid(path)
        return value
    }

    private fun instant(value: String?, path: String): Instant =
        try { Instant.parse(value ?: invalid(path)) } catch (_: DateTimeParseException) { invalid(path) }

    private fun invalid(path: String): Nothing =
        throw HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Invalid snapshot field: $path")

    companion object {
        const val SCHEMA_VERSION = 1
        const val MAX_REPOSITORIES = 500
        const val MAX_BYTES = 5 * 1024 * 1024
        private const val MAX_COUNT = 1_000_000
        private const val MAX_ALERTS = 5000
        private const val MAX_PROPERTIES = 20
        private const val MAX_PROPERTY_NAME = 100
        private const val MAX_PROPERTY_VALUE = 500
        private const val MAX_TEAMS = 20
        private const val MAX_TEAM_MEMBERS = 200
        private const val MAX_ADMINS = 100
        private const val MAX_COMMITTERS = 200
        private const val MAX_COMMITS = 1000
        private val CLOCK_SKEW: Duration = Duration.ofMinutes(5)
        private val SEVERITY_NAMES = listOf("critical", "high", "medium", "low")
    }
}

/** Instance names of collector scanners and payloads: a lower-case web host with an optional port. */
object GithubCollectorNames {
    private val INSTANCE = Regex("^[a-z0-9]([a-z0-9.-]{0,251}[a-z0-9])?(:[0-9]{1,5})?$")

    /** Trimmed lower-case host (`:443` dropped), or null when the value is not a plain host name. */
    fun normalizeInstance(raw: String?): String? {
        val value = raw?.trim()?.lowercase()?.removeSuffix(":443") ?: return null
        if (!INSTANCE.matches(value)) return null
        val port = value.substringAfter(':', "").toIntOrNull()
        return value.takeIf { ':' !in it || port in 1..65535 }
    }
}
