package dev.kaggle.rocky.ui.notebook

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Dataset
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kaggle.rocky.data.KernelFileDto
import dev.kaggle.rocky.data.KernelStatusResponse
import dev.kaggle.rocky.model.Notebook
import dev.kaggle.rocky.ui.code.CodeColors
import dev.kaggle.rocky.ui.components.Badge
import dev.kaggle.rocky.ui.components.EmptyState
import dev.kaggle.rocky.ui.components.SectionLabel
import dev.kaggle.rocky.util.formatBytes
import dev.kaggle.rocky.util.formatCount
import dev.kaggle.rocky.util.formatDate
import dev.kaggle.rocky.util.humanKernelType
import dev.kaggle.rocky.util.humanLanguage
import dev.kaggle.rocky.util.openUrl

/**
 * Native Compose implementations of Kaggle notebook tabs beyond the main reader:
 * Input, Output, Logs, Comments, and Settings.
 */

@Composable
internal fun InputTab(
    notebook: Notebook,
    onOpenNotebook: (owner: String, slug: String) -> Unit,
    onOpenWeb: (String) -> Unit,
) {
    if (notebook.totalInputSources == 0) {
        EmptyState(
            icon = Icons.Outlined.Dataset,
            title = "Tidak ada data input",
            subtitle = "Notebook ini tidak melampirkan dataset, kompetisi, model, atau notebook input di metadata API.",
            modifier = Modifier.fillMaxSize(),
            action = {
                TextButton(onClick = { onOpenWeb("${notebook.webUrl}/input") }) {
                    Text("Cek di Kaggle")
                }
            },
        )
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (notebook.datasetDataSources.isNotEmpty()) {
            item(key = "ds-label") { SectionLabel("Dataset (${notebook.datasetDataSources.size})") }
            items(notebook.datasetDataSources, key = { "ds-$it" }) { ref ->
                InputSourceRow(
                    icon = Icons.Outlined.Dataset,
                    title = ref.substringAfter('/'),
                    subtitle = ref,
                    tint = MaterialTheme.colorScheme.primary,
                    onClick = { onOpenWeb("https://www.kaggle.com/datasets/$ref") },
                )
            }
        }
        if (notebook.competitionDataSources.isNotEmpty()) {
            item(key = "comp-label") { SectionLabel("Kompetisi (${notebook.competitionDataSources.size})") }
            items(notebook.competitionDataSources, key = { "comp-$it" }) { slug ->
                InputSourceRow(
                    icon = Icons.Outlined.EmojiEvents,
                    title = slug,
                    subtitle = "competitions/$slug",
                    tint = MaterialTheme.colorScheme.tertiary,
                    onClick = { onOpenWeb("https://www.kaggle.com/competitions/$slug") },
                )
            }
        }
        if (notebook.kernelDataSources.isNotEmpty()) {
            item(key = "nb-label") { SectionLabel("Notebook (${notebook.kernelDataSources.size})") }
            items(notebook.kernelDataSources, key = { "nb-$it" }) { ref ->
                val owner = ref.substringBefore('/', "")
                val slug = ref.substringAfter('/', "")
                InputSourceRow(
                    icon = Icons.Outlined.Code,
                    title = slug.ifBlank { ref },
                    subtitle = "$ref · buka di Rocky",
                    tint = MaterialTheme.colorScheme.secondary,
                    onClick = {
                        if (owner.isNotBlank() && slug.isNotBlank()) onOpenNotebook(owner, slug)
                        else onOpenWeb("https://www.kaggle.com/code/$ref")
                    },
                )
            }
        }
        if (notebook.modelDataSources.isNotEmpty()) {
            item(key = "mdl-label") { SectionLabel("Model (${notebook.modelDataSources.size})") }
            items(notebook.modelDataSources, key = { "mdl-$it" }) { ref ->
                InputSourceRow(
                    icon = Icons.Outlined.Hub,
                    title = ref.substringAfter('/'),
                    subtitle = ref,
                    tint = MaterialTheme.colorScheme.primary,
                    onClick = { onOpenWeb("https://www.kaggle.com/models/$ref") },
                )
            }
        }
    }
}

