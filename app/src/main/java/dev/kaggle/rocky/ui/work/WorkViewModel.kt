package dev.kaggle.rocky.ui.work

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.kaggle.rocky.data.KaggleApi
import dev.kaggle.rocky.data.KernelMetadataDto
import dev.kaggle.rocky.util.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class WorkSortOption(val apiValue: String, val label: String) {
    RecentlyRun("dateRun", "Baru dijalankan"),
    Newest("dateCreated", "Terbaru"),
    Votes("voteCount", "Top vote"),
}

enum class WorkFilter(val label: String) {
    All("Semua"),
    Notebook("Notebook"),
    Script("Script"),
    Private("Privat"),
    Gpu("GPU"),
}

data class WorkUiState(
    val query: String = "",
    val sort: WorkSortOption = WorkSortOption.RecentlyRun,
    val filter: WorkFilter = WorkFilter.All,
    val notebooks: List<KernelMetadataDto> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val page: Int = 1,
    val endReached: Boolean = false,
) {
    val visibleNotebooks: List<KernelMetadataDto>
        get() {
            val q = query.trim().lowercase()
            return notebooks.filter { nb ->
                val matchesFilter = when (filter) {
                    WorkFilter.All -> true
                    WorkFilter.Notebook -> nb.kernelType.equals("notebook", ignoreCase = true)
                    WorkFilter.Script -> nb.kernelType.equals("script", ignoreCase = true)
                    WorkFilter.Private -> nb.isPrivate
                    WorkFilter.Gpu -> nb.enableGpu
                }
                val matchesQuery = q.isEmpty() ||
                    nb.title.lowercase().contains(q) ||
                    nb.ref.lowercase().contains(q) ||
                    nb.language.lowercase().contains(q)
                matchesFilter && matchesQuery
            }
        }
}

class WorkViewModel(private val api: KaggleApi) : ViewModel() {

    private val _state = MutableStateFlow(WorkUiState())
    val state: StateFlow<WorkUiState> = _state.asStateFlow()

    private var requestJob: Job? = null

    init {
        load(reset = true)
    }

    fun onQueryChange(value: String) {
        _state.update { it.copy(query = value) }
    }

    fun onClearQuery() {
        _state.update { it.copy(query = "") }
    }

    fun onSortChange(option: WorkSortOption) {
        if (_state.value.sort == option) return
        _state.update { it.copy(sort = option) }
        load(reset = true)
    }

    fun onFilterChange(filter: WorkFilter) {
        _state.update { it.copy(filter = filter) }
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
                    sortBy = snapshot.sort.apiValue,
                    page = page,
                    pageSize = PAGE_SIZE,
                    group = "profile",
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
        const val PAGE_SIZE = 30
    }
}
