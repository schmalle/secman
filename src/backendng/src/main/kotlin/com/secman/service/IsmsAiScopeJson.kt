package com.secman.service

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper

/**
 * Reads the model's answer for the scope helpers. The answer is untrusted: a wrong shape is
 * refused, strings are clamped and stripped of control characters, lists are capped, and only
 * enum values and ids the caller already knows survive.
 */
class IsmsAiScopeJson(private val mapper: ObjectMapper) {

    /** The array under [key] of the JSON object in [raw]; anything else is an unusable answer. */
    fun array(raw: String, key: String): List<JsonNode> {
        val root = try {
            mapper.readTree(IsmsAiReviewParser.stripFence(raw))
        } catch (e: JsonProcessingException) {
            throw IsmsAiOutputException("The AI answer is not valid JSON")
        }
        val node = root?.get(key)
        if (node == null || !node.isArray) throw IsmsAiOutputException("The AI answer is incomplete")
        return node.take(MAX_ITEMS)
    }

    /** The single text under [key], clamped to [max] characters. */
    fun singleText(raw: String, key: String, max: Int): String {
        val root = try {
            mapper.readTree(IsmsAiReviewParser.stripFence(raw))
        } catch (e: JsonProcessingException) {
            throw IsmsAiOutputException("The AI answer is not valid JSON")
        }
        return text(root?.get(key), max) ?: throw IsmsAiOutputException("The AI answer is incomplete")
    }

    /** A textual node as clean, clamped text, or null when it is missing, not text or empty. */
    fun text(node: JsonNode?, max: Int): String? =
        node?.takeIf { it.isTextual }?.asText()?.replace(CONTROL_CHARS, "")?.trim()?.take(max)?.ifEmpty { null }

    /** The textual items of an array node, clamped and capped. */
    fun texts(node: JsonNode?, max: Int, limit: Int): List<String> =
        if (node == null || !node.isArray) emptyList() else node.mapNotNull { text(it, max) }.take(limit)

    companion object {
        const val MAX_ITEMS = 25
        const val MAX_NAME = 200
        const val MAX_TEXT = 2000
        private val CONTROL_CHARS = Regex("[\\p{Cntrl}&&[^\\n\\t]]")
    }
}
