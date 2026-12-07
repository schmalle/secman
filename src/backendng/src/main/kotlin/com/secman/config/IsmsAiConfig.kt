package com.secman.config

import io.micronaut.context.annotation.ConfigurationProperties
import io.micronaut.serde.annotation.Serdeable

/**
 * Binds `secman.isms.ai.*`: AI document generation and review for the ISMS workspace.
 * Off by default because document content leaves secman (docs/ISMS.md, AI assistance).
 */
@ConfigurationProperties("secman.isms.ai")
@Serdeable
data class IsmsAiConfig(
    var enabled: Boolean = false,
    var model: String = "anthropic/claude-sonnet-4.6",
    var timeoutSeconds: Long = 180,
    var maxInputChars: Int = 150_000,
    var allowConfidential: Boolean = false
)
