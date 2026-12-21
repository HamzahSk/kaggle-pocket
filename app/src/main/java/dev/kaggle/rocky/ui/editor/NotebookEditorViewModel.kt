package dev.kaggle.rocky.ui.editor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.kaggle.rocky.data.ConsoleEntry
import dev.kaggle.rocky.data.ConsoleEntryKind
import dev.kaggle.rocky.data.CredentialStore
import dev.kaggle.rocky.data.Credentials
import dev.kaggle.rocky.data.JupyterClient
import dev.kaggle.rocky.data.JupyterExecutionEvent
import dev.kaggle.rocky.data.JupyterMessageParser
import dev.kaggle.rocky.data.KaggleApi
import dev.kaggle.rocky.data.KaggleResponses
import dev.kaggle.rocky.data.KernelConnectionState
import dev.kaggle.rocky.data.KernelMetadataDto
import dev.kaggle.rocky.model.CellKind
import dev.kaggle.rocky.model.CellOutput
import dev.kaggle.rocky.model.EditableCell
import dev.kaggle.rocky.model.EditableNotebookCodec
import dev.kaggle.rocky.model.EditableNotebookDocument
import dev.kaggle.rocky.util.userMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient

enum class EditorAccelerator(val label: String, val apiValue: String, val isGpu: Boolean) {
    None("CPU (None)", "ACCELERATOR_TYPE_NONE", false),
    GpuT4("GPU T4 x2", "ACCELERATOR_TYPE_NVIDIA_TESLA_T4_X2", true),
    GpuP100("GPU P100", "ACCELERATOR_TYPE_NVIDIA_TESLA_P100", true),
    TpuV3("TPU v3-8", "ACCELERATOR_TYPE_TPU_V3_8", false),
    ;

    companion object {
        fun fromApi(raw: String): EditorAccelerator =
            entries.firstOrNull { it.apiValue.equals(raw, ignoreCase = true) }
                ?: when {
                    raw.contains("P100", ignoreCase = true) -> GpuP100
                    raw.contains("GPU", ignoreCase = true) || raw.contains("T4", ignoreCase = true) -> GpuT4
                    raw.contains("TPU", ignoreCase = true) -> TpuV3
                    else -> None
                }
    }
}

data class EditorUiState(
    val loading: Boolean = true,
    val saving: Boolean = false,
    val refreshing: Boolean = false,
    val cancellingSession: Boolean = false,
    val error: String? = null,
    val message: String? = null,
    val metadata: KernelMetadataDto? = null,
    val draft: KaggleResponses.WebSessionDraft? = null,
    val document: EditableNotebookDocument? = null,
    val cells: List<EditableCell> = emptyList(),
    val previewCellIds: Set<String> = emptySet(),
    val accelerator: EditorAccelerator = EditorAccelerator.None,
    val isInternetEnabled: Boolean = false,
    val quota: KaggleResponses.AcceleratorQuotaInfo? = null,
    val versions: List<KaggleResponses.KernelVersionItem> = emptyList(),
    val lastRunStatus: String = "",
    val dirty: Boolean = false,
    val selectedTab: Int = 0,
    val lastSavedTimeLabel: String? = null,
    val kernelState: KernelConnectionState = KernelConnectionState.Stopped,
    val bridgeReady: Boolean = false,
    val proxyUrl: String? = null,
    val jupyterKernelId: String? = null,
    val runningCellIds: Set<String> = emptySet(),
    val consoleEntries: List<ConsoleEntry> = emptyList(),
    val consoleInput: String = "",
    val cookieHeader: String = "",
)

