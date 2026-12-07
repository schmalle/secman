package com.secman.service

import com.secman.exception.IsmsValidationException
import org.apache.poi.xslf.usermodel.XMLSlideShow
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream

/** Text extraction per file type. */
class IsmsAiTextExtractorTest {
    private val control = IsmsAiDocControl("D-1", "T", "1", "INTERNAL", null, "m")

    @Test
    fun `docx text is extracted`() {
        val bytes = IsmsAiDocxWriter().render(control, "# Heading\nBody text here")
        val text = IsmsAiTextExtractor.extract("a.docx", bytes, 10_000)
        assertThat(text).contains("Heading", "Body text here")
    }

    @Test
    fun `xlsx text is extracted`() {
        val out = ByteArrayOutputStream()
        XSSFWorkbook().use { wb ->
            wb.createSheet("Register").createRow(0).createCell(0).setCellValue("Asset owner")
            wb.write(out)
        }
        assertThat(IsmsAiTextExtractor.extract("a.xlsx", out.toByteArray(), 10_000)).contains("Asset owner")
    }

    @Test
    fun `pptx text is extracted`() {
        val out = ByteArrayOutputStream()
        XMLSlideShow().use { show ->
            val box = show.createSlide().createTextBox()
            box.setText("Security awareness")
            show.write(out)
        }
        assertThat(IsmsAiTextExtractor.extract("a.pptx", out.toByteArray(), 10_000)).contains("Security awareness")
    }

    @Test
    fun `txt is decoded as UTF-8 and truncated to the limit`() {
        assertThat(IsmsAiTextExtractor.extract("a.txt", "Grüße ".repeat(100).toByteArray(), 50)).hasSize(50).startsWith("Grüße")
    }

    @Test
    fun `empty or unsupported input is refused`() {
        assertThatThrownBy { IsmsAiTextExtractor.extract("a.txt", "  \n".toByteArray(), 100) }.isInstanceOf(IsmsValidationException::class.java)
        assertThatThrownBy { IsmsAiTextExtractor.extract("a.exe", ByteArray(4), 100) }.isInstanceOf(IsmsValidationException::class.java)
    }
}
