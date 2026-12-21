package dev.kaggle.rocky.ui.editor

import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PlaylistPlay
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material.icons.outlined.Subject
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.kaggle.rocky.Graph
import dev.kaggle.rocky.data.ConsoleEntry
import dev.kaggle.rocky.data.ConsoleEntryKind
import dev.kaggle.rocky.data.KaggleResponses
import dev.kaggle.rocky.data.KernelConnectionState
import dev.kaggle.rocky.model.CellKind
import dev.kaggle.rocky.model.EditableCell
import dev.kaggle.rocky.ui.components.Badge
import dev.kaggle.rocky.ui.components.EmptyState
import dev.kaggle.rocky.ui.components.ErrorState
import dev.kaggle.rocky.ui.components.SectionLabel
import dev.kaggle.rocky.ui.markdown.MarkdownView
import dev.kaggle.rocky.ui.notebook.CellOutputs
import dev.kaggle.rocky.util.formatDate
import dev.kaggle.rocky.util.openUrl
import dev.kaggle.rocky.util.relativeTime

/**
 * 100% native Jetpack Compose interactive notebook editor & live console.
 *
 * All UI (cells, Run buttons, live outputs, console REPL, session controls, GPU/TPU quota,
 * and version history) is rendered natively in Compose. Code execution connects directly
 * over OkHttp REST + WebSocket (`JupyterClient`) to Kaggle's Jupyter Server proxy, while
 * an invisible `0dp x 0dp` `KaggleSessionBridge` runs silently in the background to satisfy
 * Kaggle's browser-origin `recaptchaV3Token` requirement for `CreateKernelSession`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotebookEditorScreen(
    owner: String,
    slug: String,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val vm: NotebookEditorViewModel = viewModel(
        key = "editor-$owner/$slug",
        factory = NotebookEditorViewModel.Factory(
            api = Graph.container.api,
            credentials = Graph.container.credentials,
            httpClient = Graph.container.httpClient,
            owner = owner,
            slug = slug,
        ),
    )
    val state by vm.state.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val editUrl = remember(owner, slug) { "https://www.kaggle.com/code/$owner/$slug/edit" }

    val sessionBridge = remember(context, owner, slug) {
        KaggleSessionBridge(
            context = context,
            owner = owner,
            slug = slug,
            onLog = vm::onBridgeLog,
            onSessionStatus = vm::onBridgeSessionStatus,
            onSessionId = vm::onBridgeSessionId,
            onProxyUrl = vm::onBridgeProxyUrl,
            onReady = vm::onBridgeReady,
        )
    }

    DisposableEffect(sessionBridge) {
        vm.attachBridgeActions(
            object : NotebookEditorViewModel.BridgeActions {
                override fun startSession() = sessionBridge.triggerStartSession()
                override fun stopSession() = sessionBridge.triggerStopSession()
                override fun restartSession() = sessionBridge.triggerRestartSession()
                override fun interrupt() = sessionBridge.triggerInterrupt()
            },
        )
        onDispose {
            vm.attachBridgeActions(null)
            sessionBridge.destroy()
        }
    }

    LaunchedEffect(state.cookieHeader) {
        if (state.cookieHeader.isNotBlank()) {
            sessionBridge.startLoading(state.cookieHeader)
        }
    }

    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.clearMessage()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = state.metadata?.title?.takeIf { it.isNotBlank() } ?: "$owner/$slug",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val subtitle = buildString {
                            append(formatKernelState(state.kernelState))
                            val seq = state.draft?.sequence ?: 0L
                            if (seq > 0L) append(" • seq #$seq")
                            if (state.dirty) append(" • belum disimpan")
                        }
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.dirty) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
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
                    IconButton(
                        onClick = { vm.saveDraft() },
                        enabled = !state.loading && !state.saving && state.draft != null,
                    ) {
                        if (state.saving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.Save,
                                contentDescription = "Simpan draft",
                                tint = if (state.dirty) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                    IconButton(onClick = { vm.load() }, enabled = !state.loading) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = "Muat ulang",
                        )
                    }
                    IconButton(onClick = { openUrl(context, editUrl) }) {
                        Icon(
                            imageVector = Icons.Outlined.OpenInBrowser,
                            contentDescription = "Buka di browser eksternal",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding(),
        ) {
            // Invisible 0dp headless bridge for Kaggle session lifecycle (reCAPTCHA v3 origin)
            AndroidView(
                factory = { sessionBridge.view },
                modifier = Modifier.size(0.dp),
            )

            Column(modifier = Modifier.fillMaxSize()) {
                if (state.loading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator()
                            Text(
                                text = "Memuat draft, sesi, kuota & versi…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    return@Column
                }

                if (state.error != null && state.cells.isEmpty()) {
                    ErrorState(
                        message = state.error.orEmpty(),
                        onRetry = { vm.load() },
                        modifier = Modifier.fillMaxSize(),
                    )
                    return@Column
                }

                val tabs = listOf(
                    "Editor",
                    "Console (${state.consoleEntries.size})",
                    "Sesi",
                    "Versi (${state.versions.size})",
                )
                TabRow(selectedTabIndex = state.selectedTab) {
                    tabs.forEachIndexed { idx, label ->
                        Tab(
                            selected = state.selectedTab == idx,
                            onClick = { vm.selectTab(idx) },
                            text = {
                                Text(
                                    text = label,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                }

                SessionControlBar(
                    kernelState = state.kernelState,
                    onStart = vm::startSession,
                    onStop = vm::stopSession,
                    onRunAll = vm::runAllCells,
                    onInterrupt = vm::interruptKernel,
                    onRestart = vm::restartKernel,
                )

                when (state.selectedTab) {
                    0 -> EditorCellsTab(
                        cells = state.cells,
                        runningCellIds = state.runningCellIds,
                        previewCellIds = state.previewCellIds,
                        language = state.draft?.language ?: "python",
                        isScript = state.document?.isScript == true,
                        onRunCell = vm::runCell,
                        onUpdateSource = vm::updateCellSource,
                        onAddCell = vm::addCell,
                        onDeleteCell = vm::deleteCell,
                        onMoveCell = vm::moveCell,
                        onToggleKind = vm::toggleCellKind,
                        onTogglePreview = vm::togglePreview,
                        onOpenExternal = { openUrl(context, editUrl) },
                    )

                    1 -> ConsoleTab(
                        entries = state.consoleEntries,
                        input = state.consoleInput,
                        kernelState = state.kernelState,
                        onInputChange = vm::updateConsoleInput,
                        onRunCommand = { vm.runConsoleCommand() },
                        onClear = vm::clearConsole,
                    )

                    2 -> SessionQuotaTab(
                        state = state,
                        onStartSession = vm::startSession,
                        onRefresh = vm::refreshSession,
                        onStopSession = vm::stopSession,
                        onSelectAccelerator = vm::setAccelerator,
                        onToggleInternet = vm::setInternetEnabled,
                        onSaveDraft = vm::saveDraft,
                    )

                    else -> VersionsTab(
                        versions = state.versions,
                        onRefresh = vm::refreshSession,
                    )
                }
            }
        }
    }
}

@Composable
private fun SessionControlBar(
    kernelState: KernelConnectionState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRunAll: () -> Unit,
    onInterrupt: () -> Unit,
    onRestart: () -> Unit,
) {
    val active = kernelState == KernelConnectionState.Idle || kernelState == KernelConnectionState.Busy
    val busy = kernelState == KernelConnectionState.Busy ||
        kernelState == KernelConnectionState.Starting ||
        kernelState == KernelConnectionState.Connecting ||
        kernelState == KernelConnectionState.Stopping
    val chipTint = when (kernelState) {
        KernelConnectionState.Idle -> MaterialTheme.colorScheme.primary
        KernelConnectionState.Busy -> MaterialTheme.colorScheme.tertiary
        KernelConnectionState.Starting, KernelConnectionState.Connecting -> MaterialTheme.colorScheme.secondary
        KernelConnectionState.Error -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.outline
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Badge(text = formatKernelState(kernelState), tint = chipTint)
            if (!active) {
                FilledTonalButton(
                    onClick = onStart,
                    enabled = kernelState != KernelConnectionState.Starting &&
                        kernelState != KernelConnectionState.Connecting,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier = Modifier.height(32.dp),
                ) {
                    if (busy) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(4.dp))
                    Text("Start", fontSize = 12.sp)
                }
            } else {
                FilledTonalButton(
                    onClick = onRunAll,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier = Modifier.height(32.dp),
                ) {
                    Icon(Icons.Outlined.PlaylistPlay, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Run All", fontSize = 12.sp)
                }
                IconButton(onClick = onInterrupt, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Outlined.PauseCircle, contentDescription = "Interrupt", modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onRestart, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Outlined.RestartAlt, contentDescription = "Restart kernel", modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onStop, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Outlined.StopCircle,
                        contentDescription = "Stop session",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun EditorCellsTab(
    cells: List<EditableCell>,
    runningCellIds: Set<String>,
    previewCellIds: Set<String>,
    language: String,
    isScript: Boolean,
    onRunCell: (String) -> Unit,
    onUpdateSource: (String, String) -> Unit,
    onAddCell: (CellKind, String?) -> Unit,
    onDeleteCell: (String) -> Unit,
    onMoveCell: (String, Int) -> Unit,
    onToggleKind: (String) -> Unit,
    onTogglePreview: (String) -> Unit,
    onOpenExternal: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        itemsIndexed(cells, key = { _, cell -> cell.id }) { index, cell ->
            EditableCellCard(
                index = index,
                total = cells.size,
                cell = cell,
                isRunning = cell.id in runningCellIds,
                language = language,
                isScript = isScript,
                previewing = cell.id in previewCellIds,
                onRun = { onRunCell(cell.id) },
                onUpdateSource = { onUpdateSource(cell.id, it) },
                onMoveUp = { onMoveCell(cell.id, -1) },
                onMoveDown = { onMoveCell(cell.id, 1) },
                onToggleKind = { onToggleKind(cell.id) },
                onTogglePreview = { onTogglePreview(cell.id) },
                onDelete = { onDeleteCell(cell.id) },
                onAddCodeAfter = { onAddCell(CellKind.Code, cell.id) },
                onOpenExternal = onOpenExternal,
            )
        }

        if (!isScript) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FilledTonalButton(
                        onClick = { onAddCell(CellKind.Code, null) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Sel Kode")
                    }
                    OutlinedButton(
                        onClick = { onAddCell(CellKind.Markdown, null) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.Subject, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Markdown")
                    }
                }
            }
        }
    }
}

@Composable
private fun EditableCellCard(
    index: Int,
    total: Int,
    cell: EditableCell,
    isRunning: Boolean,
    language: String,
    isScript: Boolean,
    previewing: Boolean,
    onRun: () -> Unit,
    onUpdateSource: (String) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onToggleKind: () -> Unit,
    onTogglePreview: () -> Unit,
    onDelete: () -> Unit,
    onAddCodeAfter: () -> Unit,
    onOpenExternal: () -> Unit,
) {
    val label = when (cell.kind) {
        CellKind.Code -> {
            val exec = if (isRunning) "[*]" else cell.executionCount?.let { "[$it]" } ?: "[ ]"
            "In $exec • ${language.uppercase()}"
        }
        CellKind.Markdown -> "MARKDOWN"
        CellKind.Raw -> "RAW"
    }
    val tint = when (cell.kind) {
        CellKind.Code -> MaterialTheme.colorScheme.primary
        CellKind.Markdown -> MaterialTheme.colorScheme.secondary
        CellKind.Raw -> MaterialTheme.colorScheme.outline
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = if (isRunning) 1.5.dp else 1.dp,
            color = if (isRunning) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
            },
        ),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Badge(text = "#${index + 1} • $label", tint = tint)
                Spacer(Modifier.weight(1f))
                if (cell.kind == CellKind.Code) {
                    IconButton(
                        onClick = onRun,
                        enabled = !isRunning,
                        modifier = Modifier.size(32.dp),
                    ) {
                        if (isRunning) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.PlayArrow,
                                contentDescription = "Jalankan sel",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
                if (cell.kind == CellKind.Markdown) {
                    IconButton(onClick = onTogglePreview, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = if (previewing) Icons.Outlined.Edit else Icons.Outlined.Visibility,
                            contentDescription = if (previewing) "Edit markdown" else "Pratinjau markdown",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                if (!isScript) {
                    IconButton(onClick = onToggleKind, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Outlined.SwapHoriz,
                            contentDescription = "Ubah tipe sel",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(onClick = onMoveUp, enabled = index > 0, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Outlined.ArrowUpward,
                            contentDescription = "Geser ke atas",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(onClick = onMoveDown, enabled = index < total - 1, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Outlined.ArrowDownward,
                            contentDescription = "Geser ke bawah",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(onClick = onAddCodeAfter, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Outlined.Code,
                            contentDescription = "Tambah sel kode di bawah",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(onClick = onDelete, enabled = total > 1, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "Hapus sel",
                            modifier = Modifier.size(18.dp),
                            tint = if (total > 1) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                        )
                    }
                }
            }

            if (cell.kind == CellKind.Markdown && previewing) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(10.dp))
                        .padding(12.dp),
                ) {
                    if (cell.source.isBlank()) {
                        Text(
                            text = "(Sel markdown kosong — ketuk ikon pensil untuk menulis)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        MarkdownView(markdown = cell.source)
                    }
                }
            } else {
                val hScroll = rememberScrollState()
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(10.dp))
                        .padding(12.dp),
                ) {
                    if (cell.source.isEmpty()) {
                        Text(
                            text = if (cell.kind == CellKind.Markdown) "Tulis catatan markdown…" else "Tulis kode di sini…",
                            style = TextStyle(
                                fontFamily = if (cell.kind == CellKind.Code) FontFamily.Monospace else FontFamily.Default,
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            ),
                        )
                    }
                    BasicTextField(
                        value = cell.source,
                        onValueChange = onUpdateSource,
                        textStyle = TextStyle(
                            fontFamily = if (cell.kind == CellKind.Code) FontFamily.Monospace else FontFamily.Default,
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (cell.kind == CellKind.Code) Modifier.horizontalScroll(hScroll)
                                else Modifier
                            ),
                    )
                }
            }

            if (cell.outputs.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                CellOutputs(
                    outputs = cell.outputs,
                    onOpenWeb = onOpenExternal,
                    executionCount = cell.executionCount,
                )
            }
        }
    }
}

@Composable
private fun ConsoleTab(
    entries: List<ConsoleEntry>,
    input: String,
    kernelState: KernelConnectionState,
    onInputChange: (String) -> Unit,
    onRunCommand: () -> Unit,
    onClear: () -> Unit,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(entries.size) {
        if (entries.isNotEmpty()) {
            listState.animateScrollToItem(entries.lastIndex)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Console Interaktif (${entries.size})",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onClear, enabled = entries.isNotEmpty()) {
                Text("Bersihkan")
            }
        }
        HorizontalDivider()

        if (entries.isEmpty()) {
            EmptyState(
                icon = Icons.Outlined.Terminal,
                title = "Console kosong",
                subtitle = "Mulai sesi lalu jalankan sel atau ketik perintah Python di bawah.",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(entries, key = { it.id }) { entry ->
                    ConsoleEntryRow(entry)
                }
            }
        }

        HorizontalDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = onInputChange,
                placeholder = { Text(">>> print('halo')", fontFamily = FontFamily.Monospace) },
                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                singleLine = false,
                maxLines = 4,
                modifier = Modifier.weight(1f),
            )
            FilledIconButton(
                onClick = onRunCommand,
                enabled = input.isNotBlank() && kernelState != KernelConnectionState.Starting,
            ) {
                Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = "Jalankan perintah")
            }
        }
    }
}

@Composable
private fun ConsoleEntryRow(entry: ConsoleEntry) {
    val (tag, tint) = when (entry.kind) {
        ConsoleEntryKind.System -> "SYS" to MaterialTheme.colorScheme.secondary
        ConsoleEntryKind.Input -> "IN" to MaterialTheme.colorScheme.primary
        ConsoleEntryKind.Stdout -> "OUT" to MaterialTheme.colorScheme.onSurface
        ConsoleEntryKind.Stderr -> "ERR" to MaterialTheme.colorScheme.error
        ConsoleEntryKind.Result -> "RES" to MaterialTheme.colorScheme.tertiary
        ConsoleEntryKind.Error -> "EXC" to MaterialTheme.colorScheme.error
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Badge(text = tag, tint = tint)
                Text(
                    text = entry.timestamp,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = entry.text,
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = if (entry.kind == ConsoleEntryKind.Error || entry.kind == ConsoleEntryKind.Stderr) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                ),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SessionQuotaTab(
    state: EditorUiState,
    onStartSession: () -> Unit,
    onRefresh: () -> Unit,
    onStopSession: () -> Unit,
    onSelectAccelerator: (EditorAccelerator) -> Unit,
    onToggleInternet: (Boolean) -> Unit,
    onSaveDraft: () -> Unit,
) {
    val draft = state.draft
    val meta = state.metadata

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            SectionLabel("Status Sesi Kaggle")
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = formatKernelState(state.kernelState),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Badge(
                            text = if (meta?.isPrivate == true) "Privat" else "Publik",
                            tint = if (meta?.isPrivate == true) {
                                MaterialTheme.colorScheme.tertiary
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                        )
                    }
                    InfoRow("Session ID", draft?.sessionId?.takeIf { it > 0L }?.toString() ?: "—")
                    InfoRow("Kernel ID", meta?.id?.takeIf { it > 0L }?.toString() ?: "—")
                    InfoRow("Jupyter Kernel", state.jupyterKernelId?.take(12) ?: "Belum terhubung")
                    InfoRow("Proxy Status", if (state.proxyUrl != null) "Tersedia" else "Menunggu Start")
                    InfoRow("Draft Sequence", draft?.sequence?.toString() ?: "—")
                    InfoRow("Bahasa / Tipe", "${draft?.language ?: "—"} / ${draft?.kernelType ?: "—"}")
                    InfoRow("Timeout Sesi", draft?.sessionTimeoutSeconds?.takeIf { it > 0 }?.let { "${it / 60} menit" } ?: "—")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onStartSession, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Start")
                        }
                        OutlinedButton(onClick = onRefresh, enabled = !state.refreshing, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Refresh")
                        }
                        OutlinedButton(
                            onClick = onStopSession,
                            enabled = !state.cancellingSession,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Outlined.StopCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Stop")
                        }
                    }
                }
            }
        }

        item {
            SectionLabel("Konfigurasi Runtime (Background Sync)")
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Akselerator", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EditorAccelerator.entries.forEach { accel ->
                            FilterChip(
                                selected = state.accelerator == accel,
                                onClick = { onSelectAccelerator(accel) },
                                label = { Text(accel.label) },
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Akses Internet", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "Diperlukan untuk pip install atau mengunduh data eksternal",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.isInternetEnabled,
                            onCheckedChange = onToggleInternet,
                        )
                    }
                    FilledTonalButton(
                        onClick = onSaveDraft,
                        enabled = !state.saving,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Outlined.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (state.saving) "Menyimpan…" else "Simpan Perubahan ke Draft Kaggle")
                    }
                }
            }
        }

        state.quota?.let { quota ->
            item {
                SectionLabel("Kuota Akselerator Mingguan")
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        QuotaBar(label = "GPU", bucket = quota.gpuQuota)
                        QuotaBar(label = "TPU", bucket = quota.tpuQuota)
                        quota.quotaRefreshTime?.let {
                            Text(
                                text = "Reset kuota: ${formatDate(it)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VersionsTab(
    versions: List<KaggleResponses.KernelVersionItem>,
    onRefresh: () -> Unit,
) {
    if (versions.isEmpty()) {
        EmptyState(
            icon = Icons.Outlined.Code,
            title = "Belum ada versi tersimpan",
            subtitle = "Versi notebook akan muncul setelah Anda menyimpan & menjalankan versi di Kaggle.",
            action = {
                OutlinedButton(onClick = onRefresh) {
                    Text("Muat ulang")
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        itemsIndexed(versions) { _, ver ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "v${ver.versionNumber}" + (ver.versionName.takeIf { it.isNotBlank() }?.let { " • $it" } ?: ""),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (ver.status.isNotBlank()) {
                            Badge(text = ver.status.uppercase())
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (ver.versionType.isNotBlank()) {
                            Text(
                                text = ver.versionType,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        ver.runTimeSeconds?.let { sec ->
                            Text(
                                text = "${"%.1f".format(sec)}s",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (ver.linesTotal > 0) {
                            Text(
                                text = "${ver.linesTotal} baris (+${ver.linesInserted})",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    ver.dateEvaluated?.let {
                        Text(
                            text = relativeTime(it),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuotaBar(label: String, bucket: KaggleResponses.QuotaBucket) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = "${formatSeconds(bucket.usedSeconds)} / ${formatSeconds(bucket.totalSeconds)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LinearProgressIndicator(
            progress = { bucket.fraction },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
        )
    }
}

private fun formatKernelState(state: KernelConnectionState): String = when (state) {
    KernelConnectionState.Stopped -> "Berhenti"
    KernelConnectionState.Starting -> "Memulai VM…"
    KernelConnectionState.Connecting -> "Menghubungkan…"
    KernelConnectionState.Idle -> "Terhubung • Idle"
    KernelConnectionState.Busy -> "Menjalankan…"
    KernelConnectionState.Stopping -> "Menghentikan…"
    KernelConnectionState.Error -> "Koneksi Error"
}

private fun formatSeconds(seconds: Long): String {
    if (seconds <= 0L) return "0j 0m"
    val hours = seconds / 3600L
    val mins = (seconds % 3600L) / 60L
    return "${hours}j ${mins}m"
}

/** Clears any leftover Kaggle web login cookies when logging out. */
fun clearKaggleWebSession() {
    CookieManager.getInstance().apply {
        removeAllCookies(null)
        flush()
    }
    WebStorage.getInstance().deleteAllData()
}
