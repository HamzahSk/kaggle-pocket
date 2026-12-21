package dev.kaggle.rocky.ui.notebook

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.kaggle.rocky.model.CellOutput
import dev.kaggle.rocky.ui.code.CodeColors
import dev.kaggle.rocky.ui.components.DataTable
import dev.kaggle.rocky.ui.html.HtmlTableParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun CellOutputs(
    outputs: List<CellOutput>,
    onOpenWeb: () -> Unit,
    executionCount: Int? = null,
    modifier: Modifier = Modifier,
) {
    if (outputs.isEmpty()) return
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        outputs.forEach { output ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (output.isResult && executionCount != null) {
                    Text(
                        text = "Out [$executionCount]:",
                        color = MaterialTheme.colorScheme.secondary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
                when (output) {
                    is CellOutput.Text -> TextOutput(output)
                    is CellOutput.Image -> ImageOutput(output.base64)
                    is CellOutput.Html -> HtmlOutput(output.html, output.plain, onOpenWeb)
                }
            }
        }
    }
}

@Composable
private fun TextOutput(output: CellOutput.Text) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (output.isError) CodeColors.errorBackground else CodeColors.background.copy(alpha = 0.72f))
            .horizontalScroll(rememberScrollState())
            .padding(10.dp)
    ) {
        Text(
            text = output.text.trimEnd(),
            color = if (output.isError) CodeColors.errorText else CodeColors.text,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            softWrap = false,
        )
    }
}

private sealed interface ImageState {
    data object Loading : ImageState
    data class Ready(val bitmap: Bitmap) : ImageState
    data object Failed : ImageState
}

@Composable
private fun ImageOutput(base64: String) {
    val state by produceState<ImageState>(ImageState.Loading, base64) {
        value = withContext(Dispatchers.Default) {
            runCatching {
                val bytes = Base64.decode(base64.filterNot { it.isWhitespace() }, Base64.DEFAULT)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()?.let { ImageState.Ready(it) } ?: ImageState.Failed
        }
    }
    when (val current = state) {
        ImageState.Loading -> Box(
            Modifier
                .fillMaxWidth()
                .height(120.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White.copy(alpha = 0.05f)),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(24.dp),
                strokeWidth = 2.dp,
                color = CodeColors.accent,
            )
        }

        ImageState.Failed -> Text(
            text = "Gambar output tidak bisa ditampilkan.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        is ImageState.Ready -> {
            var preview by remember { mutableStateOf(false) }
            Image(
                bitmap = current.bitmap.asImageBitmap(),
                contentDescription = "Output gambar notebook",
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { preview = true },
            )
            if (preview) {
                ImagePreviewDialog(current.bitmap) { preview = false }
            }
        }
    }
}

@Composable
private fun ImagePreviewDialog(bitmap: Bitmap, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onDismiss() }) }
        ) {
            var scale by remember { mutableFloatStateOf(1f) }
            var offset by remember { mutableStateOf(Offset.Zero) }
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "Pratinjau output",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 6f)
                            offset = if (scale > 1f) offset + pan else Offset.Zero
                        }
                    }
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
            )
            Text(
                text = "Cubit untuk zoom · ketuk dua kali untuk menutup",
                color = Color.White.copy(alpha = 0.65f),
                fontSize = 11.sp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 24.dp),
            )
        }
    }
}

@Composable
private fun HtmlOutput(html: String, plain: String?, onOpenWeb: () -> Unit) {
    val parsed = remember(html) { HtmlTableParser.parse(html) }
    if (parsed != null && (parsed.header.isNotEmpty() || parsed.rows.isNotEmpty())) {
        DataTable(
            header = parsed.header,
            rows = parsed.rows,
            maxRows = 40,
            cellWidth = 112.dp,
        )
        return
    }

    val fallbackText = remember(html, plain) {
        val cleaned = HtmlTableParser.clean(
            html
                .replace(Regex("(?is)<script[^>]*>.*?</script>"), "")
                .replace(Regex("(?is)<style[^>]*>.*?</style>"), "")
        )
        val chosen = when {
            cleaned.isNotBlank() && cleaned.length <= 4000 -> cleaned
            !plain.isNullOrBlank() -> plain.trim()
            else -> ""
        }
        chosen
    }
    val hasInteractiveScript = remember(html) {
        html.contains("<script", ignoreCase = true) ||
            html.contains("plotly", ignoreCase = true) ||
            html.contains("bokeh", ignoreCase = true) ||
            html.contains("vega", ignoreCase = true)
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(CodeColors.background)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (fallbackText.isNotBlank()) {
            Text(
                text = fallbackText,
                color = CodeColors.text,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                maxLines = 18,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (hasInteractiveScript || fallbackText.isBlank()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.05f))
                    .clickable { onOpenWeb() }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.OpenInBrowser,
                    contentDescription = null,
                    tint = CodeColors.accent,
                    modifier = Modifier.size(18.dp),
                )
                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(
                        text = if (hasInteractiveScript) "Output interaktif (JS / Plot)" else "Output HTML",
                        color = CodeColors.text,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Buka di editor interaktif untuk tampilan penuh.",
                        color = CodeColors.headerText,
                        fontSize = 11.sp,
                    )
                }
                Text("Buka", color = CodeColors.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
