package com.secman.service

import com.secman.config.IsmsAiConfig
import com.secman.config.OpenRouterConfig
import com.secman.domain.IsmsClassification
import com.secman.exception.IsmsValidationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** Availability switches, confidential refusal and the https-only endpoint rule. */
class IsmsAiAvailabilityTest {
    private fun availability(enabled: Boolean = true, key: String = "key", allowConfidential: Boolean = false) =
        IsmsAiAvailability(IsmsAiConfig(enabled = enabled, allowConfidential = allowConfidential), OpenRouterConfig(apiKey = key))

    @Test
    fun `status reports the switches without exposing the key`() {
        val status = availability(enabled = false, key = "").status()
        assertThat(status.enabled).isFalse()
        assertThat(status.configured).isFalse()
        assertThat(availability().status().configured).isTrue()
    }

    @Test
    fun `a disabled or unconfigured feature is refused`() {
        assertThatThrownBy { availability(enabled = false).requireUsable() }.isInstanceOf(IsmsValidationException::class.java)
        assertThatThrownBy { availability(key = " ").requireUsable() }.isInstanceOf(IsmsValidationException::class.java)
        assertThatCode { availability().requireUsable() }.doesNotThrowAnyException()
    }

    @Test
    fun `confidential and restricted documents are refused unless allowed`() {
        listOf(IsmsClassification.CONFIDENTIAL, IsmsClassification.RESTRICTED).forEach {
            assertThatThrownBy { availability().requireShareable(it) }.isInstanceOf(IsmsValidationException::class.java)
            assertThatCode { availability(allowConfidential = true).requireShareable(it) }.doesNotThrowAnyException()
        }
        assertThatCode { availability().requireShareable(IsmsClassification.INTERNAL) }.doesNotThrowAnyException()
        assertThatCode { availability().requireShareable(IsmsClassification.PUBLIC) }.doesNotThrowAnyException()
    }

    @Test
    fun `only an https base URL is accepted`() {
        assertThat(IsmsAiEndpoint.chatCompletionsUri("https://openrouter.ai/api/v1/").toString())
            .isEqualTo("https://openrouter.ai/api/v1/chat/completions")
        listOf("http://openrouter.ai/api/v1", "ftp://x.example/api", "https://user:pw@x.example/api", "file:///etc/passwd", "//x.example", "not a url", "")
            .forEach { assertThatThrownBy { IsmsAiEndpoint.chatCompletionsUri(it) }.`as`(it).isInstanceOf(IsmsAiUpstreamException::class.java) }
    }
}
