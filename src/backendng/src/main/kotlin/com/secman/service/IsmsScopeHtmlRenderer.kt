package com.secman.service

import jakarta.inject.Singleton

/**
 * Renders the scope document model as an HTML fragment for the in-app preview. Every text is
 * escaped here, and the frontend sanitizes the result again with DOMPurify at the assignment site.
 */
@Singleton
open class IsmsScopeHtmlRenderer(private val writer: IsmsDocxWriter) {

    /** The preview fragment: cover table followed by the chapters. */
    fun render(model: IsmsScopeDocumentModel): String = buildString {
        val c = model.cover
        append("<h1>").append(esc(c.title)).append("</h1>")
        append("<p>").append(esc(c.organisation)).append("</p>")
        append("<table>")
        listOf("Document code" to c.code, "Version" to c.version, "Status" to c.status, "Date" to c.date.toString(), "Classification" to c.classification,
            "Authors" to c.authors, "Owner" to c.ownerUnit, "Approving body" to c.approvingBody, "Review cycle" to c.reviewCycle)
            .forEach { (k, v) -> append("<tr><th>").append(esc(k)).append("</th><td>").append(cell(v)).append("</td></tr>") }
        append("</table>")
        for (chapter in model.chapters) {
            append("<h2>").append(chapter.number).append(". ").append(esc(chapter.title)).append("</h2>")
            appendBlocks(chapter.blocks)
        }
    }

    private fun StringBuilder.appendBlocks(blocks: List<IsmsAiBlock>) {
        var inList = false
        for (block in blocks) {
            val bullet = block is IsmsAiBlock.Bullet || block is IsmsAiBlock.Numbered
            if (bullet && !inList) append("<ul>")
            if (!bullet && inList) append("</ul>")
            inList = bullet
            append(blockHtml(block))
        }
        if (inList) append("</ul>")
    }

    private fun blockHtml(block: IsmsAiBlock): String = when (block) {
        is IsmsAiBlock.Heading -> "<h${block.level + 1}>${esc(block.text)}</h${block.level + 1}>"
        is IsmsAiBlock.Bullet -> "<li>${cell(block.text)}</li>"
        is IsmsAiBlock.Numbered -> "<li>${esc(block.number)}. ${cell(block.text)}</li>"
        is IsmsAiBlock.Paragraph -> "<p>${cell(block.text)}</p>"
        is IsmsAiBlock.Highlight -> "<p><mark>${esc(block.text)}</mark></p>"
        is IsmsAiBlock.Table -> table(block)
    }

    private fun table(block: IsmsAiBlock.Table): String = buildString {
        append("<table><thead><tr>")
        block.header.forEach { append("<th>").append(esc(it)).append("</th>") }
        append("</tr></thead><tbody>")
        block.rows.forEach { row -> append("<tr>"); row.forEach { append("<td>").append(cell(it)).append("</td>") }; append("</tr>") }
        append("</tbody></table>")
    }

    /** Escaped text with each open-item marker wrapped in a highlight. */
    private fun cell(text: String): String =
        writer.splitMarkers(text).joinToString("") { (piece, marked) -> if (marked) "<mark>${esc(piece)}</mark>" else esc(piece) }

    private fun esc(text: String): String = buildString(text.length) {
        for (ch in text) when (ch) {
            '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;"); '"' -> append("&quot;"); '\'' -> append("&#39;")
            else -> append(ch)
        }
    }
}
