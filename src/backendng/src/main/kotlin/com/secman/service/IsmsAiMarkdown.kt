package com.secman.service

/** Reads the Markdown subset: `#`..`###` headings, `-` bullets, `1.` items and paragraphs. Everything else is plain text. */
object IsmsAiMarkdown {
    private const val MAX_BLOCKS = 5_000
    private val HEADING = Regex("^(#{1,6})\\s+(.+)$")
    private val BULLET = Regex("^[-*]\\s+(.+)$")
    private val NUMBERED = Regex("^(\\d{1,3})[.)]\\s+(.+)$")
    private val CONTROL_CHARS = Regex("[\\p{Cntrl}&&[^\\n\\t]]")

    /** Drops emphasis markers and control characters; the result is only ever written as a text run. */
    private fun clean(line: String): String =
        CONTROL_CHARS.replace(line, "").replace("**", "").replace("__", "").replace("`", "")

    /** Splits the model's Markdown into blocks; a code fence line only ends the current paragraph. */
    fun parse(markdown: String): List<IsmsAiBlock> {
        val blocks = mutableListOf<IsmsAiBlock>()
        val paragraph = StringBuilder()
        fun flush() {
            if (paragraph.isNotEmpty()) blocks += IsmsAiBlock.Paragraph(paragraph.toString())
            paragraph.clear()
        }
        for (raw in markdown.lineSequence()) {
            if (blocks.size >= MAX_BLOCKS) break
            val fence = raw.trim().startsWith("```")
            val line = clean(raw.trim())
            val heading = HEADING.matchEntire(line)
            val bullet = BULLET.matchEntire(line)
            val numbered = NUMBERED.matchEntire(line)
            when {
                line.isEmpty() -> flush()
                fence -> flush()
                heading != null -> { flush(); blocks += IsmsAiBlock.Heading(minOf(heading.groupValues[1].length, 3), heading.groupValues[2]) }
                bullet != null -> { flush(); blocks += IsmsAiBlock.Bullet(bullet.groupValues[1]) }
                numbered != null -> { flush(); blocks += IsmsAiBlock.Numbered(numbered.groupValues[1], numbered.groupValues[2]) }
                else -> { if (paragraph.isNotEmpty()) paragraph.append(' '); paragraph.append(line) }
            }
        }
        flush()
        return blocks
    }
}
