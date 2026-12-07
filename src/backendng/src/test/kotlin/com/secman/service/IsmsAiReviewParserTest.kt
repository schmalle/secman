package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.IsmsAiGapSeverity
import com.secman.domain.IsmsAiVerdict
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** Strict parsing and clamping of model review output. */
class IsmsAiReviewParserTest {
    private val mapper = ObjectMapper()

    private val valid = """
        {"score": 72, "verdict": "NEEDS_IMPROVEMENT", "summary": "Reasonable but incomplete.",
         "strengths": ["Clear scope"],
         "gaps": [{"severity": "HIGH", "clause": "5.2", "finding": "No review cycle", "recommendation": "Add yearly review"}],
         "controlRefs": ["5.1", "5.15"]}
    """.trimIndent()

    @Test
    fun `a well formed review is parsed`() {
        val parsed = IsmsAiReviewParser.parse(mapper, valid)
        assertThat(parsed.score).isEqualTo(72)
        assertThat(parsed.verdict).isEqualTo(IsmsAiVerdict.NEEDS_IMPROVEMENT)
        assertThat(parsed.strengths).containsExactly("Clear scope")
        assertThat(parsed.gaps).hasSize(1)
        assertThat(parsed.gaps[0].severity).isEqualTo(IsmsAiGapSeverity.HIGH)
        assertThat(parsed.gaps[0].correctiveActionId).isNull()
        assertThat(parsed.controlRefs).containsExactly("5.1", "5.15")
    }

    @Test
    fun `a markdown fence around the JSON is tolerated`() {
        assertThat(IsmsAiReviewParser.parse(mapper, "```json\n$valid\n```").score).isEqualTo(72)
    }

    @Test
    fun `score is clamped and lengths and counts are bounded`() {
        val long = "x".repeat(5000)
        val gaps = (1..60).joinToString(",") { """{"severity":"low","finding":"f$it","recommendation":"r"}""" }
        val strengths = (1..60).joinToString(",") { "\"s$it\"" }
        val raw = """{"score": 250, "verdict": "adequate", "summary": "$long", "strengths": [$strengths, "$long"], "gaps": [$gaps]}"""
        val parsed = IsmsAiReviewParser.parse(mapper, raw)
        assertThat(parsed.score).isEqualTo(100)
        assertThat(parsed.verdict).isEqualTo(IsmsAiVerdict.ADEQUATE)
        assertThat(parsed.summary).hasSize(IsmsAiReviewParser.MAX_SUMMARY)
        assertThat(parsed.strengths).hasSize(50)
        assertThat(parsed.gaps).hasSize(50)
        assertThat(parsed.controlRefs).isEmpty()
        val clamped = IsmsAiReviewParser.parse(mapper, """{"score": -5, "verdict":"INADEQUATE","summary":"s","strengths":["$long"],"gaps":[]}""")
        assertThat(clamped.score).isZero()
        assertThat(clamped.strengths.single()).hasSize(IsmsAiReviewParser.MAX_TEXT)
    }

    @Test
    fun `control characters are removed from stored text`() {
        val parsed = IsmsAiReviewParser.parse(
            mapper, """{"score":1,"verdict":"INADEQUATE","summary":"a\u0000b\u001bc","strengths":[],"gaps":[]}"""
        )
        assertThat(parsed.summary).isEqualTo("abc")
    }

    @Test
    fun `malformed output is rejected`() {
        val bad = listOf(
            "not json at all",
            "[1,2,3]",
            """{"verdict":"ADEQUATE","summary":"s","strengths":[],"gaps":[]}""",
            """{"score":"90","verdict":"ADEQUATE","summary":"s","strengths":[],"gaps":[]}""",
            """{"score":90,"verdict":"GREAT","summary":"s","strengths":[],"gaps":[]}""",
            """{"score":90,"verdict":"ADEQUATE","summary":"","strengths":[],"gaps":[]}""",
            """{"score":90,"verdict":"ADEQUATE","summary":"s","strengths":"none","gaps":[]}""",
            """{"score":90,"verdict":"ADEQUATE","summary":"s","strengths":[],"gaps":{}}""",
            """{"score":90,"verdict":"ADEQUATE","summary":"s","strengths":[],"gaps":[{"severity":"HIGH","finding":"f"}]}""",
            """{"score":90,"verdict":"ADEQUATE","summary":"s","strengths":[],"gaps":[{"severity":"CRITICAL","finding":"f","recommendation":"r"}]}""",
            """{"score":90,"verdict":"ADEQUATE","summary":"s","strengths":[],"gaps":["text"]}""",
            """{"score":90,"verdict":"ADEQUATE","summary":{"a":1},"strengths":[],"gaps":[]}"""
        )
        bad.forEach { raw ->
            assertThatThrownBy { IsmsAiReviewParser.parse(mapper, raw) }
                .`as`(raw).isInstanceOf(IsmsAiOutputException::class.java)
        }
    }
}
