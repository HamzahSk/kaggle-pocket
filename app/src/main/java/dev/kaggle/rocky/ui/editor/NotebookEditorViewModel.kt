package dev.kaggle.rocky.ui.editor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.kaggle.rocky.data.KaggleApi
import dev.kaggle.rocky.data.KaggleResponses
import dev.kaggle.rocky.data.KernelMetadataDto
import dev.kaggle.rocky.model.CellKind
import dev.kaggle.rocky.model.EditableCell
import dev.kaggle.rocky.model.EditableNotebookCodec
import dev.kaggle.rocky.model.EditableNotebookDocument
import dev.kaggle.rocky.util.userMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
)

class NotebookEditorViewModel(
    private val api: KaggleApi,
    private val owner: String,
    private val slug: String,
) : ViewModel() {

    private val _state = MutableStateFlow(EditorUiState())
    val state: StateFlow<EditorUiState> = _state.asStateFlow()

    init {
        load()
    }

    fun selectTab(index: Int) {
        _state.update { it.copy(selectedTab = index) }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null) }
    }

    fun load() {
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            try {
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
        val sessionId = _state.value.draft?.sessionId ?: 0L
        if (sessionId <= 0L) return
        _state.update { it.copy(cancellingSession = true) }
        viewModelScope.launch {
            try {
                api.cancelKernelSession(sessionId)
                _state.update { s ->
                    s.copy(
                        cancellingSession = false,
                        draft = s.draft?.copy(sessionStatus = "CANCEL_REQUESTED"),
                        message = "Permintaan menghentikan sesi dikirim.",
                    )
                }
            } catch (e: Throwable) {
                _state.update {
                    it.copy(
                        cancellingSession = false,
                        message = "Tidak dapat menghentikan sesi: ${e.userMessage()}",
                    )
                }
            }
        }
    }

    class Factory(
        private val api: KaggleApi,
        private val owner: String,
        private val slug: String,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return NotebookEditorViewModel(api, owner, slug) as T
        }
    }
}
