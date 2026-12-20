package dev.kaggle.rocky.ui.markdown

/**
 * A deliberately small Markdown parser: enough for notebook cells (headings, emphasis,
 * links, lists, fenced code, tables, images, quotes, math placeholders) without pulling
 * in a renderer library.
 */
sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Code(val language: String?, val code: String) : MdBlock
    data class Bullets(val ordered: Boolean, val items: List<MdListItem>) : MdBlock
    data class Table(val header: List<String>, val rows: List<List<String>>) : MdBlock
    data class Quote(val blocks: List<MdBlock>) : MdBlock
    data class Image(val url: String, val alt: String) : MdBlock
    data class Math(val latex: String) : MdBlock
    data object Rule : MdBlock
}

data class MdListItem(
    val text: String,
    val depth: Int,
    val ordered: Boolean,
    val number: Int,
)

object MarkdownParser {

    private val heading = Regex("^(#{1,6})\\s+(.*)$")
    private val fence = Regex("^\\s*(```+|~~~+)\\s*([A-Za-z0-9_+.#-]*)\\s*$")
    private val rule = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$")
    private val listItem = Regex("^(\\s*)([-*+]|\\d+[.)])\\s+(.*)$")
    private val image = Regex("^!\\[([^\\]]*)]\\(([^)\\s]+)(?:\\s+\"[^\"]*\")?\\)\\s*$")
    private val tableSeparator = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")

    fun parse(markdown: String): List<MdBlock> {
        val text = markdown.replace("\r\n", "\n").replace('\r', '\n')
        val lines = text.split('\n')
        val blocks = mutableListOf<MdBlock>()
        val paragraph = StringBuilder()

        fun flushParagraph() {
            if (paragraph.isNotBlank()) {
                blocks += MdBlock.Paragraph(paragraph.toString().trim())
                paragraph.setLength(0)
            }
        }

        var index = 0
        while (index < lines.size) {
            val line = lines[index]
            val trimmed = line.trim()

            when {
                trimmed.isEmpty() -> {
                    flushParagraph()
                    index++
                }

                fence.matches(line) -> {
                    flushParagraph()
                    val match = fence.find(line)!!
                    val marker = match.groupValues[1]
                    val language = match.groupValues[2].ifBlank { null }
                    val code = StringBuilder()
                    index++
                    while (index < lines.size && !lines[index].trim().startsWith(marker)) {
                        code.append(lines[index]).append('\n')
                        index++
                    }
                    if (index < lines.size) index++
                    blocks += MdBlock.Code(language, code.toString().trimEnd('\n'))
                }

                heading.matches(line) -> {
                    flushParagraph()
                    val match = heading.find(line)!!
                    blocks += MdBlock.Heading(
                        level = match.groupValues[1].length,
                        text = match.groupValues[2].trim(),
                    )
                    index++
                }

                rule.matches(line) -> {
                    flushParagraph()
                    blocks += MdBlock.Rule
                    index++
                }

                trimmed.startsWith("$$") -> {
                    flushParagraph()
                    val single = trimmed.length > 4 && trimmed.endsWith("$$")
                    if (single) {
                        blocks += MdBlock.Math(trimmed.removePrefix("$$").removeSuffix("$$").trim())
                        index++
                    } else {
                        val body = StringBuilder()
                        index++
                        while (index < lines.size && lines[index].trim() != "$$") {
                            body.append(lines[index]).append('\n')
                            index++
                        }
                        if (index < lines.size) index++
                        blocks += MdBlock.Math(body.toString().trim())
                    }
                }

                trimmed.startsWith(">") -> {
                    flushParagraph()
                    val quoted = StringBuilder()
                    while (index < lines.size && lines[index].trim().startsWith(">")) {
                        quoted.append(lines[index].trim().removePrefix(">").trimStart()).append('\n')
                        index++
                    }
                    blocks += MdBlock.Quote(parse(quoted.toString()))
                }

                image.matches(trimmed) -> {
                    flushParagraph()
                    val match = image.find(trimmed)!!
                    blocks += MdBlock.Image(match.groupValues[2], match.groupValues[1])
                    index++
                }

                isTableStart(lines, index) -> {
                    flushParagraph()
                    val header = splitRow(lines[index])
                    val rows = mutableListOf<List<String>>()
                    index += 2
                    while (index < lines.size && lines[index].contains('|') && lines[index].isNotBlank()) {
                        rows += splitRow(lines[index])
                        index++
                    }
                    blocks += MdBlock.Table(header, rows)
                }

                listItem.matches(line) -> {
                    flushParagraph()
                    val items = mutableListOf<MdListItem>()
                    var number = 1
                    while (index < lines.size) {
                        val match = listItem.find(lines[index]) ?: break
                        val indent = match.groupValues[1].replace("\t", "    ").length
                        val marker = match.groupValues[2]
                        val ordered = marker.first().isDigit()
                        if (ordered) {
                            number = marker.dropLast(1).toIntOrNull() ?: number
                        }
                        items += MdListItem(
                            text = match.groupValues[3].trim(),
                            depth = (indent / 2).coerceIn(0, 3),
                            ordered = ordered,
                            number = number,
                        )
                        if (ordered) number++
                        index++
                    }
                    blocks += MdBlock.Bullets(items.first().ordered, items)
                }

                else -> {
                    paragraph.append(line).append('\n')
                    index++
                }
            }
        }
        flushParagraph()
        return blocks
    }

    private fun isTableStart(lines: List<String>, index: Int): Boolean {
        if (index + 1 >= lines.size) return false
        if (!lines[index].contains('|')) return false
        return tableSeparator.matches(lines[index + 1])
    }

    private fun splitRow(line: String): List<String> {
        var row = line.trim()
        if (row.startsWith("|")) row = row.substring(1)
        if (row.endsWith("|")) row = row.dropLast(1)
        return row.split('|').map { it.trim().replace("\\|", "|") }
    }
}
