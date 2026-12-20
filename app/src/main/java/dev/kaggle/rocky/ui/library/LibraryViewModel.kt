package dev.kaggle.rocky.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.kaggle.rocky.data.LibraryStore
import kotlinx.coroutines.launch

class LibraryViewModel(private val library: LibraryStore) : ViewModel() {

    val saved = library.saved
    val history = library.history

    init {
        viewModelScope.launch { library.ensureLoaded() }
    }

    fun removeSaved(ref: String) {
        viewModelScope.launch { library.remove(ref) }
    }

    fun clearHistory() {
        viewModelScope.launch { library.clearHistory() }
    }
}
