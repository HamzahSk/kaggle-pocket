package dev.kaggle.rocky.ui.notebook

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.kaggle.rocky.Graph
import dev.kaggle.rocky.data.KernelFileDto
import dev.kaggle.rocky.model.CellKind
import dev.kaggle.rocky.model.Notebook
import dev.kaggle.rocky.ui.code.CodeBlock
import dev.kaggle.rocky.ui.components.Badge
import dev.kaggle.rocky.ui.components.EmptyState
import dev.kaggle.rocky.ui.components.ErrorState
import dev.kaggle.rocky.ui.markdown.MarkdownView
import dev.kaggle.rocky.util.formatBytes
import dev.kaggle.rocky.util.formatCount
import dev.kaggle.rocky.util.formatDate
import dev.kaggle.rocky.util.humanKernelType
import dev.kaggle.rocky.util.humanLanguage
import dev.kaggle.rocky.util.openUrl
import dev.kaggle.rocky.util.relativeTime
import dev.kaggle.rocky.util.shareUrl

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotebookScreen(
    owner: String,
    slug: String,
    onBack: () -> Unit,
    onOpenEditor: () -> Unit,
) {
    val container = Graph.container
    val context = LocalContext.current
    val vm: NotebookViewModel = viewModel(key = "notebook:$owner/$slug") {
        NotebookViewModel(
            owner = owner,
            slug = slug,
            repository = container.repository,
            library = container.library,
            context = container.appContext,
        )
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val notebook = state.notebook

    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        vm.consumeMessage()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = notebook?.title ?: "$owner/$slug",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = notebook?.let { "${it.author} · ${it.ref}" } ?: "Memuat notebook…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Kembali",
                        )
                    }
                },
                actions = {
                    if (notebook != null) {
                        IconButton(onClick = onOpenEditor) {
                            Icon(
                                imageVector = Icons.Outlined.PlayCircle,
                                contentDescription = "Jalankan & edit di editor interaktif",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                        IconButton(onClick = vm::toggleSaved) {
                            Icon(
                                imageVector = if (state.savedOffline) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                                contentDescription = if (state.savedOffline) "Hapus dari offline" else "Simpan offline",
                                tint = if (state.savedOffline) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { shareUrl(context, notebook.webUrl, notebook.title) }) {
                            Icon(
                                imageVector = Icons.Outlined.Share,
                                contentDescription = "Bagikan",
                            )
                        }
                        IconButton(onClick = { openUrl(context, notebook.webUrl) }) {
                            Icon(
                                imageVector = Icons.Outlined.OpenInBrowser,
                                contentDescription = "Buka di Kaggle",
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when {
                state.loading && notebook == null -> CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                )

                notebook == null -> ErrorState(
                    message = state.error ?: "Notebook belum bisa dimuat.",
                    onRetry = vm::retry,
                    modifier = Modifier.align(Alignment.Center),
                )

                else -> NotebookContent(
                    notebook = notebook,
                    state = state,
                    onOpenWeb = { openUrl(context, notebook.webUrl) },
                    onOpenEditor = onOpenEditor,
                    onDownload = vm::downloadOutput,
                )
            }
            if (state.refreshing) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                )
            }
        }
    }
}

@Composable
private fun NotebookContent(
    notebook: Notebook,
    state: NotebookUiState,
    onOpenWeb: () -> Unit,
    onOpenEditor: () -> Unit,
    onDownload: (KernelFileDto) -> Unit,
) {
    var tab by rememberSaveable(notebook.ref) { mutableStateOf(0) }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Badge(humanLanguage(notebook.language))
            Badge(
                text = humanKernelType(notebook.kernelType),
                tint = MaterialTheme.colorScheme.secondary,
            )
            if (notebook.gpu) Badge("GPU", tint = MaterialTheme.colorScheme.tertiary)
            if (notebook.tpu) Badge("TPU", tint = MaterialTheme.colorScheme.tertiary)
            if (notebook.internet) Badge("Internet", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            Text(
                text = "v${notebook.version}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        TabRow(
            selectedTabIndex = tab,
            containerColor = MaterialTheme.colorScheme.background,
        ) {
            Tab(
                selected = tab == 0,
                onClick = { tab = 0 },
                text = { Text("Notebook") },
            )
            Tab(
                selected = tab == 1,
                onClick = { tab = 1 },
                text = {
                    Text(
                        if (state.outputFiles.isNotEmpty()) "Output (${state.outputFiles.size})" else "Output"
                    )
                },
            )
            Tab(
                selected = tab == 2,
                onClick = { tab = 2 },
                text = { Text("Info") },
            )
        }

        when (tab) {
            0 -> NotebookTab(notebook, state, onOpenEditor, onOpenWeb)
            1 -> OutputTab(state, onDownload, onOpenEditor)
            else -> InfoTab(notebook, onOpenEditor, onOpenWeb)
        }
    }
}

@Composable
private fun NotebookTab(
    notebook: Notebook,
    state: NotebookUiState,
    onOpenEditor: () -> Unit,
    onOpenWeb: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (state.offlineCopy) {
            item(key = "offline") { OfflineBanner() }
        }
        item(key = "header") { NotebookHeader(notebook) }
        item(key = "run-interactive") {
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

        itemsIndexed(
            items = notebook.cells,
            key = { index, _ -> "cell-$index" },
        ) { _, cell ->
            when (cell.kind) {
                CellKind.Markdown -> MarkdownView(
                    markdown = cell.source,
                    modifier = Modifier.fillMaxWidth(),
                )

                CellKind.Code -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CodeBlock(
                        code = cell.source,
                        language = notebook.language,
                        executionCount = cell.executionCount,
                    )
                    CellOutputs(
                        outputs = cell.outputs,
                        onOpenWeb = onOpenEditor,
                    )
                }

                CellKind.Raw -> Text(
                    text = cell.source,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (notebook.cells.isEmpty()) {
            item(key = "empty") {
                Text(
                    text = "Notebook ini kosong.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        item(key = "footer") {
            TextButton(
                onClick = onOpenWeb,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Buka di browser")
            }
        }
    }
}

@Composable
private fun NotebookHeader(notebook: Notebook) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = notebook.title,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Person,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = notebook.author,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "·",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Icon(
                imageVector = Icons.Outlined.ThumbUp,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = formatCount(notebook.votes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = "${notebook.cells.size} sel · ${notebook.codeCellCount} sel kode · dijalankan ${relativeTime(notebook.lastRun)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun OfflineBanner() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.tertiary.copy(alpha = 0.12f))
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Outlined.CloudOff,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = "Kamu sedang membaca salinan offline.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

@Composable
private fun OutputTab(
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

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "hint") {
            Text(
                text = "Ketuk file untuk mengunduh ke Downloads/Rocky. Link unduhan sementara dibuat oleh Kaggle.",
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
private fun InfoTab(
    notebook: Notebook,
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
                InfoRow("Bahasa", humanLanguage(notebook.language))
                InfoRow("Jenis", humanKernelType(notebook.kernelType))
                InfoRow("Versi", "v${notebook.version}")
                InfoRow("Vote", formatCount(notebook.votes))
                InfoRow("Terakhir dijalankan", formatDate(notebook.lastRun))
                InfoRow("Mesin", machine)
                InfoRow("Internet", if (notebook.internet) "Aktif" else "Nonaktif")
                notebook.dockerImage?.takeIf { it.isNotBlank() }?.let { InfoRow("Docker image", it) }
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
                text = "Isi notebook diambil dari Kaggle API /api/v1/kernels/pull lalu dirender di perangkat. Editor interaktif memuat halaman kaggle.com/code/<owner>/<slug> di dalam aplikasi (WebView) sehingga kamu bisa login, start session, run code, dan membuka console seperti di browser.",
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
            modifier = Modifier.width(132.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
}