class NotebookEditorViewModel(
    private val api: KaggleApi,
    private val credentials: CredentialStore,
    httpClient: OkHttpClient,
    private val owner: String,
    private val slug: String,
) : ViewModel() {

    private val jupyter = JupyterClient(httpClient)
    private var keepaliveJob: Job? = null
    private var bridgeActions: BridgeActions? = null
    private val failedProxyUrls = mutableSetOf<String>()

    private val _state = MutableStateFlow(EditorUiState())
    val state: StateFlow<EditorUiState> = _state.asStateFlow()

    interface BridgeActions {
        fun startSession()
        fun stopSession()
        fun restartSession()
        fun interrupt()
    }

    init {
        viewModelScope.launch {
            jupyter.connectionState.collect { connState ->
                _state.update { s ->
                    val merged = when {
                        s.kernelState == KernelConnectionState.Starting && connState == KernelConnectionState.Stopped ->
                            KernelConnectionState.Starting
                        else -> connState
                    }
                    s.copy(kernelState = merged)
                }
            }
        }
        jupyter.setGlobalEventListener { ev ->
            if (ev is JupyterExecutionEvent.Stream && ev.parentMsgId == null) {
                appendConsole(
                    if (ev.name == "stderr") ConsoleEntryKind.Stderr else ConsoleEntryKind.Stdout,
                    ev.text,
                )
            }
        }
        load()
    }

    fun attachBridgeActions(actions: BridgeActions?) {
        bridgeActions = actions
    }

    fun onBridgeReady() {
        _state.update { it.copy(bridgeReady = true) }
    }

    fun onBridgeLog(msg: String) {
        if (msg.isNotBlank()) appendConsole(ConsoleEntryKind.System, msg)
    }

    fun onBridgeSessionId(sessionId: Long) {
        _state.update { s -> s.copy(draft = s.draft?.copy(sessionId = sessionId)) }
    }

    fun onBridgeSessionStatus(status: String) {
        _state.update { s ->
            val mapped = when (status.uppercase()) {
                "STARTING", "QUEUED" -> KernelConnectionState.Starting
                "CANCEL_ACKNOWLEDGED", "STOPPED" -> {
                    if (s.kernelState == KernelConnectionState.Idle || s.kernelState == KernelConnectionState.Busy) {
                        s.kernelState
                    } else {
                        KernelConnectionState.Stopped
                    }
                }
                else -> s.kernelState
            }
            s.copy(
                draft = s.draft?.copy(sessionStatus = status),
                kernelState = mapped,
            )
        }
    }

    fun onBridgeProxyUrl(url: String) {
        if (!JupyterMessageParser.isLiveProxyUrl(url)) return
        val currentUrl = _state.value.proxyUrl
        if (currentUrl == url && jupyter.isConnected) return
        if (url in failedProxyUrls) return
        _state.update { it.copy(proxyUrl = url) }
        connectJupyter(url)
    }

    private fun connectJupyter(proxyUrl: String) {
        val cookieHeader = _state.value.cookieHeader.ifBlank { null }
        val kernelName = if (_state.value.draft?.language.equals("r", ignoreCase = true)) "ir" else "python3"
        viewModelScope.launch {
            appendConsole(ConsoleEntryKind.System, "Menghubungkan ke kernel Jupyter ($kernelName)…")
            val result = jupyter.connect(proxyUrl, cookieHeader, kernelName)
            result.onSuccess { kid ->
                failedProxyUrls.remove(proxyUrl)
                _state.update {
                    it.copy(
                        jupyterKernelId = kid,
                        kernelState = KernelConnectionState.Idle,
                    )
                }
                appendConsole(ConsoleEntryKind.System, "Terhubung ke kernel Jupyter (id: ${kid.take(8)}…)")
                startKeepaliveLoop()
            }.onFailure { err ->
                failedProxyUrls.add(proxyUrl)
                _state.update { it.copy(kernelState = KernelConnectionState.Error) }
                appendConsole(
                    ConsoleEntryKind.Error,
                    "Koneksi Jupyter WebSocket gagal: ${err.userMessage()}",
                )
            }
        }
    }

    private fun startKeepaliveLoop() {
        keepaliveJob?.cancel()
        keepaliveJob = viewModelScope.launch {
            while (isActive && jupyter.isConnected) {
                delay(5 * 60_000L)
                val sid = _state.value.draft?.sessionId ?: 0L
                if (sid > 0L) {
                    runCatching { api.sendSessionKeepalive(sid) }
                }
            }
        }
    }

    fun selectTab(index: Int) {
        _state.update { it.copy(selectedTab = index) }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null) }
    }

    fun updateConsoleInput(value: String) {
        _state.update { it.copy(consoleInput = value) }
    }

    fun clearConsole() {
        _state.update { it.copy(consoleEntries = emptyList()) }
    }

    fun load() {
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            try {
                val cookieHeader = (credentials.current() as? Credentials.Cookie)?.cookieHeader.orEmpty()
                val bundle = api.loadEditorSession(owner, slug)
                val doc = EditableNotebookCodec.parse(
                    rawSource = bundle.rawSource,
                    language = bundle.draft.language,
                    kernelType = bundle.draft.kernelType,
                )
                _state.update {
                    it.copy(
                        loading = false,
                        error = null,
                        cookieHeader = cookieHeader,
                        metadata = bundle.metadata,
                        draft = bundle.draft,
                        document = doc,
                        cells = doc.cells,
                        previewCellIds = doc.cells
                            .filter { c -> c.kind == CellKind.Markdown }
                            .map { c -> c.id }
                            .toSet(),
                        accelerator = EditorAccelerator.fromApi(bundle.draft.accelerator),
                        isInternetEnabled = bundle.draft.isInternetEnabled,
                        quota = bundle.quota,
                        versions = bundle.versions,
                        lastRunStatus = bundle.viewModelStatus,
                        dirty = false,
                    )
                }
                appendConsole(
                    ConsoleEntryKind.System,
                    "Notebook dimuat (${doc.cells.size} sel). Siap menjalankan sesi.",
                )
            } catch (e: Throwable) {
                _state.update {
                    it.copy(
                        loading = false,
                        error = e.userMessage(),
                    )
                }
            }
        }
    }

    fun startSession() {
        failedProxyUrls.clear()
        val proxy = _state.value.proxyUrl
        if (proxy != null && JupyterMessageParser.isLiveProxyUrl(proxy) && !jupyter.isConnected) {
            connectJupyter(proxy)
            return
        }
        _state.update {
            it.copy(
                kernelState = KernelConnectionState.Starting,
                message = "Memulai sesi Kaggle di background…",
            )
        }
        appendConsole(ConsoleEntryKind.System, "Meminta Kaggle untuk memulai sesi komputasi…")
        bridgeActions?.startSession()
    }

    fun interruptKernel() {
        viewModelScope.launch {
            appendConsole(ConsoleEntryKind.System, "Mengirim sinyal interrupt…")
            val res = jupyter.interrupt()
            if (res.isFailure) {
                bridgeActions?.interrupt()
            }
            _state.update { s -> s.copy(runningCellIds = emptySet()) }
        }
    }

    fun restartKernel() {
        viewModelScope.launch {
            appendConsole(ConsoleEntryKind.System, "Merestart kernel Jupyter…")
            val res = jupyter.restart()
            if (res.isFailure) {
                bridgeActions?.restartSession()
            } else {
                appendConsole(ConsoleEntryKind.System, "Kernel berhasil direstart.")
            }
            _state.update { s -> s.copy(runningCellIds = emptySet()) }
        }
    }

    fun runCell(cellId: String) {
        val cell = _state.value.cells.firstOrNull { it.id == cellId } ?: return
        if (cell.kind != CellKind.Code) return
        if (!jupyter.isConnected) {
            _state.update {
                it.copy(
                    message = "Kernel belum terhubung — memulai sesi Kaggle terlebih dahulu.",
                )
            }
            startSession()
            return
        }
        executeCellInternal(cell)
    }

    fun runAllCells() {
        if (!jupyter.isConnected) {
            _state.update { it.copy(message = "Kernel belum terhubung — tekan Start Session dahulu.") }
            startSession()
            return
        }
        val codeCells = _state.value.cells.filter { it.kind == CellKind.Code && it.source.isNotBlank() }
        if (codeCells.isEmpty()) return
        appendConsole(ConsoleEntryKind.System, "Menjalankan ${codeCells.size} sel kode…")
        codeCells.forEach { executeCellInternal(it) }
    }

    fun runConsoleCommand(rawCode: String? = null) {
        val code = (rawCode ?: _state.value.consoleInput).trim()
        if (code.isBlank()) return
        if (!jupyter.isConnected) {
            _state.update { it.copy(message = "Mulai sesi terlebih dahulu untuk menjalankan Console.") }
            startSession()
            return
        }
        _state.update { it.copy(consoleInput = "") }
        appendConsole(ConsoleEntryKind.Input, ">>> $code")
        val sentId = jupyter.execute(code) { ev -> handleConsoleOnlyEvent(ev) }
        if (sentId == null) {
            appendConsole(ConsoleEntryKind.Error, "Gagal mengirim perintah ke WebSocket kernel.")
        }
    }

    private fun executeCellInternal(cell: EditableCell) {
        val cellId = cell.id
        // Clear previous outputs for this cell before live streaming new ones
        _state.update { s ->
            s.copy(
                runningCellIds = s.runningCellIds + cellId,
                cells = s.cells.map { c ->
                    if (c.id == cellId) c.copy(outputs = emptyList(), rawOutputs = JsonArray(emptyList()))
                    else c
                },
                dirty = true,
            )
        }
        appendConsole(ConsoleEntryKind.Input, cell.source.take(400))

        val sent = jupyter.execute(cell.source) { ev ->
            when (ev) {
                is JupyterExecutionEvent.ExecuteInput -> {
                    _state.update { s ->
                        s.copy(
                            cells = s.cells.map { c ->
                                if (c.id == cellId) c.copy(executionCount = ev.executionCount) else c
                            },
                        )
                    }
                }

                is JupyterExecutionEvent.Stream -> {
                    val isErr = ev.name == "stderr"
                    appendCellOutput(
                        cellId = cellId,
                        output = CellOutput.Text(ev.text, isError = isErr),
                        rawJson = buildJsonObject {
                            put("output_type", "stream")
                            put("name", ev.name)
                            put("text", ev.text)
                        },
                    )
                    appendConsole(
                        if (isErr) ConsoleEntryKind.Stderr else ConsoleEntryKind.Stdout,
                        ev.text,
                    )
                }

                is JupyterExecutionEvent.DisplayData -> {
                    val out = when {
                        ev.imageBase64Png != null -> CellOutput.Image(ev.imageBase64Png, isResult = ev.isResult)
                        ev.html != null -> CellOutput.Html(ev.html, ev.plainText, isResult = ev.isResult)
                        else -> CellOutput.Text(ev.plainText.orEmpty(), isResult = ev.isResult)
                    }
                    val rawData = buildJsonObject {
                        ev.plainText?.let { put("text/plain", it) }
                        ev.html?.let { put("text/html", it) }
                        ev.imageBase64Png?.let { put("image/png", it) }
                    }
                    appendCellOutput(
                        cellId = cellId,
                        output = out,
                        rawJson = buildJsonObject {
                            put("output_type", if (ev.isResult) "execute_result" else "display_data")
                            put("data", rawData)
                            put("metadata", JsonObject(emptyMap()))
                        },
                    )
                    ev.plainText?.takeIf { it.isNotBlank() }?.let {
                        appendConsole(ConsoleEntryKind.Result, it)
                    }
                }

                is JupyterExecutionEvent.Error -> {
                    val combined = if (ev.traceback.isNotEmpty()) {
                        ev.traceback.joinToString("\n")
                    } else {
                        "${ev.ename}: ${ev.evalue}"
                    }
                    appendCellOutput(
                        cellId = cellId,
                        output = CellOutput.Text(combined, isError = true),
                        rawJson = buildJsonObject {
                            put("output_type", "error")
                            put("ename", ev.ename)
                            put("evalue", ev.evalue)
                            put("traceback", JsonArray(ev.traceback.map { JsonPrimitive(it) }))
                        },
                    )
                    appendConsole(ConsoleEntryKind.Error, combined)
                }

                is JupyterExecutionEvent.ExecuteReply -> {
                    _state.update { s ->
                        s.copy(
                            runningCellIds = s.runningCellIds - cellId,
                            cells = s.cells.map { c ->
                                if (c.id == cellId && ev.executionCount != null) {
                                    c.copy(executionCount = ev.executionCount)
                                } else c
                            },
                        )
                    }
                }

                is JupyterExecutionEvent.Status -> Unit
            }
        }
        if (sent == null) {
            _state.update { s ->
                s.copy(
                    runningCellIds = s.runningCellIds - cellId,
                    message = "Gagal mengirim sel ke kernel Jupyter.",
                )
            }
        }
    }

    private fun handleConsoleOnlyEvent(ev: JupyterExecutionEvent) {
        when (ev) {
            is JupyterExecutionEvent.Stream ->
                appendConsole(if (ev.name == "stderr") ConsoleEntryKind.Stderr else ConsoleEntryKind.Stdout, ev.text)
            is JupyterExecutionEvent.DisplayData ->
                ev.plainText?.let { appendConsole(ConsoleEntryKind.Result, it) }
            is JupyterExecutionEvent.Error ->
                appendConsole(
                    ConsoleEntryKind.Error,
                    if (ev.traceback.isNotEmpty()) ev.traceback.joinToString("\n") else "${ev.ename}: ${ev.evalue}",
                )
            else -> Unit
        }
    }

    private fun appendCellOutput(cellId: String, output: CellOutput, rawJson: JsonObject) {
        _state.update { s ->
            s.copy(
                cells = s.cells.map { c ->
                    if (c.id != cellId) c
                    else c.copy(
                        outputs = c.outputs + output,
                        rawOutputs = JsonArray(c.rawOutputs + rawJson),
                    )
                },
            )
        }
    }

    private fun appendConsole(kind: ConsoleEntryKind, text: String) {
        val cleaned = text.trimEnd('\n')
        if (cleaned.isEmpty()) return
        _state.update { s ->
            val next = (s.consoleEntries + ConsoleEntry(kind = kind, text = cleaned)).takeLast(400)
            s.copy(consoleEntries = next)
        }
    }

    fun refreshSession() {
        val current = _state.value
        val kernelId = current.metadata?.id ?: 0L
        _state.update { it.copy(refreshing = true, error = null) }
        viewModelScope.launch {
            try {
                val quota = api.getAcceleratorQuota()
                val versions = if (kernelId > 0L) api.listKernelVersions(kernelId) else emptyList()
                val status = runCatching { api.status(owner, slug).status }.getOrDefault(current.lastRunStatus)
                _state.update {
                    it.copy(
                        refreshing = false,
                        quota = quota ?: it.quota,
                        versions = versions.ifEmpty { it.versions },
                        lastRunStatus = status,
                        message = "Data sesi & kuota diperbarui.",
                    )
                }
            } catch (e: Throwable) {
                _state.update { it.copy(refreshing = false, message = e.userMessage()) }
            }
        }
    }

    fun updateCellSource(cellId: String, newSource: String) {
        _state.update { s ->
            s.copy(
                cells = s.cells.map { c -> if (c.id == cellId) c.copy(source = newSource) else c },
                dirty = true,
            )
        }
    }

    fun addCell(kind: CellKind, afterCellId: String? = null) {
        val newCell = EditableCell(kind = kind, source = "")
        _state.update { s ->
            val updated = s.cells.toMutableList()
            val idx = if (afterCellId != null) updated.indexOfFirst { it.id == afterCellId } else -1
            if (idx >= 0) updated.add(idx + 1, newCell) else updated.add(newCell)
            s.copy(
                cells = updated,
                previewCellIds = s.previewCellIds - newCell.id,
                dirty = true,
            )
        }
    }

    fun deleteCell(cellId: String) {
        _state.update { s ->
            if (s.cells.size <= 1) return@update s
            s.copy(
                cells = s.cells.filterNot { it.id == cellId },
                previewCellIds = s.previewCellIds - cellId,
                dirty = true,
            )
        }
    }

    fun moveCell(cellId: String, delta: Int) {
        _state.update { s ->
            val list = s.cells.toMutableList()
            val idx = list.indexOfFirst { it.id == cellId }
            val target = idx + delta
            if (idx < 0 || target !in list.indices) return@update s
            val moved = list.removeAt(idx)
            list.add(target, moved)
            s.copy(cells = list, dirty = true)
        }
    }

    fun toggleCellKind(cellId: String) {
        _state.update { s ->
            val next = s.cells.map { cell ->
                if (cell.id != cellId) cell
                else {
                    val nextKind = when (cell.kind) {
                        CellKind.Code -> CellKind.Markdown
                        CellKind.Markdown -> CellKind.Code
                        CellKind.Raw -> CellKind.Code
                    }
                    cell.copy(kind = nextKind)
                }
            }
            s.copy(
                cells = next,
                previewCellIds = s.previewCellIds - cellId,
                dirty = true,
            )
        }
    }

    fun togglePreview(cellId: String) {
        _state.update { s ->
            val next = if (cellId in s.previewCellIds) s.previewCellIds - cellId else s.previewCellIds + cellId
            s.copy(previewCellIds = next)
        }
    }

    fun setAccelerator(accelerator: EditorAccelerator) {
        _state.update { it.copy(accelerator = accelerator, dirty = true) }
    }

    fun setInternetEnabled(enabled: Boolean) {
        _state.update { it.copy(isInternetEnabled = enabled, dirty = true) }
    }

    fun saveDraft() {
        val current = _state.value
        val kernelId = current.metadata?.id ?: 0L
        val draft = current.draft ?: return
        val doc = current.document ?: return
        if (kernelId <= 0L || current.saving) return

        _state.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            try {
                val serialized = EditableNotebookCodec.serialize(
                    doc = doc,
                    cells = current.cells,
                    language = draft.language,
                    isInternetEnabled = current.isInternetEnabled,
                    accelerator = current.accelerator.apiValue,
                    isGpuEnabled = current.accelerator.isGpu,
                )
                val result = api.updateKernelDraft(
                    kernelId = kernelId,
                    sequence = draft.sequence,
                    source = serialized,
                    dockerImageVersionId = draft.dockerImageVersionId,
                    rawLanguage = draft.rawLanguage,
                    rawSourceType = draft.rawSourceType,
                    isInternetEnabled = current.isInternetEnabled,
                    accelerator = current.accelerator.apiValue,
                    isGpuEnabled = current.accelerator.isGpu,
                )
                _state.update { s ->
                    s.copy(
                        saving = false,
                        dirty = false,
                        draft = s.draft?.copy(
                            sequence = result.sequence.takeIf { it > 0L } ?: (draft.sequence + 1L),
                            kernelVersionId = result.kernelVersionId.takeIf { it > 0L } ?: draft.kernelVersionId,
                            isInternetEnabled = result.isInternetEnabled ?: current.isInternetEnabled,
                            dockerImageVersionId = result.dockerImageVersionId ?: draft.dockerImageVersionId,
                            accelerator = current.accelerator.apiValue,
                            isGpuEnabled = current.accelerator.isGpu,
                        ),
                        lastSavedTimeLabel = "seq #${result.sequence.takeIf { it > 0L } ?: (draft.sequence + 1L)}",
                        message = "Draft tersimpan ke Kaggle.",
                    )
                }
                appendConsole(ConsoleEntryKind.System, "Draft berhasil disimpan ke Kaggle.")
            } catch (e: Throwable) {
                _state.update {
                    it.copy(
                        saving = false,
                        message = "Gagal menyimpan draft: ${e.userMessage()}",
                    )
                }
            }
        }
    }

    fun stopSession() {
        keepaliveJob?.cancel()
        jupyter.disconnect()
        bridgeActions?.stopSession()
        val sessionId = _state.value.draft?.sessionId ?: 0L
        _state.update { it.copy(cancellingSession = true, kernelState = KernelConnectionState.Stopping, runningCellIds = emptySet()) }
        appendConsole(ConsoleEntryKind.System, "Menghentikan sesi Kaggle…")
        if (sessionId <= 0L) {
            _state.update { it.copy(cancellingSession = false, kernelState = KernelConnectionState.Stopped) }
            return
        }
        viewModelScope.launch {
            try {
                api.cancelKernelSession(sessionId)
                _state.update { s ->
                    s.copy(
                        cancellingSession = false,
                        kernelState = KernelConnectionState.Stopped,
                        draft = s.draft?.copy(sessionStatus = "CANCEL_ACKNOWLEDGED"),
                        message = "Sesi dihentikan.",
                    )
                }
                appendConsole(ConsoleEntryKind.System, "Sesi dihentikan.")
            } catch (e: Throwable) {
                _state.update {
                    it.copy(
                        cancellingSession = false,
                        kernelState = KernelConnectionState.Stopped,
                        message = "Tidak dapat menghentikan sesi: ${e.userMessage()}",
                    )
                }
            }
        }
    }

    override fun onCleared() {
        keepaliveJob?.cancel()
        jupyter.disconnect()
        super.onCleared()
    }

    class Factory(
        private val api: KaggleApi,
        private val credentials: CredentialStore,
        private val httpClient: OkHttpClient,
        private val owner: String,
        private val slug: String,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return NotebookEditorViewModel(api, credentials, httpClient, owner, slug) as T
        }
    }
}
