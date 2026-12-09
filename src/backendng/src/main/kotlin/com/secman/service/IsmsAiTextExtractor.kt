package com.secman.service

import com.secman.exception.IsmsValidationException
import org.apache.poi.xslf.usermodel.XMLSlideShow
import org.apache.poi.xslf.usermodel.XSLFTable
import org.apache.poi.xslf.usermodel.XSLFTextShape
import org.apache.poi.xssf.extractor.XSSFExcelExtractor
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.apache.poi.xwpf.extractor.XWPFWordExtractor
import org.apache.poi.xwpf.usermodel.XWPFDocument
import java.io.ByteArrayInputStream

/**
 * Reduces a stored document to text for the review prompt. POI's ZipSecureFile defaults (zip-bomb
 * limits) stay in force; the text is cut to the configured limit before it is returned.
 */
object IsmsAiTextExtractor {

    /** Text of a DOCX, XLSX, PPTX or TXT, cut to [maxChars]; refuses an unreadable or empty document. */
    fun extract(filename: String, bytes: ByteArray, maxChars: Int): String {
        val raw = when (filename.substringAfterLast('.', "").lowercase()) {
            "txt" -> String(bytes, Charsets.UTF_8)
            "docx" -> docx(bytes)
            "xlsx" -> xlsx(bytes)
            "pptx" -> pptx(bytes)
            else -> throw IsmsValidationException("This file type cannot be read as text")
        }
        val text = raw.replace("\u0000", "").trim()
        if (text.isEmpty()) throw IsmsValidationException("The document contains no readable text")
        return text.take(maxChars)
    }

    private fun docx(bytes: ByteArray): String =
        XWPFDocument(ByteArrayInputStream(bytes)).use { XWPFWordExtractor(it).use { extractor -> extractor.text } }

    private fun xlsx(bytes: ByteArray): String =
        XSSFWorkbook(ByteArrayInputStream(bytes)).use { XSSFExcelExtractor(it).use { extractor -> extractor.text } }

    private fun pptx(bytes: ByteArray): String = XMLSlideShow(ByteArrayInputStream(bytes)).use { show ->
        val out = StringBuilder()
        show.slides.forEachIndexed { index, slide ->
            out.append("Slide ").append(index + 1).append('\n')
            for (shape in slide.shapes) {
                when (shape) {
                    is XSLFTextShape -> shape.text?.let { out.append(it).append('\n') }
                    is XSLFTable -> shape.rows.forEach { row ->
                        out.append(row.cells.joinToString(" | ") { it.text.orEmpty() }).append('\n')
                    }
                    else -> Unit
                }
            }
        }
        out.toString()
    }
}
