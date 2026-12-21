package dev.kaggle.rocky.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.kaggle.rocky.data.KaggleApi
import dev.kaggle.rocky.data.KernelMetadataDto
import dev.kaggle.rocky.util.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class SortOption(val apiValue: String, val label: String) {
    Trending("hotness", "Trending"),
    Votes("voteCount", "Top vote"),
    Newest("dateCreated", "Terbaru"),
    RecentlyRun("dateRun", "Baru dijalankan"),
}

enum class LanguageFilter(val apiValue: String?, val label: String) {
    All(null, "Semua"),
    Python("python", "Python"),
    R("r", "R"),
}

enum class AcceleratorFilter(val label: String) {
    All("Semua"),
    Gpu("GPU"),
    Tpu("TPU"),
}

data class HomeUiState(
    val query: String = "",
    val sort: SortOption = SortOption.Trending,
    val language: LanguageFilter = LanguageFilter.All,
    val accelerator: AcceleratorFilter = AcceleratorFilter.All,
    val notebooks: List<KernelMetadataDto> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val page: Int = 1,
    val endReached: Boolean = false,
) {
    val visibleNotebooks: List<KernelMetadataDto>
        get() = when (accelerator) {
            AcceleratorFilter.All -> notebooks
            AcceleratorFilter.Gpu -> notebooks.filter { it.enableGpu }
            AcceleratorFilter.Tpu -> notebooks.filter { it.enableTpu }
        }
}

class HomeViewModel(private val api: KaggleApi) : ViewModel() {

    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    private var searchJob: Job? = null
    private var requestJob: Job? = null

    init {
        load(reset = true)
    }

    fun onQueryChange(value: String) {
        _state.update { it.copy(query = value) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(450)
            load(reset = true)
        }
    }

    fun onSearchSubmit() {
        searchJob?.cancel()
        load(reset = true)
    }

    fun onClearQuery() {
        searchJob?.cancel()
        _state.update { it.copy(query = "") }
        load(reset = true)
    }

    fun onSortChange(option: SortOption) {
        if (_state.value.sort == option) return
        _state.update { it.copy(sort = option) }
        load(reset = true)
    }

    fun onLanguageChange(filter: LanguageFilter) {
        if (_state.value.language == filter) return
        _state.update { it.copy(language = filter) }
        load(reset = true)
    }

    fun onAcceleratorChange(filter: AcceleratorFilter) {
        _state.update { it.copy(accelerator = if (it.accelerator == filter) AcceleratorFilter.All else filter) }
    }

    fun retry() = load(reset = true)

    fun loadMore() {
        val current = _state.value
        if (current.loading || current.loadingMore || current.endReached) return
        load(reset = false)
    }

    private fun load(reset: Boolean) {
        requestJob?.cancel()
        val snapshot = _state.value
        val page = if (reset) 1 else snapshot.page + 1
        _state.update {
            if (reset) it.copy(loading = true, error = null, endReached = false)
            else it.copy(loadingMore = true, error = null)
        }
        requestJob = viewModelScope.launch {
            try {
                val response = api.listKernels(
                    query = snapshot.query.trim().ifBlank { null },
                    sortBy = if (snapshot.query.isBlank()) snapshot.sort.apiValue else "relevance",
                    page = page,
                    pageSize = PAGE_SIZE,
                    language = snapshot.language.apiValue,
                )
                _state.update { state ->
                    val merged = if (reset) response.kernels else state.notebooks + response.kernels
                    state.copy(
                        loading = false,
                        loadingMore = false,
                        notebooks = merged.distinctBy { it.ref }.filter { it.ref.isNotBlank() },
                        page = page,
                        endReached = response.kernels.size < PAGE_SIZE,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update {
                    it.copy(loading = false, loadingMore = false, error = e.userMessage())
                }
            }
        }
    }

    private companion object {
        const val PAGE_SIZE = 20
    }
}
