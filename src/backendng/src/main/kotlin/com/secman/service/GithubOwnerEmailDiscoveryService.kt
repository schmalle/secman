package com.secman.service

import com.secman.repository.GithubAppConfigRepository
import com.secman.repository.GithubOwnerEmailMappingRepository
import com.secman.repository.GithubRepositoryRepository
import io.micronaut.serde.annotation.Serdeable
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory

/**
 * Best-effort, opt-in complement to the manual [com.secman.domain.GithubOwnerEmailMapping]
 * system: for every already-imported [com.secman.domain.GithubRepository] with no
 * `ownerEmail` set, looks up the owner's public GitHub profile email
 * (`GET /users/{owner}`, via [GithubAppClientService.fetchPublicEmail]) and — unless
 * `dryRun` — creates a mapping via [GithubOwnerEmailMappingService.create], exactly like a
 * manually-created mapping. A mapping is the ORG_MAPPING (MEDIUM) source of the owner
 * resolution; it does not write `ownerEmail`.
 *
 * Never calls GitHub's repo-listing API; only touches owners that don't already have a
 * mapping. Triggered explicitly via CLI (`manage-github-owner-mappings discover`) or MCP
 * (`discover_github_owner_email_mappings`) — never runs as part of `import-github-repos`.
 */
@Singleton
open class GithubOwnerEmailDiscoveryService(
    private val githubAppConfigRepository: GithubAppConfigRepository,
    private val githubRepositoryRepository: GithubRepositoryRepository,
    private val ownerEmailMappingRepository: GithubOwnerEmailMappingRepository,
    private val ownerEmailMappingService: GithubOwnerEmailMappingService,
    private val githubClient: GithubAppClientService,
    private val hostPolicy: GithubApiHostPolicy
) {
    private val log = LoggerFactory.getLogger(GithubOwnerEmailDiscoveryService::class.java)

    @Serdeable
    data class DiscoveredMapping(val owner: String, val email: String, val repoCount: Int)

    @Serdeable
    data class DiscoveryResult(
        val status: String,
        val ownersEvaluated: Int,
        val ownersDiscovered: Int,
        val discoveredMappings: List<DiscoveredMapping>,
        val ownersSkippedNoPublicEmail: List<String>,
        val errors: List<String>
    )

    // Deliberately NOT @Transactional: this method makes N sequential GitHub REST calls
    // (fetchPublicEmail) in the loop below. A method-level transaction would pin one pooled
    // DB connection across every one of those HTTP round-trips. The only reads here
    // (findByOwnerEmailIsNull / findByOwnerIgnoreCase) auto-commit per call and touch no
    // lazy relations, and each mapping write goes through GithubOwnerEmailMappingService.create(),
    // which is @Transactional on its own bean — so every DB touch is a short, self-contained tx.
    open fun discover(dryRun: Boolean, actor: String): DiscoveryResult {
        val configs = githubAppConfigRepository.findByIsActive(true).sortedBy { it.id }
        if (configs.isEmpty()) {
            throw IllegalStateException("No enabled GitHub App connection — configure one under Admin → GitHub App")
        }
        val acc = Accumulator()
        for (config in configs) {
            try {
                discoverForConnection(config, dryRun, actor, acc)
            } catch (e: Exception) {
                log.warn("GitHub owner email discovery: connection {} failed: {}", config.id, e.message)
                acc.errors.add("${config.label()}: ${e.message}")
            }
        }

        val status = when {
            acc.errors.isNotEmpty() && acc.discovered.isEmpty() -> "FAILURE"
            acc.errors.isNotEmpty() -> "PARTIAL_FAILURE"
            dryRun -> "DRY_RUN"
            else -> "SUCCESS"
        }
        log.info(
            "GitHub owner email discovery complete: {} evaluated, {} discovered, {} skipped (no public email), {} errors, dryRun={}",
            acc.evaluated.size, acc.discovered.size, acc.skipped.size, acc.errors.size, dryRun
        )
        return DiscoveryResult(
            status = status,
            ownersEvaluated = acc.evaluated.size,
            ownersDiscovered = acc.discovered.size,
            discoveredMappings = acc.discovered,
            ownersSkippedNoPublicEmail = acc.skipped,
            errors = acc.errors
        )
    }

    /** Running totals of one discovery run across all enabled connections. */
    private class Accumulator {
        val evaluated = mutableSetOf<String>()
        val discovered = mutableListOf<DiscoveredMapping>()
        val skipped = mutableListOf<String>()
        val errors = mutableListOf<String>()
    }

    /** Looks up the owners of this connection's unmapped repos with one installation token of its instance. */
    private fun discoverForConnection(
        config: com.secman.domain.GithubAppConfig,
        dryRun: Boolean,
        actor: String,
        acc: Accumulator
    ) {
        val apiBaseUrl = config.effectiveApiBaseUrl()
        hostPolicy.requireAllowed(apiBaseUrl)
        val ownersToRepoCount = githubRepositoryRepository.findByOwnerEmailIsNullAndGithubConnectionId(config.id!!)
            .groupingBy { it.owner }
            .eachCount()
        val candidateOwners = ownersToRepoCount.keys.filter {
            it !in acc.evaluated && ownerEmailMappingRepository.findByOwnerIgnoreCase(it).isEmpty
        }
        log.info(
            "GitHub owner email discovery: {} owner(s) with unmapped repos on connection {} ({} already have a stale mapping, skipped)",
            candidateOwners.size, config.id, ownersToRepoCount.size - candidateOwners.size
        )
        if (candidateOwners.isEmpty()) return
        val token = githubClient.getInstallationToken(config)
        for (owner in candidateOwners) {
            acc.evaluated.add(owner)
            try {
                val email = githubClient.fetchPublicEmail(token, owner, apiBaseUrl)
                if (email.isNullOrBlank()) {
                    acc.skipped.add(owner)
                    continue
                }
                if (!dryRun) {
                    ownerEmailMappingService.create(owner, email, actor)
                }
                acc.discovered.add(DiscoveredMapping(owner, email, ownersToRepoCount[owner] ?: 0))
            } catch (e: Exception) {
                log.warn("GitHub owner email discovery: failed for owner {}: {}", owner, e.message)
                acc.errors.add("$owner: ${e.message}")
            }
        }
    }
}
