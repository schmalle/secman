package com.secman.service

import jakarta.inject.Singleton
import org.apache.poi.util.Units
import org.apache.poi.wp.usermodel.HeaderFooterType
import org.apache.poi.xwpf.usermodel.ParagraphAlignment
import org.apache.poi.xwpf.usermodel.Document
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.apache.poi.xwpf.usermodel.XWPFParagraph
import org.apache.poi.xwpf.usermodel.XWPFRun
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STHighlightColor
import java.io.ByteArrayOutputStream

/**
 * Writes the scope document model as a secman-styled Word file: cover page with the secman logo
 * and the document-control table, a running header and footer with page numbers, then the chapters.
 * The look is [WordExportStyle]; no customer name or logo is ever embedded (the organisation name
 * appears only as text from the meta register).
 */
@Singleton
open class IsmsScopeDocxRenderer(private val writer: IsmsDocxWriter) {
    private companion object {
        const val LOGO = "/isms/secman-logo.png"
        const val LOGO_WIDTH_PX = 140
        const val LOGO_HEIGHT_PX = 40
    }

    /** The finished DOCX bytes for [model]. */
    fun render(model: IsmsScopeDocumentModel): ByteArray {
        XWPFDocument().use { doc ->
            writer.addHeadingStyles(doc)
            WordExportStyle.setStandardMargins(doc)
            cover(doc, model)
            headerAndFooter(doc, model)
            for (chapter in model.chapters) {
                writer.appendBlocks(doc, listOf(IsmsAiBlock.Heading(1, "${chapter.number}. ${chapter.title}")) + chapter.blocks, styled = true)
            }
            val out = ByteArrayOutputStream()
            doc.write(out)
            return out.toByteArray()
        }
    }

    private fun cover(doc: XWPFDocument, model: IsmsScopeDocumentModel) {
        val cover = model.cover
        logo(doc)
        val kicker = doc.createParagraph()
        kicker.spacingBefore = 1200
        WordExportStyle.run(kicker, "ISO/IEC 27001:2022 clause 4.3", size = WordExportStyle.SIZE_KICKER, color = WordExportStyle.COLOR_SECONDARY)
        val title = doc.createParagraph()
        WordExportStyle.run(title, cover.title, size = WordExportStyle.SIZE_DOCUMENT_TITLE, bold = true)
        WordExportStyle.addBottomRule(title)
        val org = doc.createParagraph()
        WordExportStyle.run(org, cover.organisation, size = 14, color = WordExportStyle.COLOR_SECONDARY)
        doc.createParagraph()
        controlTable(doc, model)
        val page = doc.createParagraph()
        page.isPageBreak = true
    }

    private fun logo(doc: XWPFDocument) {
        val stream = javaClass.getResourceAsStream(LOGO) ?: return
        stream.use {
            val run = doc.createParagraph().createRun()
            run.addPicture(it, Document.PICTURE_TYPE_PNG, "secman-logo.png", Units.toEMU(LOGO_WIDTH_PX.toDouble()), Units.toEMU(LOGO_HEIGHT_PX.toDouble()))
        }
    }

    private fun controlTable(doc: XWPFDocument, model: IsmsScopeDocumentModel) {
        val c = model.cover
        val rows = listOf(
            "Document code" to c.code, "Version" to c.version, "Status" to c.status, "Date" to c.date.toString(),
            "Classification" to c.classification, "Authors" to c.authors, "Owner" to c.ownerUnit,
            "Approving body" to c.approvingBody, "Review cycle" to c.reviewCycle
        )
        val table = doc.createTable(rows.size, 2)
        WordExportStyle.applyHairlineBorders(table)
        rows.forEachIndexed { index, (label, value) ->
            val row = table.getRow(index)
            row.getCell(0).color = WordExportStyle.COLOR_SURFACE
            WordExportStyle.run(row.getCell(0).paragraphs[0], label, bold = true)
            val cell = row.getCell(1).paragraphs[0]
            val marked = IsmsOpenItems.containsMarker(value)
            WordExportStyle.run(cell, value, color = if (index == 2 && c.status.startsWith("DRAFT")) WordExportStyle.COLOR_CLASSIFICATION else WordExportStyle.COLOR_TEXT)
                .also { if (marked) highlight(it) }
        }
    }

    private fun highlight(run: XWPFRun) {
        run.ctr.let { if (it.isSetRPr) it.rPr else it.addNewRPr() }.addNewHighlight().`val` =
            STHighlightColor.YELLOW
    }

    private fun headerAndFooter(doc: XWPFDocument, model: IsmsScopeDocumentModel) {
        val header = doc.createHeader(HeaderFooterType.DEFAULT).createParagraph()
        header.alignment = ParagraphAlignment.RIGHT
        WordExportStyle.run(header, "${model.cover.title}  |  ${model.cover.classification}", size = WordExportStyle.SIZE_META, color = WordExportStyle.COLOR_SECONDARY)
        val footer = doc.createFooter(HeaderFooterType.DEFAULT).createParagraph()
        footer.alignment = ParagraphAlignment.CENTER
        WordExportStyle.run(footer, "${model.cover.code}  |  Version ${model.cover.version}  |  ${model.cover.status}  |  Page ", size = WordExportStyle.SIZE_META, color = WordExportStyle.COLOR_SECONDARY)
        field(footer, "PAGE")
        WordExportStyle.run(footer, " of ", size = WordExportStyle.SIZE_META, color = WordExportStyle.COLOR_SECONDARY)
        field(footer, "NUMPAGES")
    }

    /** A page-number field; the instruction is one of two fixed words, never user text. */
    private fun field(paragraph: XWPFParagraph, instruction: String) {
        val simple = paragraph.ctp.addNewFldSimple()
        simple.instr = instruction
        simple.addNewR().addNewT().stringValue = "1"
    }
}
