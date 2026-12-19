package com.secman.service

import jakarta.inject.Singleton
import org.apache.commons.csv.CSVFormat
import org.slf4j.LoggerFactory
import java.io.File

/**
 * Reads a CSV with the columns `instance,login,email` (comma, semicolon or tab; UTF-8 with or without
 * BOM) into identity link rows and stores them as MANUAL links through [GithubIdentityLinkService].
 * At most [GithubIdentityLinkService.MAX_CSV_ROWS] rows; each row is validated on its own and a bad row
 * is reported with its line number without stopping the file.
 */
@Singleton
open class CSVGithubIdentityLinkParser(private val identities: GithubIdentityLinkService) {
    private val log = LoggerFactory.getLogger(CSVGithubIdentityLinkParser::class.java)

    /** Parses the file and stores its rows; a missing column, an empty file or too many rows throws [IllegalArgumentException]. */
    open fun parse(file: File, actor: String): GithubIdentityImportResult {
        val text = file.readText(Charsets.UTF_8).removePrefix("\uFEFF")
        val firstLine = text.lineSequence().firstOrNull()?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("Empty file uploaded")
        val format = CSVFormat.RFC4180.builder()
            .setDelimiter(delimiterOf(firstLine)).setHeader().setSkipHeaderRecord(true).setIgnoreEmptyLines(true).setTrim(true).get()
        format.parse(text.reader()).use { parser ->
            val headers = parser.headerMap.keys.associateBy { it.lowercase() }
            val missing = REQUIRED.filter { it !in headers }
            if (missing.isNotEmpty()) throw IllegalArgumentException("Missing required columns: ${missing.joinToString(", ")}")
            val rows = ArrayList<GithubIdentityRow>()
            for (record in parser) {
                if (rows.size >= GithubIdentityLinkService.MAX_CSV_ROWS) throw IllegalArgumentException("At most ${GithubIdentityLinkService.MAX_CSV_ROWS} rows per file")
                rows.add(GithubIdentityRow(record.get(headers.getValue("instance")), record.get(headers.getValue("login")), record.get(headers.getValue("email"))))
            }
            val result = identities.importRows(rows, actor, GithubIdentityLinkService.MAX_CSV_ROWS)
            log.info("GitHub identity link CSV parsed: rows={}, created={}, updated={}, rejected={}", rows.size, result.created, result.updated, result.skipped)
            return result
        }
    }

    private fun delimiterOf(header: String): Char {
        val counts = listOf(',' to header.count { it == ',' }, ';' to header.count { it == ';' }, '\t' to header.count { it == '\t' })
        return counts.maxByOrNull { it.second }?.first ?: ','
    }

    private companion object {
        val REQUIRED = listOf("instance", "login", "email")
    }
}
