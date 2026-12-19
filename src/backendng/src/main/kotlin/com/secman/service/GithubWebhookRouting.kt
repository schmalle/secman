package com.secman.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.GithubWebhookRouting

/** The few fields of a webhook payload the worker is allowed to use as hints; everything else is dropped. */
data class GithubWebhookEnvelope(
    val action: String?,
    val repositoryId: Long?,
    val installationId: Long?,
    /** Ids named by `installation_repositories`, added and removed together, capped at [GithubWebhookRoutes.MAX_REPO_IDS]. */
    val repoIds: List<Long>
)

/** Routing decision for one delivery: what the worker does, or [GithubWebhookRouting.NONE] with a reason. */
data class GithubWebhookRoute(val routing: String, val reason: String? = null) {
    val queued: Boolean get() = routing != GithubWebhookRouting.NONE
}

/**
 * Event and action allowlist (design section 9). Parsing reads a JSON tree and copies out a few scalar
 * fields into [GithubWebhookEnvelope]; nothing is bound polymorphically and unknown fields are ignored.
 * The values are only hints for which repository to re-read: counts, owners and names come from GitHub.
 */
object GithubWebhookRoutes {
    const val MAX_REPO_IDS = 50
    private const val MAX_ARRAY_SIZE = 5_000

    private val ALERT_ACTIONS = setOf(
        "created", "reopened", "fixed", "dismissed", "auto_dismissed", "auto_reopened", "reintroduced"
    )
    private val REPOSITORY_ACTIONS = setOf("archived", "unarchived", "renamed", "transferred", "deleted")
    private val INSTALLATION_REPO_ACTIONS = setOf("added", "removed")

    /** Parses [body]; throws [IllegalArgumentException] when it is not a JSON object. */
    fun parse(mapper: ObjectMapper, body: ByteArray): GithubWebhookEnvelope {
        val root = try {
            mapper.readTree(body)
        } catch (e: Exception) {
            throw IllegalArgumentException("Payload is not valid JSON")
        }
        require(root != null && root.isObject) { "Payload is not a JSON object" }
        val repoIds = (ids(root.path("repositories_added")) + ids(root.path("repositories_removed")))
            .distinct().take(MAX_REPO_IDS)
        return GithubWebhookEnvelope(
            action = text(root.path("action")),
            repositoryId = positive(root.path("repository").path("id")),
            installationId = positive(root.path("installation").path("id")),
            repoIds = repoIds
        )
    }

    /** What to do for [event] with [envelope]; an incomplete payload is routed to NONE, never half-processed. */
    fun route(event: String, envelope: GithubWebhookEnvelope): GithubWebhookRoute {
        val action = envelope.action
        return when (event) {
            "dependabot_alert" -> repoRoute(action in ALERT_ACTIONS, envelope, GithubWebhookRouting.REFRESH_REPO)
            "repository" -> repoRoute(action in REPOSITORY_ACTIONS, envelope, GithubWebhookRouting.REFRESH_REPO)
            "custom_property_values" -> repoRoute(true, envelope, GithubWebhookRouting.REDISCOVER, needsInstallation = false)
            "installation_repositories" -> installationRoute(action in INSTALLATION_REPO_ACTIONS, envelope)
            "ping" -> GithubWebhookRoute(GithubWebhookRouting.NONE, "ping")
            else -> GithubWebhookRoute(GithubWebhookRouting.NONE, "unsupported event")
        }
    }

    private fun repoRoute(
        supportedAction: Boolean,
        envelope: GithubWebhookEnvelope,
        routing: String,
        needsInstallation: Boolean = true
    ): GithubWebhookRoute = when {
        !supportedAction -> GithubWebhookRoute(GithubWebhookRouting.NONE, "unsupported action")
        envelope.repositoryId == null -> GithubWebhookRoute(GithubWebhookRouting.NONE, "no repository id")
        needsInstallation && envelope.installationId == null -> GithubWebhookRoute(GithubWebhookRouting.NONE, "no installation id")
        else -> GithubWebhookRoute(routing)
    }

    private fun installationRoute(supportedAction: Boolean, envelope: GithubWebhookEnvelope): GithubWebhookRoute = when {
        !supportedAction -> GithubWebhookRoute(GithubWebhookRouting.NONE, "unsupported action")
        envelope.installationId == null -> GithubWebhookRoute(GithubWebhookRouting.NONE, "no installation id")
        envelope.repoIds.isEmpty() -> GithubWebhookRoute(GithubWebhookRouting.NONE, "no repositories named")
        else -> GithubWebhookRoute(GithubWebhookRouting.INSTALLATION_REPOS)
    }

    private fun ids(node: JsonNode): List<Long> =
        if (node.isArray && node.size() <= MAX_ARRAY_SIZE) node.mapNotNull { positive(it.path("id")) } else emptyList()

    private fun positive(node: JsonNode): Long? = if (node.isIntegralNumber && node.asLong() > 0) node.asLong() else null

    /** A short plain token (`created`, `auto_dismissed`); anything else is treated as absent. */
    private fun text(node: JsonNode): String? =
        node.takeIf { it.isTextual }?.asText()?.takeIf { it.matches(Regex("^[a-z_]{1,64}$")) }
}
