package dev.kaggle.rocky

import android.content.Context
import dev.kaggle.rocky.data.CredentialStore
import dev.kaggle.rocky.data.KaggleApi
import dev.kaggle.rocky.data.LibraryStore
import dev.kaggle.rocky.data.NotebookRepository
import dev.kaggle.rocky.data.SettingsStore

class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext

    val credentials = CredentialStore(appContext)
    val settings = SettingsStore(appContext)
    val library = LibraryStore(appContext)

    private val httpClient = KaggleApi.defaultClient()
    val api = KaggleApi(httpClient, credentials)
    val repository = NotebookRepository(api, library)
}

/** Minimal service locator; small enough that a DI framework would be overkill. */
object Graph {
    lateinit var container: AppContainer
        private set

    fun init(context: Context) {
        if (!::container.isInitialized) {
            container = AppContainer(context)
        }
    }
}
