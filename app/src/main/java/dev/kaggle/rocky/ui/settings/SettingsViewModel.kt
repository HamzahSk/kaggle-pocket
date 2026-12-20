package dev.kaggle.rocky.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.kaggle.rocky.AppContainer
import dev.kaggle.rocky.ui.editor.clearKaggleWebSession
import dev.kaggle.rocky.ui.theme.ThemeMode
import kotlinx.coroutines.launch

class SettingsViewModel(private val container: AppContainer) : ViewModel() {

    fun setTheme(mode: ThemeMode) {
        viewModelScope.launch { container.settings.setTheme(mode) }
    }

    fun logout() {
        viewModelScope.launch {
            clearKaggleWebSession()
            container.credentials.clear()
        }
    }

    fun clearSaved() {
        viewModelScope.launch { container.library.clearSaved() }
    }

    fun clearHistory() {
        viewModelScope.launch { container.library.clearHistory() }
    }
}
