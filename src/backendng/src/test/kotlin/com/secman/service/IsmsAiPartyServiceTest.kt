package com.secman.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.domain.IsmsInterestedParty
import com.secman.domain.IsmsPartyCategory
import com.secman.domain.IsmsScope
import com.secman.dto.IsmsAiPartySuggestionRequest
import com.secman.dto.IsmsPage
import com.secman.exception.IsmsValidationException
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** Interested-party suggestions: what leaves secman, and how the untrusted answer is cut down. */
class IsmsAiPartyServiceTest {
    private val availability = mockk<IsmsAiAvailability>(relaxed = true)
    private val client = mockk<IsmsAiChatClient>()
    private val context = mockk<IsmsContextService> {
        every { getScope() } returns IsmsScope(scopeStatement = "Hosting platform")
        every { listParties(any(), any()) } returns
            IsmsPage(listOf(IsmsInterestedParty(name = "Customers", category = IsmsPartyCategory.CUSTOMER)), 1, 0, 200)
    }
    private val service = IsmsAiPartyService(availability, client, context, ObjectMapper())

    private fun answer(json: String) {
        every { client.complete(any()) } returns IsmsAiChatResult(json, "test-model", 1, 1)
    }

    @Test
    fun `suggests new parties and drops known, repeated and nameless ones`() {
        answer(
            """{"review": "Say where you operate.", "parties": [
                 {"name": "Data protection authority", "category": "REGULATOR", "requirements": "GDPR", "reason": "personal data"},
                 {"name": " customers ", "category": "CUSTOMER"},
                 {"name": "DATA PROTECTION AUTHORITY", "category": "REGULATOR"},
                 {"name": "  ", "category": "OTHER"},
                 {"name": "Cloud provider", "category": "something new"}]}"""
        )

        val result = service.suggest(IsmsAiPartySuggestionRequest("We host customer data"), "admin")

        assertThat(result.review).isEqualTo("Say where you operate.")
        assertThat(result.parties.map { it.name }).containsExactly("Data protection authority", "Cloud provider")
        assertThat(result.parties[1].category).isEqualTo(IsmsPartyCategory.OTHER)
    }

    @Test
    fun `the prompt carries the description, scope and existing parties`() {
        every { client.complete(match { "We host data" in it.user && "Hosting platform" in it.user && "Customers" in it.user }) } returns
            IsmsAiChatResult("""{"review": "ok", "parties": []}""", "test-model", 1, 1)

        assertThat(service.suggest(IsmsAiPartySuggestionRequest("We host data"), "admin").parties).isEmpty()
    }

    @Test
    fun `long values are clamped and the list is capped`() {
        val parties = (1..40).joinToString(",") { """{"name": "${"n".repeat(300)}$it", "category": "OTHER"}""" } +
            "," + (1..40).joinToString(",") { """{"name": "party $it", "category": "OTHER"}""" }
        answer("""{"review": "r", "parties": [$parties]}""")

        val result = service.suggest(IsmsAiPartySuggestionRequest("x"), "admin")

        assertThat(result.parties).hasSizeLessThanOrEqualTo(IsmsAiPartyService.MAX_PARTIES)
        assertThat(result.parties).allMatch { it.name.length <= IsmsInput.SHORT_TEXT }
    }

    @Test
    fun `an unusable answer is refused`() {
        answer("""{"parties": "none"}""")
        assertThatThrownBy { service.suggest(IsmsAiPartySuggestionRequest("x"), "admin") }
            .isInstanceOf(IsmsAiOutputException::class.java)
    }

    @Test
    fun `nothing is sent while AI is off or without a description`() {
        assertThatThrownBy { service.suggest(IsmsAiPartySuggestionRequest(" "), "admin") }
            .isInstanceOf(IsmsValidationException::class.java)
        every { availability.requireUsable() } throws IsmsValidationException("AI assistance is disabled")
        assertThatThrownBy { service.suggest(IsmsAiPartySuggestionRequest("x"), "admin") }
            .isInstanceOf(IsmsValidationException::class.java)
        verify(exactly = 0) { client.complete(any()) }
    }
}
