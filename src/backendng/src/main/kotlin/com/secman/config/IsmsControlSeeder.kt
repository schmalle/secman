package com.secman.config

import com.secman.domain.IsmsControl
import com.secman.domain.IsmsControlTheme
import com.secman.repository.IsmsControlRepository
import io.micronaut.context.annotation.Requires
import io.micronaut.context.event.ApplicationEventListener
import io.micronaut.runtime.event.ApplicationStartupEvent
import io.micronaut.transaction.annotation.Transactional
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory

/**
 * Loads the ISO/IEC 27001:2022 Annex A catalogue into the Statement of Applicability.
 *
 * Insert-only and idempotent: a control that already exists is never touched, so the
 * applicability, status and evidence the ISMS manager maintains survive every restart. The
 * catalogue is a resource rather than Flyway seed data because the disposable test schemas
 * copy structure but no rows.
 */
@Requires(notEnv = ["cli"])
@Singleton
open class IsmsControlSeeder(
    private val controlRepository: IsmsControlRepository
) : ApplicationEventListener<ApplicationStartupEvent> {

    private val log = LoggerFactory.getLogger(IsmsControlSeeder::class.java)

    override fun onApplicationEvent(event: ApplicationStartupEvent) {
        try {
            seed()
        } catch (e: Exception) {
            // The rest of secman must still start; the SoA simply shows fewer rows until fixed.
            log.error("Seeding the ISMS Annex A catalogue failed: {}", e.javaClass.simpleName, e)
        }
    }

    /** Inserts any Annex A control missing from the table and leaves existing rows untouched, so owner edits survive restarts; returns the number created. */
    @Transactional
    open fun seed(): Int {
        var created = 0
        for (entry in loadCatalogue()) {
            if (controlRepository.existsByControlRef(entry.controlRef)) continue
            controlRepository.save(
                IsmsControl(
                    controlRef = entry.controlRef,
                    sortOrder = entry.sortOrder,
                    title = entry.title,
                    theme = entry.theme
                )
            )
            created++
        }
        if (created > 0) log.info("Seeded {} ISMS Annex A controls", created)
        return created
    }

    /** One parsed line of the bundled Annex A catalogue. */
    data class CatalogueEntry(
        val controlRef: String,
        val sortOrder: Int,
        val title: String,
        val theme: IsmsControlTheme
    )

    companion object {
        const val CATALOGUE_RESOURCE = "isms/annex-a-2022.tsv"

        /** Parses `ref<TAB>THEME<TAB>title` lines; a malformed line fails loudly rather than seeding half a catalogue. */
        fun loadCatalogue(): List<CatalogueEntry> {
            val stream = IsmsControlSeeder::class.java.classLoader.getResourceAsStream(CATALOGUE_RESOURCE)
                ?: error("Missing resource $CATALOGUE_RESOURCE")
            return stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                lines.filter { it.isNotBlank() }.map(::parseLine).toList()
            }
        }

        private fun parseLine(line: String): CatalogueEntry {
            val parts = line.split('\t')
            require(parts.size == 3) { "Malformed Annex A catalogue line" }
            val (major, minor) = parts[0].split('.').map { it.toInt() }
            return CatalogueEntry(
                controlRef = parts[0],
                sortOrder = major * 100 + minor,
                title = parts[2].trim(),
                theme = IsmsControlTheme.valueOf(parts[1])
            )
        }
    }
}
