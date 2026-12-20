package dev.kaggle.rocky.ui.notebook

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.CodeOff
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import dev.kaggle.rocky.model.TocEntry
import dev.kaggle.rocky.ui.code.CodeBlock
import dev.kaggle.rocky.ui.components.Badge
import dev.kaggle.rocky.ui.components.ErrorState
import dev.kaggle.rocky.ui.markdown.MarkdownView
import dev.kaggle.rocky.util.formatCount
import dev.kaggle.rocky.util.humanKernelType
import dev.kaggle.rocky.util.humanLanguage
import dev.kaggle.rocky.util.openUrl
import dev.kaggle.rocky.util.relativeTime
import dev.kaggle.rocky.util.shareUrl
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotebookScreen(
    owner: String,
    slug: String,
    onBack: () -> Unit,
    onOpenEditor: () -> Unit,
    onOpenNotebook: (owner: String, slug: String) -> Unit = { _, _ -> },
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
                    onOpenWeb = { url -> openUrl(context, url) },
                    onOpenEditor = onOpenEditor,
                    onOpenNotebook = onOpenNotebook,
                    onDownload = vm::downloadOutput,
                    onRefreshLogs = vm::refreshLogs,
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
    onOpenWeb: (String) -> Unit,
    onOpenEditor: () -> Unit,
    onOpenNotebook: (owner: String, slug: String) -> Unit,
    onDownload: (KernelFileDto) -> Unit,
    onRefreshLogs: () -> Unit,
) {
    var tab by rememberSaveable(notebook.ref) { mutableStateOf(0) }

    val tabs = listOf(
        "Notebook",
        if (notebook.totalInputSources > 0) "Input (${notebook.totalInputSources})" else "Input",
        if (state.outputFiles.isNotEmpty()) "Output (${state.outputFiles.size})" else "Output",
        "Logs",
        "Comments",
        "Settings",
    )

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Badge(humanLanguage(notebook.language))
            Badge(
                text = humanKernelType(notebook.kernelType),
                tint = MaterialTheme.colorScheme.secondary,
            )
            if (notebook.isPrivate) Badge("Privat", tint = MaterialTheme.colorScheme.error)
            if (notebook.gpu) Badge("GPU", tint = MaterialTheme.colorScheme.tertiary)
            if (notebook.tpu) Badge("TPU", tint = MaterialTheme.colorScheme.tertiary)
            if (notebook.internet) Badge("Internet", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            state.status?.status?.takeIf { it.isNotBlank() }?.let { raw ->
                Badge(humanStatus(raw), tint = statusColor(raw))
            }
            Text(
                text = "v${notebook.version}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp),
            )
        }

        // Mirrors Kaggle's scrollable mobile tab bar (Notebook / Input / Output / Logs / Comments / Settings)
        ScrollableTabRow(
            selectedTabIndex = tab,
            edgePadding = 12.dp,
            containerColor = MaterialTheme.colorScheme.background,
        ) {
            tabs.forEachIndexed { index, title ->
                Tab(
                    selected = tab == index,
                    onClick = { tab = index },
                    text = { Text(title, maxLines = 1) },
                )
            }
        }

        when (tab) {
            0 -> NotebookTab(notebook, state, onOpenEditor, { onOpenWeb(notebook.webUrl) })
            1 -> InputTab(notebook, onOpenNotebook, onOpenWeb)
            2 -> OutputTab(state, onDownload, onOpenEditor)
            3 -> LogsTab(state.status, state.runLog, state.logsLoading, onRefreshLogs)
            4 -> CommentsTab(notebook)
            else -> SettingsTab(notebook, state.status, onOpenEditor, { onOpenWeb(notebook.webUrl) })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NotebookTab(
    notebook: Notebook,
    state: NotebookUiState,
    onOpenEditor: () -> Unit,
    onOpenWeb: () -> Unit,
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var hideAllCode by rememberSaveable(notebook.ref) { mutableStateOf(false) }
    var hideAllOutputs by rememberSaveable(notebook.ref) { mutableStateOf(false) }
    var showToc by remember { mutableStateOf(false) }

    val cellStartOffset = (if (state.offlineCopy) 1 else 0) + 2

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (state.offlineCopy) {
            item(key = "offline") { OfflineBanner() }
        }
        item(key = "header") { NotebookHeader(notebook) }
        item(key = "controls") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (state.toc.isNotEmpty()) {
                        FilterChip(
                            selected = showToc,
                            onClick = { showToc = true },
                            label = { Text("Daftar Isi (${state.toc.size})") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.List,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                        )
                    }
                    FilterChip(
                        selected = !hideAllCode,
                        onClick = { hideAllCode = !hideAllCode },
                        label = { Text(if (hideAllCode) "Tampilkan Kode" else "Kode") },
                        leadingIcon = {
                            Icon(
                                imageVector = if (hideAllCode) Icons.Outlined.CodeOff else Icons.Outlined.Code,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                            selectedLabelColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                    FilterChip(
                        selected = !hideAllOutputs,
                        onClick = { hideAllOutputs = !hideAllOutputs },
                        label = { Text(if (hideAllOutputs) "Tampilkan Output" else "Output") },
                        leadingIcon = {
                            Icon(
                                imageVector = if (hideAllOutputs) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f),
                            selectedLabelColor = MaterialTheme.colorScheme.secondary,
                        ),
                    )
                }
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
                    Text("Jalankan / edit di editor interaktif")
                }
            }
        }

        // Mirrors Kaggle's `#notebook-container > [role="section"] > .cell`
        itemsIndexed(
            items = notebook.cells,
            key = { index, _ -> "cell-$index" },
        ) { _, cell ->
            when (cell.kind) {
                CellKind.Markdown -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    MarkdownView(
                        markdown = cell.source,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                CellKind.Code -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .border(
                            1.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                            RoundedCornerShape(14.dp),
                        )
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CodeBlock(
                        code = cell.source,
                        language = notebook.language,
                        executionCount = cell.executionCount,
                        hiddenGlobally = hideAllCode,
                    )
                    if (!hideAllOutputs && cell.outputs.isNotEmpty()) {
                        CellOutputs(
                            outputs = cell.outputs,
                            executionCount = cell.executionCount,
                            onOpenWeb = onOpenEditor,
                        )
                    }
                }

                CellKind.Raw -> Text(
                    text = cell.source,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(10.dp),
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

    if (showToc) {
        ModalBottomSheet(
            onDismissRequest = { showToc = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            TocSheetContent(
                entries = state.toc,
                onSelect = { entry ->
                    showToc = false
                    scope.launch {
                        listState.animateScrollToItem(cellStartOffset + entry.cellIndex)
                    }
                },
            )
        }
    }
}

@Composable
private fun TocSheetContent(
    entries: List<TocEntry>,
    onSelect: (TocEntry) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "Daftar Isi",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items(entries) { entry ->
                val indent = ((entry.level - 1).coerceIn(0, 4) * 14).dp
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onSelect(entry) }
                        .padding(start = 8.dp + indent, end = 8.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = entry.title,
                        style = if (entry.level <= 2) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                        fontWeight = if (entry.level == 1) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (entry.level <= 2) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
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
            text = "${notebook.cells.size} sel (${notebook.codeCellCount} kode · ${notebook.markdownCellCount} markdown · ${notebook.totalOutputCount} output) · dijalankan ${relativeTime(notebook.lastRun)}",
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
