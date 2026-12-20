package dev.kaggle.rocky.ui.code

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight

/** Fixed "carbon" palette so code stays readable in both light and dark themes. */
object CodeColors {
    val background = Color(0xFF0D1524)
    val header = Color(0xFF16203380)
    val text = Color(0xFFE6EDF7)
    val keyword = Color(0xFFFF7B93)
    val string = Color(0xFF9ED8FF)
    val comment = Color(0xFF7C8CA3)
    val number = Color(0xFF7CC7FF)
    val function = Color(0xFFC9A8FF)
    val accent = Color(0xFF20BEFF)
    val headerText = Color(0xFF8FA1B8)
    val errorBackground = Color(0xFF2A1215)
    val errorText = Color(0xFFFFB4AB)
}

/**
 * Tiny hand-rolled highlighter: keywords, strings, comments, numbers and call sites.
 * It is not a real tokenizer, but it is fast, allocation-light and never crashes on
 * half-finished notebook cells.
 */
object Syntax {

    private val pythonKeywords = setOf(
        "False", "None", "True", "and", "as", "assert", "async", "await", "break", "class",
        "continue", "def", "del", "elif", "else", "except", "finally", "for", "from", "global",
        "if", "import", "in", "is", "lambda", "nonlocal", "not", "or", "pass", "raise", "return",
        "try", "while", "with", "yield", "match", "case", "self", "print",
    )

    private val rKeywords = setOf(
        "if", "else", "repeat", "while", "function", "for", "in", "next", "break", "TRUE",
        "FALSE", "NULL", "NA", "Inf", "NaN", "library", "require", "return", "local", "print",
        "c", "list", "data.frame", "ggplot", "function",
    )

    private val juliaKeywords = setOf(
        "function", "end", "if", "else", "elseif", "for", "while", "return", "using", "import",
        "struct", "mutable", "module", "begin", "let", "do", "try", "catch", "finally", "true",
        "false", "nothing", "const", "global", "local",
    )

    private val sqlKeywords = setOf(
        "select", "from", "where", "group", "by", "order", "having", "limit", "join", "left",
        "right", "inner", "outer", "on", "as", "and", "or", "not", "null", "insert", "into",
        "values", "update", "set", "delete", "create", "table", "view", "with", "union", "all",
        "distinct", "case", "when", "then", "else", "end", "count", "sum", "avg", "min", "max",
    )

    fun highlight(code: String, language: String): AnnotatedString {
        val lang = language.lowercase()
        val keywords = when (lang) {
            "r", "rmarkdown" -> rKeywords
            "julia" -> juliaKeywords
            "sql", "sqlite" -> sqlKeywords
            else -> pythonKeywords
        }
        val lineComment = if (lang == "sql" || lang == "sqlite") "--" else "#"

        return buildAnnotatedString {
            var index = 0
            while (index < code.length) {
                val char = code[index]

                when {
                    code.startsWith(lineComment, index) -> {
                        val end = code.indexOf('\n', index).let { if (it < 0) code.length else it }
                        pushStyle(SpanStyle(color = CodeColors.comment, fontStyle = FontStyle.Italic))
                        append(code.substring(index, end))
                        pop()
                        index = end
                    }

                    char == '"' || char == '\'' -> {
                        val triple = code.startsWith(char.toString().repeat(3), index)
                        val delimiter = if (triple) char.toString().repeat(3) else char.toString()
                        val end = code.indexOf(delimiter, index + delimiter.length)
                        val stop = if (end < 0) code.length else end + delimiter.length
                        pushStyle(SpanStyle(color = CodeColors.string))
                        append(code.substring(index, stop))
                        pop()
                        index = stop
                    }

                    char.isDigit() -> {
                        var end = index
                        while (end < code.length && (code[end].isLetterOrDigit() || code[end] == '.' || code[end] == '_')) end++
                        pushStyle(SpanStyle(color = CodeColors.number))
                        append(code.substring(index, end))
                        pop()
                        index = end
                    }

                    char.isLetter() || char == '_' -> {
                        var end = index
                        while (end < code.length && (code[end].isLetterOrDigit() || code[end] == '_')) end++
                        val word = code.substring(index, end)
                        var lookahead = end
                        while (lookahead < code.length && code[lookahead] == ' ') lookahead++
                        val isCall = lookahead < code.length && code[lookahead] == '('
                        val isKeyword = if (lang == "sql" || lang == "sqlite") {
                            word.lowercase() in keywords
                        } else {
                            word in keywords
                        }
                        val style = when {
                            isKeyword -> SpanStyle(color = CodeColors.keyword, fontWeight = FontWeight.Medium)
                            isCall -> SpanStyle(color = CodeColors.function)
                            word.length > 1 && word.all { it.isUpperCase() || it == '_' } -> SpanStyle(color = CodeColors.number)
                            else -> null
                        }
                        if (style != null) {
                            pushStyle(style)
                            append(word)
                            pop()
                        } else {
                            append(word)
                        }
                        index = end
                    }

                    char == '@' -> {
                        var end = index + 1
                        while (end < code.length && (code[end].isLetterOrDigit() || code[end] == '_' || code[end] == '.')) end++
                        pushStyle(SpanStyle(color = CodeColors.accent))
                        append(code.substring(index, end))
                        pop()
                        index = end
                    }

                    else -> {
                        append(char)
                        index++
                    }
                }
            }
        }
    }
}
