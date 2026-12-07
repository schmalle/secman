package com.secman.service

import com.secman.domain.IsmsDocumentType
import jakarta.inject.Singleton

/** One standard document of the ISO/IEC 27001:2022 document set. */
data class IsmsAiCatalogueEntry(
    val code: String,
    val docCode: String,
    val docType: IsmsDocumentType,
    val clause: String,
    val mandatory: Boolean,
    val title: String,
    val purpose: String
)

/** The ISO/IEC 27001:2022 document set, loaded once from the `isms/document-catalogue.tsv` resource. */
@Singleton
open class IsmsAiCatalogue {
    companion object {
        const val RESOURCE = "isms/document-catalogue.tsv"
        private val CODE = Regex("^[a-z0-9-]{1,60}$")
        private val DOC_CODE = Regex("^[A-Za-z0-9._-]{1,40}$")
        private const val COLUMNS = 7

        /** Parses the TSV: `#` comment lines and blank lines are skipped, the first data line is the header. */
        fun parse(text: String): List<IsmsAiCatalogueEntry> {
            val lines = text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.toList()
            val entries = lines.drop(1).mapIndexed { index, line -> parseRow(line, index + 2) }
            check(entries.map { it.code }.toSet().size == entries.size) { "Duplicate catalogue code" }
            check(entries.map { it.docCode }.toSet().size == entries.size) { "Duplicate catalogue document code" }
            return entries
        }

        private fun parseRow(line: String, number: Int): IsmsAiCatalogueEntry {
            val cells = line.split('\t').map { it.trim() }
            check(cells.size == COLUMNS) { "Catalogue row $number must have $COLUMNS columns" }
            check(CODE.matches(cells[0])) { "Catalogue row $number has an invalid code" }
            check(DOC_CODE.matches(cells[1])) { "Catalogue row $number has an invalid document code" }
            check(cells[4] == "true" || cells[4] == "false") { "Catalogue row $number has an invalid mandatory flag" }
            return IsmsAiCatalogueEntry(
                code = cells[0], docCode = cells[1], docType = IsmsDocumentType.valueOf(cells[2]),
                clause = cells[3], mandatory = cells[4].toBoolean(), title = cells[5], purpose = cells[6]
            )
        }
    }

    val entries: List<IsmsAiCatalogueEntry> by lazy {
        val stream = IsmsAiCatalogue::class.java.classLoader.getResourceAsStream(RESOURCE)
            ?: error("Catalogue resource $RESOURCE is missing")
        parse(stream.bufferedReader(Charsets.UTF_8).use { it.readText() })
    }

    fun find(code: String?): IsmsAiCatalogueEntry? = entries.firstOrNull { it.code == code }

    fun findByDocCode(docCode: String?): IsmsAiCatalogueEntry? = entries.firstOrNull { it.docCode == docCode }
}
