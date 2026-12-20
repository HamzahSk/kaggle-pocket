package dev.kaggle.rocky.ui.notebook

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.kaggle.rocky.data.KernelFileDto
import dev.kaggle.rocky.data.KernelStatusResponse
import dev.kaggle.rocky.data.LibraryStore
import dev.kaggle.rocky.data.NotebookRepository
import dev.kaggle.rocky.model.Notebook
import dev.kaggle.rocky.model.NotebookParser
import dev.kaggle.rocky.model.TocEntry
import dev.kaggle.rocky.util.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class NotebookUiState(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val notebook: Notebook? = null,
    val toc: List<TocEntry> = emptyList(),
    val outputFiles: List<KernelFileDto> = emptyList(),
    val runLog: String? = null,
    val logsLoading: Boolean = false,
    val status: KernelStatusResponse? = null,
    val savedOffline: Boolean = false,
    val offlineCopy: Boolean = false,
    val error: String? = null,
    val downloading: String? = null,
    val message: String? = null,
)

class NotebookViewModel(
    private val owner: String,
    private val slug: String,
    private val repository: NotebookRepository,
    private val library: LibraryStore,
    private val context: Context,
) : ViewModel() {

    private val _state = MutableStateFlow(NotebookUiState())
    val state: StateFlow<NotebookUiState> = _state.asStateFlow()

    private var cachedOutputLinks: Map<String, String> = emptyMap()

    init {
        load(initial = true)
    }

    fun retry() = load(initial = _state.value.notebook == null)

    fun refresh() = load(initial = false)

    fun refreshLogs() {
        viewModelScope.launch {
            loadMetaAndLogs()
        }
    }

    private fun load(initial: Boolean) {
        viewModelScope.launch {
            _state.update {
                it.copy(
                    loading = initial,
                    refreshing = !initial,
                    error = null,
                )
            }
            try {
                val loaded = repository.load(owner, slug)
                val saved = library.isSaved(loaded.notebook.ref)
                val toc = NotebookParser.extractTableOfContents(loaded.notebook.cells)
                _state.update {
                    it.copy(
                        loading = false,
                        refreshing = false,
                        notebook = loaded.notebook,
                        toc = toc,
                        offlineCopy = loaded.offline,
                        savedOffline = saved,
                        error = null,
                    )
                }
                repository.recordView(loaded.notebook)
                loadMetaAndLogs()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update {
                    it.copy(loading = false, refreshing = false, error = e.userMessage())
                }
            }
        }
    }

    private suspend fun loadMetaAndLogs() {
        _state.update { it.copy(logsLoading = true) }
        try {
            val filesDeferred = viewModelScope.async { repository.outputFiles(owner, slug) }
            val outputDeferred = viewModelScope.async { repository.outputWithLog(owner, slug) }
            val statusDeferred = viewModelScope.async { repository.status(owner, slug) }

            val files = filesDeferred.await()
            val output = outputDeferred.await()
            val status = statusDeferred.await()

            if (output != null && output.files.isNotEmpty()) {
                cachedOutputLinks = output.files.associate { it.fileName to it.url }
            }

            _state.update {
                it.copy(
                    outputFiles = files,
                    runLog = output?.log?.takeIf { log -> log.isNotBlank() },
                    status = status,
                    logsLoading = false,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            _state.update { it.copy(logsLoading = false) }
        }
    }

    fun toggleSaved() {
        val notebook = _state.value.notebook ?: return
        viewModelScope.launch {
            if (_state.value.savedOffline) {
                library.remove(notebook.ref)
                _state.update { it.copy(savedOffline = false, message = "Dihapus dari pustaka offline") }
            } else {
                library.save(notebook)
                _state.update { it.copy(savedOffline = true, message = "Tersimpan untuk dibaca offline") }
            }
        }
    }

    fun downloadOutput(file: KernelFileDto) {
        if (_state.value.downloading != null) return
        viewModelScope.launch {
            _state.update { it.copy(downloading = file.name) }
            try {
                val url = cachedOutputLinks[file.name]
                    ?: repository.outputLinks(owner, slug).also { cachedOutputLinks = it }[file.name]
                if (url.isNullOrBlank()) {
                    _state.update { it.copy(downloading = null, message = "Link unduhan tidak tersedia untuk file ini.") }
                    return@launch
                }
                val request = DownloadManager.Request(Uri.parse(url))
                    .setTitle(file.name)
                    .setDescription("Output dari $owner/$slug")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(
                        Environment.DIRECTORY_DOWNLOADS,
                        "Rocky/${file.name}",
                    )
                val manager = context.getSystemService(DownloadManager::class.java)
                manager?.enqueue(request)
                _state.update { it.copy(downloading = null, message = "Mengunduh ${file.name} ke Downloads/Rocky") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(downloading = null, message = e.userMessage()) }
            }
        }
    }

    fun consumeMessage() {
        _state.update { it.copy(message = null) }
    }
}
