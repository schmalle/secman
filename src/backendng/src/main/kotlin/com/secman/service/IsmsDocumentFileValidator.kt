package com.secman.service

import com.secman.exception.IsmsValidationException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Upload checks for ISMS document versions (CLAUDE.md A08): size, extension and content are
 * checked before anything is stored. Files are stored and served back as opaque attachments and
 * never parsed, so there is no decompression and no zip-bomb surface; the magic-byte check only
 * stops a renamed executable or HTML page from being filed as a policy.
 */
object IsmsDocumentFileValidator {

    private val PDF_MAGIC = "%PDF-".toByteArray(Charsets.US_ASCII)
    private val ZIP_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04)

    /** Extension -> content type served on download. The client-declared type is never used. */
    val CONTENT_TYPES = mapOf(
        "pdf" to "application/pdf",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "txt" to "text/plain; charset=utf-8"
    )

    private val SAFE_NAME = Regex("[^A-Za-z0-9._ -]")

    /** Sanitised filename and the content type derived from its extension. */
    data class Accepted(val filename: String, val contentType: String)

    /** Rejects a declared size before the bytes are read into memory. */
    fun validateUploadSize(size: Long, maxBytes: Long) {
        if (size <= 0) throw IsmsValidationException("The file is empty")
        if (size > maxBytes) throw IsmsValidationException("The file exceeds the maximum size of ${maxBytes / (1024 * 1024)} MB")
    }

    /** Accepts a file only when size, extension and magic bytes all agree; the extension allowlist decides the stored content type, never the client. */
    fun validate(originalName: String?, bytes: ByteArray, maxBytes: Long): Accepted {
        validateUploadSize(bytes.size.toLong(), maxBytes)
        val filename = sanitizeFilename(originalName)
        val extension = filename.substringAfterLast('.', "").lowercase()
        val contentType = CONTENT_TYPES[extension]
            ?: throw IsmsValidationException("Only PDF, DOCX, XLSX, PPTX and TXT files are allowed")
        val contentMatches = when (extension) {
            "pdf" -> bytes.startsWith(PDF_MAGIC)
            "txt" -> isPlainUtf8Text(bytes)
            else -> bytes.startsWith(ZIP_MAGIC)
        }
        if (!contentMatches) throw IsmsValidationException("The file content does not match its extension")
        return Accepted(filename, contentType)
    }

    /** Base name only, restricted alphabet, bounded: the name later lands in a response header. */
    fun sanitizeFilename(originalName: String?): String {
        val base = originalName.orEmpty().substringAfterLast('/').substringAfterLast('\\')
        val cleaned = SAFE_NAME.replace(base, "_").trim().trimStart('.')
        if (cleaned.isEmpty() || !cleaned.contains('.')) throw IsmsValidationException("The file name is invalid")
        return cleaned.takeLast(200)
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

    private fun isPlainUtf8Text(bytes: ByteArray): Boolean {
        if (bytes.any { it == 0.toByte() }) return false
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
            true
        } catch (e: CharacterCodingException) {
            false
        }
    }
}
