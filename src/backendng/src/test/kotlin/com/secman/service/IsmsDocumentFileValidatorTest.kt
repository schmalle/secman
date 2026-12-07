package com.secman.service

import com.secman.exception.IsmsValidationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** Unit tests for upload validation by size, extension and magic bytes. */
class IsmsDocumentFileValidatorTest {

    private val max = 1024L * 1024
    private val pdf = "%PDF-1.7\n%test".toByteArray()
    private val zip = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00)

    @Test
    fun `accepts a pdf and serves the content type of its extension`() {
        val accepted = IsmsDocumentFileValidator.validate("Policy.pdf", pdf, max)
        assertThat(accepted.filename).isEqualTo("Policy.pdf")
        assertThat(accepted.contentType).isEqualTo("application/pdf")
    }

    @Test
    fun `accepts office documents by their zip signature`() {
        assertThat(IsmsDocumentFileValidator.validate("ISP.docx", zip, max).contentType)
            .isEqualTo("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
        assertThat(IsmsDocumentFileValidator.validate("Register.xlsx", zip, max).contentType)
            .isEqualTo("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    }

    @Test
    fun `rejects content that does not match the extension`() {
        val executable = byteArrayOf(0x4D, 0x5A, 0x00, 0x01)
        assertThatThrownBy { IsmsDocumentFileValidator.validate("policy.pdf", executable, max) }
            .isInstanceOf(IsmsValidationException::class.java)
        assertThatThrownBy { IsmsDocumentFileValidator.validate("policy.docx", pdf, max) }
            .isInstanceOf(IsmsValidationException::class.java)
    }

    @Test
    fun `rejects disallowed extensions such as html`() {
        assertThatThrownBy { IsmsDocumentFileValidator.validate("page.html", "<script>".toByteArray(), max) }
            .isInstanceOf(IsmsValidationException::class.java)
            .hasMessageContaining("Only PDF")
    }

    @Test
    fun `rejects binary bytes in a text file`() {
        val binary = byteArrayOf(0x41, 0x00, 0x42)
        assertThatThrownBy { IsmsDocumentFileValidator.validate("notes.txt", binary, max) }
            .isInstanceOf(IsmsValidationException::class.java)
        assertThat(IsmsDocumentFileValidator.validate("notes.txt", "Grüße".toByteArray(), max).contentType)
            .startsWith("text/plain")
    }

    @Test
    fun `rejects empty and oversized files`() {
        assertThatThrownBy { IsmsDocumentFileValidator.validate("a.pdf", ByteArray(0), max) }
            .hasMessageContaining("empty")
        assertThatThrownBy { IsmsDocumentFileValidator.validateUploadSize(max + 1, max) }
            .hasMessageContaining("maximum size")
    }

    @Test
    fun `reduces a hostile filename to a safe base name`() {
        val name = IsmsDocumentFileValidator.sanitizeFilename("../../etc/\"evil\"\r\nX: y.pdf")
        assertThat(name).doesNotContain("/", "\"", "\r", "\n", "..")
        assertThat(name).endsWith(".pdf")
        assertThat(IsmsDocumentFileValidator.sanitizeFilename("C:\\docs\\ISP.pdf")).isEqualTo("ISP.pdf")
    }
}
