package com.secman.service

import com.secman.domain.IsmsOrdered
import com.secman.exception.IsmsValidationException
import io.micronaut.data.jpa.repository.JpaRepository
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort

/** Input normalisation shared by the ISMS services. */
object IsmsInput {
    const val SHORT_TEXT = 255
    const val LONG_TEXT = 20_000
    const val MAX_PAGE_SIZE = 200
    const val DEFAULT_PAGE_SIZE = 50
    const val MAX_LINKS = 200

    /** Trimmed, required, bounded. */
    fun required(value: String?, field: String, max: Int = SHORT_TEXT): String {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty()) throw IsmsValidationException("$field is required")
        if (trimmed.length > max) throw IsmsValidationException("$field must be at most $max characters")
        return trimmed
    }

    /** Trimmed, blank becomes null, bounded. */
    fun optional(value: String?, field: String, max: Int = SHORT_TEXT): String? {
        val trimmed = value?.trim()
        if (trimmed.isNullOrEmpty()) return null
        if (trimmed.length > max) throw IsmsValidationException("$field must be at most $max characters")
        return trimmed
    }

    fun <T> present(value: T?, field: String): T = value ?: throw IsmsValidationException("$field is required")

    /**
     * A lower-cased `%term%` LIKE pattern, or null for no filter. `%`, `_` and the escape
     * character are stripped, so a search term can never widen itself into a wildcard.
     */
    fun likePattern(search: String?): String? {
        val cleaned = search?.trim()?.lowercase()?.filterNot { it == '%' || it == '_' || it == '\\' }
        if (cleaned.isNullOrEmpty()) return null
        return "%${cleaned.take(100)}%"
    }

    /** Clamps page and size to safe bounds; never trusts the caller's values. */
    fun pageable(page: Int?, size: Int?, sort: Sort = Sort.UNSORTED): Pageable {
        val safePage = (page ?: 0).coerceAtLeast(0)
        val safeSize = (size ?: DEFAULT_PAGE_SIZE).coerceIn(1, MAX_PAGE_SIZE)
        return Pageable.from(safePage, safeSize, sort)
    }

    /** Distinct ids, capped, rejecting non-positive values. */
    fun ids(values: List<Long>?, field: String): Set<Long> {
        val distinct = values.orEmpty().toSet()
        if (distinct.size > MAX_LINKS) throw IsmsValidationException("At most $MAX_LINKS $field are allowed")
        if (distinct.any { it <= 0 }) throw IsmsValidationException("$field contain an invalid id")
        return distinct
    }

    /** The position after the last row of an orderable register, so a new row lands at the end. */
    fun <E : IsmsOrdered> nextOrder(repository: JpaRepository<E, Long>): Int {
        val last = repository.findAll(Pageable.from(0, 1, Sort.of(Sort.Order.desc("sortOrder")))).content.firstOrNull()
        return (last?.sortOrder ?: -1) + 1
    }

    /** Strips CR/LF so a user-supplied value cannot forge log lines (CLAUDE.md A03). */
    fun forLog(value: String?): String = value?.replace(Regex("[\\r\\n]"), " ")?.take(120) ?: ""
}
