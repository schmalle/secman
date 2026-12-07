package com.secman.service

import com.secman.domain.IsmsDocument
import com.secman.domain.IsmsDocumentStatus
import com.secman.domain.IsmsManagementReview
import com.secman.domain.IsmsReviewStatus
import com.secman.exception.IsmsValidationException
import com.secman.repository.IsmsDocumentFileRepository
import com.secman.repository.IsmsDocumentRepository
import com.secman.repository.IsmsDocumentVersionRepository
import com.secman.repository.IsmsManagementReviewRepository
import com.secman.repository.IsmsReviewParticipantRepository
import com.secman.repository.UserRepository
import com.secman.util.ExcelSanitizer
import io.micronaut.context.annotation.Value
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Which document versions the auditor package carries. */
enum class IsmsAuditDocumentScope { APPROVED, ALL;
    companion object {
        /** Parses the query value; blank means the default, anything unknown is a 400. */
        fun parse(value: String?): IsmsAuditDocumentScope = when (value?.trim()?.lowercase()) {
            null, "", "approved" -> APPROVED
            "all" -> ALL
            else -> throw IsmsValidationException("documents must be 'approved' or 'all'")
        }
    }
}

/** A finished package on disk. The caller must delete [file] when the response closes. */
class IsmsAuditPackage(val file: Path, val size: Long, val filename: String)

/**
 * Builds the auditor ZIP (docs/ISMS.md, "Auditor export package"). The ZIP is written to an
 * owner-only temporary file, never held in memory; document blobs are read one version at a time;
 * the cumulative size is checked while writing, so an oversized package fails before any byte is
 * sent. Every ZIP path segment is reduced to a safe alphabet, so no entry can escape the archive.
 */
