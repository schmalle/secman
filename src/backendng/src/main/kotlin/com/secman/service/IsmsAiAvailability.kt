package com.secman.service

import com.secman.config.IsmsAiConfig
import com.secman.config.OpenRouterConfig
import com.secman.domain.IsmsClassification
import com.secman.dto.IsmsAiStatusDto
import com.secman.exception.IsmsValidationException
import jakarta.inject.Singleton

/** The switches that decide whether AI assistance may run and which content may leave secman. */
@Singleton
open class IsmsAiAvailability(
    private val config: IsmsAiConfig,
    private val openRouterConfig: OpenRouterConfig
) {
    val model: String get() = config.model

    fun status() = IsmsAiStatusDto(
        enabled = config.enabled,
        configured = openRouterConfig.apiKey.isNotBlank(),
        model = config.model,
        allowConfidential = config.allowConfidential
    )

    /** Refuses with 400 while the feature is off or no API key is present. */
    fun requireUsable() {
        if (!config.enabled) throw IsmsValidationException("AI assistance is disabled")
        if (openRouterConfig.apiKey.isBlank()) throw IsmsValidationException("AI assistance is not configured")
    }

    /** CONFIDENTIAL and RESTRICTED content is never sent unless the operator allowed it. */
    fun requireShareable(classification: IsmsClassification) {
        if (config.allowConfidential) return
        if (classification == IsmsClassification.CONFIDENTIAL || classification == IsmsClassification.RESTRICTED) {
            throw IsmsValidationException("Documents classified $classification are not sent to the AI service")
        }
    }
}
