package dev.kaggle.rocky.ui.notebook

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.kaggle.rocky.data.KernelFileDto
import dev.kaggle.rocky.data.LibraryStore
import dev.kaggle.rocky.data.NotebookRepository
import dev.kaggle.rocky.model.Notebook
import dev.kaggle.rocky.util.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class NotebookUiState(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val notebook: Notebook? = null,
    val outputFiles: List<KernelFileDto> = emptyList(),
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

    init {
        load(initial = true)
    }

    fun retry() = load(initial = _state.value.notebook == null)

    fun refresh() = load(initial = false)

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
                _state.update {
                    it.copy(
                        loading = false,
                        refreshing = false,
                        notebook = loaded.notebook,
                        offlineCopy = loaded.offline,
                        savedOffline = saved,
                        error = null,
                    )
                }
                repository.recordView(loaded.notebook)
                loadOutputs()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update {
                    it.copy(loading = false, refreshing = false, error = e.userMessage())
                }
            }
        }
    }

    private fun loadOutputs() {
        viewModelScope.launch {
            val files = repository.outputFiles(owner, slug)
            _state.update { it.copy(outputFiles = files) }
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
                val url = repository.outputLinks(owner, slug)[file.name]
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