@Singleton
open class IsmsAuditPackageService(
    private val exportService: IsmsExportService,
    private val contextService: IsmsContextService,
    private val documentRepository: IsmsDocumentRepository,
    private val versionRepository: IsmsDocumentVersionRepository,
    private val fileRepository: IsmsDocumentFileRepository,
    private val reviewRepository: IsmsManagementReviewRepository,
    private val participantRepository: IsmsReviewParticipantRepository,
    private val userRepository: UserRepository,
    private val mailService: IsmsReviewMailService,
    @Value("\${secman.isms.audit-package-max-bytes:1073741824}") private val maxBytes: Long
) {
    private val log = LoggerFactory.getLogger(IsmsAuditPackageService::class.java)

    private companion object {
        const val PAGE = 100
        const val SEGMENT_MAX = 100
        val SAFE_SEGMENT = Regex("[^A-Za-z0-9._ -]")
        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmm").withZone(ZoneOffset.UTC)
    }

    /** Writes the package to a temporary file; deletes the file again on any failure. */
    open fun build(scope: IsmsAuditDocumentScope, actor: String): IsmsAuditPackage {
        val now = Instant.now()
        val file = createTempFile()
        var count = 0
        try {
            ZipOutputStream(Files.newOutputStream(file).buffered()).use { zip ->
                val sink = ZipSink(zip, maxBytes)
                sink.add("README.txt", readme(scope, actor, now).toByteArray(Charsets.UTF_8))
                sink.add("registers/isms_registers.xlsx", exportService.workbook(exportService.registerSheets()))
                addDocuments(sink, scope)
                addMinutes(sink)
                sink.add("MANIFEST.csv", sink.manifest().toByteArray(Charsets.UTF_8), listed = false)
                count = sink.count
            }
            val size = Files.size(file)
            log.info("ISMS audit package by {} documents={} files={} bytes={} (outcome=success)", IsmsInput.forLog(actor), scope, count, size)
            return IsmsAuditPackage(file, size, "isms_audit_package_${STAMP.format(now)}.zip")
        } catch (e: Throwable) {
            runCatching { Files.deleteIfExists(file) }
            log.warn("ISMS audit package by {} documents={} (outcome=failure: {})", IsmsInput.forLog(actor), scope, e.javaClass.simpleName)
            throw e
        }
    }

    private fun createTempFile(): Path = try {
        Files.createTempFile("isms_audit_package_", ".zip", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
    } catch (e: UnsupportedOperationException) {
        Files.createTempFile("isms_audit_package_", ".zip")
    }

    private fun readme(scope: IsmsAuditDocumentScope, actor: String, now: Instant): String {
        val s = contextService.getScope()
        return buildString {
            appendLine("ISMS audit package")
            appendLine("Generated (UTC): $now")
            appendLine("Requested by: ${IsmsInput.forLog(actor)}")
            appendLine()
            appendLine("Scope status: ${s.status}${s.version?.let { " (version $it)" } ?: ""}")
            appendLine("Scope statement: ${s.scopeStatement ?: "not recorded"}")
            appendLine()
            appendLine("Document option: ${scope.name.lowercase()} " +
                if (scope == IsmsAuditDocumentScope.APPROVED) "(current version of every approved document)" else "(every stored version of every document)")
            appendLine()
            appendLine("Contents")
            appendLine("  registers/isms_registers.xlsx  one sheet per register")
            appendLine("  documents/<docCode>/<version>/<file>  controlled documents")
            appendLine("  management-reviews/<id>_<date>.txt  minutes of final management reviews")
            appendLine("  MANIFEST.csv  path, size in bytes and SHA-256 of every other file")
            appendLine()
            appendLine("Integrity: recompute the SHA-256 of a file and compare it with MANIFEST.csv.")
        }
    }

    private fun addDocuments(sink: ZipSink, scope: IsmsAuditDocumentScope) {
        var page = 0
        while (true) {
            val documents = if (scope == IsmsAuditDocumentScope.APPROVED) {
                documentRepository.search(IsmsDocumentStatus.APPROVED, null, null, Pageable.from(page, PAGE)).content
            } else {
                documentRepository.findAllOrdered(Pageable.from(page, PAGE)).content
            }
            documents.forEach { addDocumentVersions(sink, it, scope) }
            if (documents.size < PAGE) return
            page++
        }
    }

    private fun addDocumentVersions(sink: ZipSink, document: IsmsDocument, scope: IsmsAuditDocumentScope) {
        val versions = versionRepository.findByDocumentIdOrderByUploadedAtDesc(document.id!!)
            .filter { scope == IsmsAuditDocumentScope.ALL || it.versionLabel == document.currentVersion }
        for (version in versions) {
            // One blob per query on purpose: loading a page of blobs at once would hold them all in memory.
            // The declared size is checked first so an oversized blob is never read.
            sink.checkRoom(version.sizeBytes)
            val bytes = fileRepository.findByVersionId(version.id!!).orElse(null)?.content
            if (bytes == null) {
                log.warn("ISMS audit package: version {} of document {} has no stored file", version.id, document.id)
                continue
            }
            val filename = runCatching { IsmsDocumentFileValidator.sanitizeFilename(version.filename) }.getOrDefault("file")
            var path = "documents/${segment(document.docCode)}/${segment(version.versionLabel)}/${segment(filename)}"
            if (sink.contains(path)) path = "documents/${segment(document.docCode)}/${segment(version.versionLabel)}-${version.id}/${segment(filename)}"
            sink.add(path, bytes)
        }
    }

    private fun addMinutes(sink: ZipSink) {
        var page = 0
        while (true) {
            // Id order keeps the pages stable; an unsorted page may skip or repeat rows between reads.
            val reviews = reviewRepository.findAll(Pageable.from(page, PAGE, Sort.of(Sort.Order.asc("id")))).content
            reviews.filter { it.status == IsmsReviewStatus.FINAL }.forEach {
                sink.add("management-reviews/${it.id}_${it.reviewDate}.txt", minutes(it).toByteArray(Charsets.UTF_8))
            }
            if (reviews.size < PAGE) return
            page++
        }
    }

    private fun minutes(r: IsmsManagementReview): String {
        val rows = participantRepository.findByReviewIdOrderByIdAsc(r.id!!)
        val names = userRepository.findByIdIn(rows.map { it.userId }).associate { it.id to it.username }
        val agenda = IsmsReviewAgenda.of(mailService.agendaFor(r))
        return buildString {
            appendLine("Management review: ${r.title}")
            appendLine("Date: ${r.reviewDate}")
            appendLine("Finalized by: ${r.finalizedBy ?: "-"} at ${r.finalizedAt ?: "-"}")
            appendLine()
            appendLine("Attendees:\n${r.attendees ?: "-"}")
            appendLine()
            appendLine("Input summary (clause 9.3.2):")
            listOf("a" to agenda.a, "b" to agenda.b, "c" to agenda.c, "d" to agenda.d, "e" to agenda.e, "f" to agenda.f, "g" to agenda.g)
                .forEach { (k, v) -> appendLine("  $k) $v") }
            appendLine()
            appendLine("Discussion:\n${r.discussion ?: "-"}")
            appendLine()
            appendLine("Decisions:\n${r.decisions ?: "-"}")
            appendLine()
            appendLine("Participant responses:")
            if (rows.isEmpty()) appendLine("  none")
            rows.forEach { p ->
                appendLine("  ${names[p.userId] ?: "unknown user"}: ${p.decision ?: "no response"}" +
                    (p.respondedAt?.let { " at $it" } ?: "") + (p.comment?.let { " - $it" } ?: ""))
            }
        }
    }

    /** One ZIP path segment in the safe alphabet; never empty, never `.` or `..`, never hidden. */
    internal fun segment(value: String): String {
        val cleaned = SAFE_SEGMENT.replace(value, "_").trim().trimStart('.').take(SEGMENT_MAX)
        return if (cleaned.isEmpty() || cleaned.all { it == '.' }) "_" else cleaned
    }

    /** Writes entries, enforces the size cap and collects the manifest. */
    private class ZipSink(private val zip: ZipOutputStream, private val maxBytes: Long) {
        private val paths = HashSet<String>()
        private val manifest = StringBuilder("path,bytes,sha256\n")
        private var total = 0L
        val count get() = paths.size

        fun contains(path: String) = path in paths

        fun checkRoom(extra: Long) {
            if (total + extra > maxBytes) {
                throw IsmsValidationException("The audit package would exceed the maximum size of ${maxBytes / (1024 * 1024)} MB; use documents=approved")
            }
        }

        fun add(path: String, bytes: ByteArray, listed: Boolean = true) {
            checkRoom(bytes.size.toLong())
            check(paths.add(path)) { "Duplicate ZIP path" }
            zip.putNextEntry(ZipEntry(path))
            zip.write(bytes)
            zip.closeEntry()
            total += bytes.size
            if (listed) manifest.append(csv(path)).append(',').append(bytes.size).append(',').append(sha256(bytes)).append('\n')
        }

        fun manifest(): String = manifest.toString()

        private fun csv(value: String): String {
            val safe = ExcelSanitizer.sanitize(value)
            return if (safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + safe.replace("\"", "\"\"") + "\"" else safe
        }

        private fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
