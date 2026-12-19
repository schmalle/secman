package com.secman.service

import io.micronaut.context.annotation.Value
import jakarta.inject.Singleton

/** `secman.github.notify.*` (design section 8). */
@Singleton
open class GithubNotifySettings(
    @Value("\${secman.github.notify.allowed-recipient-domains:}") private val ceiling: String,
    @Value("\${secman.github.notify.min-severity:HIGH}") val minSeverity: String,
    @Value("\${secman.github.notify.non-decrease-days:30}") val nonDecreaseDays: Int,
    @Value("\${secman.github.notify.escalate-after-days:60}") val escalateAfterDays: Int,
    @Value("\${secman.github.notify.max-repos-per-mail:100}") val maxReposPerMail: Int
) {
    /** The operator ceiling as lower-case domains, or null when none is configured (no restriction). */
    open fun serverCeilingDomains(): List<String>? =
        ceiling.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }
}
