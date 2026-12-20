package dev.kaggle.rocky.ui.html

/**
 * Extracts the first HTML `<table>` (what pandas `df.head()` / `display()` emits inside
 * `text/html` outputs) into plain rows that can be drawn with Compose instead of a
 * WebView. Returns null when there is no table.
 */
object HtmlTableParser {

    data class Parsed(val header: List<String>, val rows: List<List<String>>)

    private val tableRe = Regex("(?is)<table[^>]*>(.*?)</table>")
    private val rowRe = Regex("(?is)<tr[^>]*>(.*?)</tr>")
    private val cellRe = Regex("(?is)<t([hd])[^>]*>(.*?)</t[hd]>")
    private val brRe = Regex("(?is)<br\\s*/?>")
    private val tagRe = Regex("(?is)<[^>]+>")
    private val entityRe = Regex("&(#x?[0-9a-fA-F]+|[a-zA-Z][a-zA-Z0-9]*);")

    fun parse(html: String): Parsed? {
        val body = tableRe.find(html)?.groupValues?.get(1) ?: return null
        val rawRows = rowRe.findAll(body).map { row ->
            cellRe.findAll(row.groupValues[1]).map { cell -> clean(cell.groupValues[2]) }.toList()
        }.filter { it.isNotEmpty() }.toList()
        if (rawRows.isEmpty()) return null
        return Parsed(header = rawRows.first(), rows = rawRows.drop(1))
    }

    fun clean(html: String): String =
        decodeEntities(html.replace(brRe, "\n").replace(tagRe, "")).trim()

    private fun decodeEntities(text: String): String = entityRe.replace(text) { match ->
        val code = match.groupValues[1]
        when {
            code.startsWith("#x", ignoreCase = true) ->
                code.drop(2).toIntOrNull(16)?.let(::codePoint) ?: match.value
            code.startsWith("#") ->
                code.drop(1).toIntOrNull()?.let(::codePoint) ?: match.value
            else -> when (code.lowercase()) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                "nbsp" -> " "
                "ndash" -> "–"
                "mdash" -> "—"
                "hellip" -> "…"
                "times" -> "×"
                "plusmn" -> "±"
                "deg" -> "°"
                "micro" -> "µ"
                else -> match.value
            }
        }
    }

    private fun codePoint(value: Int): String =
        runCatching { String(Character.toChars(value)) }.getOrDefault("")
}
