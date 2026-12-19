package com.secman.service

import io.micronaut.context.annotation.Value
import jakarta.inject.Singleton

/** `secman.github.owner-discovery.*` (design section 8). */
@Singleton
open class GithubOwnerDiscoverySettings(
    @Value("\${secman.github.owner-discovery.enabled:false}") val enabled: Boolean,
    @Value("\${secman.github.owner-discovery.custom-property-names:owner-email,security-contact}") private val propertyNames: String,
    @Value("\${secman.github.owner-discovery.trusted-email-domains:}") private val trustedDomains: String,
    @Value("\${secman.github.owner-discovery.commit-lookback-days:180}") val commitLookbackDays: Int,
    @Value("\${secman.github.owner-discovery.max-commit-pages:3}") val maxCommitPages: Int,
    @Value("\${secman.github.owner-discovery.bot-logins:dependabot,renovate,github-actions}") private val botLogins: String,
    @Value("\${secman.github.owner-discovery.refresh-days:7}") val refreshDays: Long,
    @Value("\${secman.github.owner-discovery.retention-days:180}") val retentionDays: Long,
    @Value("\${secman.github.owner-discovery.max-codeowners-bytes:131072}") val maxCodeownersBytes: Int,
    @Value("\${secman.github.import.rate-limit-reserve:500}") val rateLimitReserve: Int
) {
    private fun csv(value: String): List<String> = value.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    /** Lower-cased filter for identity e-mails; empty = any. */
    open fun trustedEmailDomains(): List<String> = csv(trustedDomains)

    open fun resolverConfig(): OwnerResolverConfig = OwnerResolverConfig(
        customPropertyNames = propertyNames.split(',').map { it.trim() }.filter { it.isNotEmpty() },
        trustedEmailDomains = trustedEmailDomains(),
        commitLookbackDays = commitLookbackDays,
        botLogins = csv(botLogins)
    )
}