@Composable
private fun InputSourceRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tint: Color,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
        Column(
            Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Icons.Outlined.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun OutputTab(
    state: NotebookUiState,
    onDownload: (KernelFileDto) -> Unit,
    onOpenEditor: () -> Unit,
) {
    if (state.outputFiles.isEmpty()) {
        EmptyState(
            icon = Icons.Outlined.FolderOpen,
            title = "Belum ada file output",
            subtitle = "Notebook ini tidak menghasilkan file, atau belum pernah dijalankan. Kamu tetap bisa menjalankannya di editor interaktif.",
            modifier = Modifier.fillMaxSize(),
            action = {
                TextButton(onClick = onOpenEditor) { Text("Jalankan di editor") }
            },
        )
        return
    }

    val totalBytes = state.outputFiles.sumOf { it.size }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "hint") {
            Text(
                text = "${state.outputFiles.size} file (${formatBytes(totalBytes)}) · ketuk file untuk mengunduh ke Downloads/Rocky.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        items(state.outputFiles, key = { it.name }) { file ->
            val downloading = state.downloading == file.name
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .clickable(enabled = !downloading) { onDownload(file) }
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.InsertDriveFile,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
                Column(
                    Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp)
                ) {
                    Text(
                        text = file.name,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = formatBytes(file.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (downloading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription = "Unduh ${file.name}",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
internal fun LogsTab(
    status: KernelStatusResponse?,
    log: String?,
    loading: Boolean,
    onRefresh: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "status") {
            val shape = RoundedCornerShape(14.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), shape)
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Terminal,
                    contentDescription = null,
                    tint = statusColor(status?.status),
                    modifier = Modifier.size(22.dp),
                )
                Column(
                    Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Status: ${humanStatus(status?.status)}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    status?.failureMessage?.takeIf { it.isNotBlank() }?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } ?: Text(
                        text = "Sumber: GET /api/v1/kernels/status & /output",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (loading) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Muat ulang log")
                    }
                }
            }
        }

        if (log.isNullOrBlank()) {
            item(key = "empty-log") {
                EmptyState(
                    icon = Icons.Outlined.Terminal,
                    title = if (loading) "Memuat log…" else "Log belum tersedia",
                    subtitle = "Notebook belum menghasilkan log eksekusi, atau sedang membaca salinan offline.",
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            item(key = "log-terminal") {
                val coloredLog = buildAnnotatedString {
                    val lines = log.lineSequence().take(500).toList()
                    lines.forEachIndexed { idx, line ->
                        val lower = line.lowercase()
                        val color = when {
                            "error" in lower || "traceback" in lower || "exception" in lower -> CodeColors.errorText
                            "warn" in lower -> Color(0xFFFFC107)
                            else -> CodeColors.text
                        }
                        pushStyle(SpanStyle(color = color))
                        append(line)
                        pop()
                        if (idx < lines.lastIndex) append('\n')
                    }
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(CodeColors.background)
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(Color.White.copy(alpha = 0.04f))
                            .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Execution Log",
                            color = CodeColors.headerText,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(log))
                                Toast.makeText(context, "Log disalin", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ContentCopy,
                                contentDescription = "Salin log",
                                tint = CodeColors.headerText,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    Box(
                        Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(12.dp)
                    ) {
                        Text(
                            text = coloredLog,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun CommentsTab(notebook: Notebook) {
    val context = LocalContext.current
    EmptyState(
        icon = Icons.Outlined.Forum,
        title = "Komentar & Diskusi",
        subtitle = "API publik Kaggle (/api/v1) belum menyediakan endpoint komentar. Buka thread komentar langsung di Kaggle bila ingin membaca atau membalas diskusi.",
        modifier = Modifier.fillMaxSize(),
        action = {
            FilledTonalButton(
                onClick = { openUrl(context, notebook.commentsUrl) },
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.OpenInBrowser,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("Buka komentar di Kaggle")
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsTab(
    notebook: Notebook,
    status: KernelStatusResponse?,
    onOpenEditor: () -> Unit,
    onOpenWeb: () -> Unit,
) {
    val machine = when {
        notebook.machineShape?.contains("gpu", ignoreCase = true) == true || notebook.gpu ->
            notebook.machineShape ?: "GPU"
        notebook.tpu -> notebook.machineShape ?: "TPU"
        else -> notebook.machineShape ?: "CPU"
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                InfoRow("Referensi", notebook.ref)
                InfoRow("Pemilik", notebook.author)
                InfoRow("Visibilitas", if (notebook.isPrivate) "Privat" else "Publik")
                InfoRow("Status run", humanStatus(status?.status))
                InfoRow("Bahasa", humanLanguage(notebook.language))
                InfoRow("Jenis", humanKernelType(notebook.kernelType))
                InfoRow("Versi", "v${notebook.version}")
                InfoRow("Vote", formatCount(notebook.votes))
                InfoRow("Jumlah sel", "${notebook.cells.size} (${notebook.codeCellCount} kode · ${notebook.markdownCellCount} markdown)")
                InfoRow("Terakhir dijalankan", formatDate(notebook.lastRun))
                InfoRow("Mesin", machine)
                InfoRow("Internet", if (notebook.internet) "Aktif" else "Nonaktif")
                notebook.dockerImage?.takeIf { it.isNotBlank() }?.let { InfoRow("Docker image", it) }
            }
        }

        if (notebook.categoryIds.isNotEmpty()) {
            item(key = "tags") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Tag & Kategori",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        notebook.categoryIds.forEach { tag ->
                            Badge(tag, tint = MaterialTheme.colorScheme.secondary)
                        }
                    }
                }
            }
        }

        item(key = "editor") {
            FilledTonalButton(
                onClick = onOpenEditor,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Outlined.PlayCircle,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("Jalankan & edit di editor interaktif")
            }
        }
        item(key = "open") {
            OutlinedButton(
                onClick = onOpenWeb,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Outlined.OpenInBrowser,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("Buka di browser")
            }
        }
        item(key = "note") {
            Text(
                text = "Semua tab utama (Notebook, Input, Output, Logs, Settings) dan editor notebook dirender 100% secara native di Jetpack Compose tanpa WebView. Request ke Kaggle (/api/i/kernels.KernelsService) berjalan di background untuk sinkronisasi draft, pengaturan akselerator, kuota, dan riwayat versi.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(136.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
}

internal fun humanStatus(raw: String?): String = when (raw?.lowercase()?.trim()) {
    "complete", "completed" -> "Selesai"
    "running" -> "Berjalan"
    "queued" -> "Antre"
    "error", "failed" -> "Error"
    "cancelacknowledged", "canceled", "cancelled" -> "Dibatalkan"
    null, "" -> "—"
    else -> raw
}

@Composable
internal fun statusColor(raw: String?): Color = when (raw?.lowercase()?.trim()) {
    "complete", "completed" -> MaterialTheme.colorScheme.primary
    "running", "queued" -> MaterialTheme.colorScheme.tertiary
    "error", "failed" -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}
