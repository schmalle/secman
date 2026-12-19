package com.secman.service

import com.secman.domain.GithubAppConfig
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.time.Instant

/** What a worker did for one delivery: the end status and a short client-safe code. */
data class GithubWebhookOutcome(val status: String, val detail: String? = null)

/**
 * The GitHub-reading half of the webhook worker. Every action re-reads GitHub through the installation
 * token and writes through [GithubRepoImportService.persistRepo], the path the import uses, so the
 * per-repository row lock serialises it with a running import. Nothing here takes the import lease:
 * single-repository writes are already safe next to a full run, which only ever replaces a repository's
 * counts with a fresher read. The payload of the webhook is never an input, only the ids it named.
 * HTTP happens outside transactions; [GithubWebhookStore] and `persistRepo` hold the short ones.
 */
@Singleton
open class GithubWebhookRefreshService(
    private val client: GithubAppClientService,
    private val importService: GithubRepoImportService,
    private val store: GithubWebhookStore
) {
    private val log = LoggerFactory.getLogger(GithubWebhookRefreshService::class.java)

    /**
     * Re-reads one repository: metadata plus open alerts, or, when GitHub no longer shows it to the
     * installation, marks that one repository removed.
     */
    open fun refreshRepository(
        config: GithubAppConfig,
        installation: GithubAppClientService.InstallationDto,
        repoId: Long
    ): GithubWebhookOutcome {
        val base = config.effectiveApiBaseUrl()
        val token = client.getInstallationToken(config, installation.installationId.toString())
        val repo = client.getRepositoryById(token, repoId, base)
        if (repo == null) return removeOne(config, repoId)
        return persist(config, installation, token, repo)
    }

    /**
     * Re-lists the installation (the authority) and, for each id the webhook named: refreshes the
     * repository when it is listed, marks it removed when it is not. Other repositories are untouched.
     */
    open fun refreshInstallationRepositories(
        config: GithubAppConfig,
        installation: GithubAppClientService.InstallationDto,
        repoIds: List<Long>
    ): GithubWebhookOutcome {
        val base = config.effectiveApiBaseUrl()
        val token = client.getInstallationToken(config, installation.installationId.toString())
        val listed = client.listInstallationRepositories(token, base).associateBy { it.repoId }
        var refreshed = 0
        var removed = 0
        for (id in repoIds) {
            val repo = listed[id]
            if (repo == null) {
                if (removeOne(config, id).detail == "removed") removed++
            } else {
                persist(config, installation, token, repo)
                refreshed++
            }
        }
        return GithubWebhookOutcome("DONE", "refreshed $refreshed, removed $removed")
    }

    /** Clears the owner-resolution stamp so the next discovery run resolves the repository again. */
    open fun markForRediscovery(config: GithubAppConfig, repoId: Long): GithubWebhookOutcome {
        val instance = GithubInstances.hostFor(config.effectiveApiBaseUrl())
        val found = store.clearOwnerDiscovery(requireNotNull(config.id), instance, repoId)
        return GithubWebhookOutcome("DONE", if (found) "marked for rediscovery" else "repository not stored")
    }

    private fun removeOne(config: GithubAppConfig, repoId: Long): GithubWebhookOutcome {
        val instance = GithubInstances.hostFor(config.effectiveApiBaseUrl())
        val changed = store.markRepositoryRemoved(requireNotNull(config.id), instance, repoId, Instant.now())
        if (changed) log.info("GitHub webhook: repository {} of connection {} is no longer visible, marked removed", repoId, config.id)
        return GithubWebhookOutcome("DONE", if (changed) "removed" else "not stored")
    }

    private fun persist(
        config: GithubAppConfig,
        installation: GithubAppClientService.InstallationDto,
        token: String,
        repo: GithubAppClientService.GithubRepoDto
    ): GithubWebhookOutcome {
        val base = config.effectiveApiBaseUrl()
        val counts = client.countOpenDependabotAlerts(token, repo.owner, repo.name, base)
        val instance = GithubInstances.hostFor(base)
        DeadlockRetry.withRetry("github-webhook ${repo.fullName}") {
            importService.persistRepo(
                repo, counts, Instant.now(), instance, config.id, installation.installationId.toString(), false
            )
        }
        return GithubWebhookOutcome("DONE", "refreshed")
    }
}
