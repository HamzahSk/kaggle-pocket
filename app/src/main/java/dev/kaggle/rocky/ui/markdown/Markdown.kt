package dev.kaggle.rocky.ui.markdown

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import dev.kaggle.rocky.ui.code.CodeBlock
import dev.kaggle.rocky.ui.components.DataTable

@Composable
fun MarkdownView(
    markdown: String,
    modifier: Modifier = Modifier,
) {
    val blocks = remember(markdown) { MarkdownParser.parse(markdown) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        blocks.forEach { block -> MdBlockView(block) }
    }
}

@Composable
private fun MdBlockView(block: MdBlock) {
    when (block) {
        is MdBlock.Heading -> Text(
            text = inlineString(block.text),
            style = when (block.level) {
                1 -> MaterialTheme.typography.headlineSmall
                2 -> MaterialTheme.typography.titleLarge
                3 -> MaterialTheme.typography.titleMedium
                else -> MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp)
            },
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = if (block.level <= 2) 6.dp else 2.dp),
        )

        is MdBlock.Paragraph -> InlineMarkdown(
            text = block.text,
            style = MaterialTheme.typography.bodyLarge,
        )

        is MdBlock.Code -> CodeBlock(
            code = block.code,
            language = block.language.orEmpty(),
            modifier = Modifier.fillMaxWidth(),
        )

        is MdBlock.Bullets -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            block.items.forEach { item ->
                Row(Modifier.padding(start = (item.depth * 14).dp)) {
                    Text(
                        text = if (item.ordered) "${item.number}." else "•",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(if (item.ordered) 24.dp else 16.dp),
                    )
                    InlineMarkdown(
                        text = item.text,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        is MdBlock.Table -> DataTable(
            header = block.header,
            rows = block.rows,
            modifier = Modifier.fillMaxWidth(),
        )

        is MdBlock.Quote -> Row(
            Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
        ) {
            Box(
                Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
            )
            Column(Modifier.padding(start = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                block.blocks.forEach { inner -> MdBlockView(inner) }
            }
        }

        is MdBlock.Image -> MarkdownImage(block.url, block.alt)

        is MdBlock.Math -> Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(10.dp)
        ) {
            Text(
                text = block.latex,
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        MdBlock.Rule -> HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant,
            modifier = Modifier.padding(vertical = 4.dp),
        )
    }
}

@Composable
private fun MarkdownImage(url: String, alt: String) {
    if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("data:image")) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AsyncImage(
                model = url,
                contentDescription = alt.ifBlank { null },
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
            if (alt.isNotBlank()) {
                Text(
                    text = alt,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    } else {
        Text(
            text = "Gambar lokal tidak tersedia: ${alt.ifBlank { url }}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private data class LinkSpan(val start: Int, val end: Int, val url: String)

private data class InlineResult(val text: AnnotatedString, val links: List<LinkSpan>)

private fun inlineString(text: String): AnnotatedString = buildAnnotatedString { append(text) }

@Composable
fun InlineMarkdown(
    text: String,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val inline = remember(text, scheme.primary, scheme.surfaceVariant) {
        buildInline(text, scheme.primary, scheme.surfaceVariant, scheme.primary)
    }
    val uriHandler = LocalUriHandler.current
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }

    Text(
        text = inline.text,
        style = style,
        color = color,
        onTextLayout = { layout = it },
        modifier = if (inline.links.isEmpty()) modifier else modifier.pointerInput(inline.links) {
            detectTapGestures { position ->
                val result = layout ?: return@detectTapGestures
                val offset = result.getOffsetForPosition(position)
                inline.links.firstOrNull { offset >= it.start && offset < it.end }?.let { link ->
                    runCatching { uriHandler.openUri(link.url) }
                }
            }
        },
    )
}

private fun buildInline(
    text: String,
    linkColor: Color,
    codeBackground: Color,
    codeColor: Color,
): InlineResult {
    val links = mutableListOf<LinkSpan>()
    val builder = AnnotatedString.Builder()
    appendInline(builder, text, linkColor, codeBackground, codeColor, links, allowBold = true)
    return InlineResult(builder.toAnnotatedString(), links)
}

private fun appendInline(
    out: AnnotatedString.Builder,
    text: String,
    linkColor: Color,
    codeBackground: Color,
    codeColor: Color,
    links: MutableList<LinkSpan>,
    allowBold: Boolean,
) {
    val plain = StringBuilder()
    fun flush() {
        if (plain.isNotEmpty()) {
            out.append(plain.toString())
            plain.setLength(0)
        }
    }

    fun appendLink(label: String, url: String) {
        flush()
        val start = out.length
        out.pushStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
        out.append(label)
        out.pop()
        links += LinkSpan(start, out.length, url)
    }

    var index = 0
    while (index < text.length) {
        val char = text[index]
        when {
            char == '\\' && index + 1 < text.length -> {
                plain.append(text[index + 1])
                index += 2
            }

            allowBold && (text.startsWith("**", index) || text.startsWith("__", index)) -> {
                val marker = text.substring(index, index + 2)
                val end = text.indexOf(marker, index + 2)
                if (end > index + 2) {
                    flush()
                    out.pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    appendInline(
                        out,
                        text.substring(index + 2, end),
                        linkColor,
                        codeBackground,
                        codeColor,
                        links,
                        allowBold = false,
                    )
                    out.pop()
                    index = end + 2
                } else {
                    plain.append(char)
                    index++
                }
            }

            text.startsWith("~~", index) -> {
                val end = text.indexOf("~~", index + 2)
                if (end > index + 2) {
                    flush()
                    out.pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                    appendInline(
                        out,
                        text.substring(index + 2, end),
                        linkColor,
                        codeBackground,
                        codeColor,
                        links,
                        allowBold = false,
                    )
                    out.pop()
                    index = end + 2
                } else {
                    plain.append(char)
                    index++
                }
            }

            char == '`' -> {
                val end = text.indexOf('`', index + 1)
                if (end > index + 1) {
                    flush()
                    out.pushStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            background = codeBackground,
                            color = codeColor,
                        )
                    )
                    out.append(text.substring(index + 1, end))
                    out.pop()
                    index = end + 1
                } else {
                    plain.append(char)
                    index++
                }
            }

            char == '[' -> {
                val labelEnd = text.indexOf("](", index)
                val close = if (labelEnd > index) text.indexOf(')', labelEnd + 2) else -1
                if (labelEnd > index && close > labelEnd) {
                    val label = text.substring(index + 1, labelEnd)
                    val url = text.substring(labelEnd + 2, close).trim().substringBefore(' ')
                    if (url.isNotBlank()) appendLink(label, url) else plain.append(label)
                    index = close + 1
                } else {
                    plain.append(char)
                    index++
                }
            }

            text.startsWith("http://", index) || text.startsWith("https://", index) -> {
                var end = index
                while (end < text.length && !text[end].isWhitespace() && text[end] !in ")]},") end++
                appendLink(text.substring(index, end), text.substring(index, end))
                index = end
            }

            (char == '*' || char == '_') && index + 1 < text.length && !text[index + 1].isWhitespace() -> {
                val end = text.indexOf(char, index + 1)
                val valid = end > index + 1 &&
                    (char != '_' || end + 1 >= text.length || !text[end + 1].isLetterOrDigit())
                if (valid) {
                    flush()
                    out.pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                    appendInline(
                        out,
                        text.substring(index + 1, end),
                        linkColor,
                        codeBackground,
                        codeColor,
                        links,
                        allowBold = false,
                    )
                    out.pop()
                    index = end + 1
                } else {
                    plain.append(char)
                    index++
                }
            }

            else -> {
                plain.append(char)
                index++
            }
        }
    }
    flush()
}

private const val MAX_TABLE_ROWS = 60