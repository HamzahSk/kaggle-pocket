package dev.kaggle.rocky.ui.code

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.UnfoldLess
import androidx.compose.material.icons.outlined.UnfoldMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kaggle.rocky.util.humanLanguage

/**
 * A code cell matching Kaggle's `.code_cell > .input_area` structure: header with
 * `In [n]` prompt, line count, collapse/expand toggle, copy button, and horizontally
 * scrollable syntax-highlighted source.
 */
@Composable
fun CodeBlock(
    code: String,
    language: String,
    executionCount: Int? = null,
    hiddenGlobally: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val highlighted = remember(code, language) { Syntax.highlight(code, language) }
    val lineCount = remember(code) { code.count { it == '\n' } + 1 }
    var hidden by remember(code, hiddenGlobally) { mutableStateOf(hiddenGlobally) }
    var expanded by remember(code) { mutableStateOf(lineCount <= COLLAPSE_AFTER) }
    val visibleCode = if (expanded) code else code.lineSequence().take(COLLAPSE_AFTER).joinToString("\n")
    val visibleHighlighted = remember(visibleCode, language) { Syntax.highlight(visibleCode, language) }
    val shape = RoundedCornerShape(12.dp)

    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(CodeColors.background)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(Color.White.copy(alpha = 0.04f))
                .clickable { hidden = !hidden }
                .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (executionCount != null) "In [$executionCount]:" else humanLanguage(language),
                color = CodeColors.accent,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (hidden) "Kode disembunyikan · $lineCount baris" else if (lineCount > 1) "$lineCount baris" else "",
                color = CodeColors.headerText,
                fontSize = 11.sp,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = { hidden = !hidden },
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = if (hidden) Icons.Outlined.UnfoldMore else Icons.Outlined.UnfoldLess,
                    contentDescription = if (hidden) "Tampilkan kode" else "Sembunyikan kode",
                    tint = CodeColors.headerText,
                    modifier = Modifier.size(16.dp),
                )
            }
            IconButton(
                onClick = {
                    clipboard.setText(AnnotatedString(code))
                    Toast.makeText(context, "Kode disalin", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = "Salin kode",
                    tint = CodeColors.headerText,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        if (!hidden) {
            Box(
                Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Text(
                    text = if (expanded) highlighted else visibleHighlighted,
                    color = CodeColors.text,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    softWrap = false,
                )
            }

            if (!expanded) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Color.White.copy(alpha = 0.03f))
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { expanded = true }) {
                        Icon(
                            imageVector = Icons.Outlined.UnfoldMore,
                            contentDescription = null,
                            tint = CodeColors.accent,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Tampilkan ${lineCount - COLLAPSE_AFTER} baris lagi",
                            color = CodeColors.accent,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }
    }
}

private const val COLLAPSE_AFTER = 28
