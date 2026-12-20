package dev.kaggle.rocky.data

import android.content.Context
import dev.kaggle.rocky.model.HistoryEntry
import dev.kaggle.rocky.model.Notebook
import dev.kaggle.rocky.model.NotebookParser
import dev.kaggle.rocky.model.SavedNotebook
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Local library: notebooks saved for offline reading plus a "recently viewed" list.
 * Everything lives in the app's private files directory as plain JSON/ipynb files,
 * which keeps the dependency list small and the data easy to inspect.
 */
class LibraryStore(context: Context) {

    private val root = File(context.filesDir, "library").apply { mkdirs() }
    private val notebooksDir = File(root, "notebooks").apply { mkdirs() }
    private val indexFile = File(root, "index.json")
    private val historyFile = File(root, "history.json")

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = false
    }

    private val _saved = MutableStateFlow<List<SavedNotebook>>(emptyList())
    val saved: StateFlow<List<SavedNotebook>> = _saved.asStateFlow()

    private val _history = MutableStateFlow<List<HistoryEntry>>(emptyList())
    val history: StateFlow<List<HistoryEntry>> = _history.asStateFlow()

    @Volatile
    private var loaded = false
    private val initMutex = Mutex()
    private val writeMutex = Mutex()

    suspend fun ensureLoaded() {
        if (loaded) return
        initMutex.withLock {
            if (loaded) return
            _saved.value = readList(indexFile, SavedNotebook.serializer())
                .sortedByDescending { it.savedAt }
            _history.value = readList(historyFile, HistoryEntry.serializer())
                .sortedByDescending { it.viewedAt }
            loaded = true
        }
    }

    suspend fun save(notebook: Notebook) = withContext(Dispatchers.IO) {
        ensureLoaded()
        writeMutex.withLock {
            val entry = SavedNotebook(
                ref = notebook.ref,
                title = notebook.title,
                author = notebook.author,
                language = notebook.language,
                kernelType = notebook.kernelType,
                votes = notebook.votes,
                lastRun = notebook.lastRun,
                version = notebook.version,
                gpu = notebook.gpu,
                tpu = notebook.tpu,
                internet = notebook.internet,
                machineShape = notebook.machineShape,
                dockerImage = notebook.dockerImage,
                savedAt = System.currentTimeMillis(),
                sizeBytes = notebook.rawSource.toByteArray().size.toLong(),
                isPrivate = notebook.isPrivate,
                categoryIds = notebook.categoryIds,
                datasetDataSources = notebook.datasetDataSources,
                competitionDataSources = notebook.competitionDataSources,
                kernelDataSources = notebook.kernelDataSources,
                modelDataSources = notebook.modelDataSources,
            )
            sourceFile(notebook.ref).writeText(notebook.rawSource)
            val list = (_saved.value.filterNot { it.ref == notebook.ref } + entry)
                .sortedByDescending { it.savedAt }
            _saved.value = list
            writeList(indexFile, list, SavedNotebook.serializer())
        }
    }

    suspend fun remove(ref: String) = withContext(Dispatchers.IO) {
        ensureLoaded()
        writeMutex.withLock {
            sourceFile(ref).delete()
            val list = _saved.value.filterNot { it.ref == ref }
            _saved.value = list
            writeList(indexFile, list, SavedNotebook.serializer())
        }
    }

    suspend fun isSaved(ref: String): Boolean {
        ensureLoaded()
        return _saved.value.any { it.ref == ref }
    }

    suspend fun loadSaved(ref: String): Notebook? = withContext(Dispatchers.IO) {
        ensureLoaded()
        val entry = _saved.value.firstOrNull { it.ref == ref } ?: return@withContext null
        val file = sourceFile(ref)
        if (!file.exists()) return@withContext null
        runCatching {
            NotebookParser.parseSaved(file.readText(), entry)
        }.getOrNull()
    }

    suspend fun recordView(notebook: Notebook) = withContext(Dispatchers.IO) {
        ensureLoaded()
        writeMutex.withLock {
            val entry = HistoryEntry(
                ref = notebook.ref,
                title = notebook.title,
                author = notebook.author,
                viewedAt = System.currentTimeMillis(),
            )
            val list = (listOf(entry) + _history.value.filterNot { it.ref == notebook.ref })
                .take(MAX_HISTORY)
            _history.value = list
            writeList(historyFile, list, HistoryEntry.serializer())
        }
    }

    suspend fun clearHistory() = withContext(Dispatchers.IO) {
        ensureLoaded()
        writeMutex.withLock {
            _history.value = emptyList()
            historyFile.delete()
        }
    }

    suspend fun clearSaved() = withContext(Dispatchers.IO) {
        ensureLoaded()
        writeMutex.withLock {
            notebooksDir.listFiles()?.forEach { it.delete() }
            _saved.value = emptyList()
            indexFile.delete()
        }
    }

    /** Size of saved notebooks plus the HTTP cache, for the settings screen. */
    fun storageBytes(): Long {
        fun sizeOf(file: File): Long = when {
            !file.exists() -> 0L
            file.isDirectory -> file.listFiles()?.sumOf { sizeOf(it) } ?: 0L
            else -> file.length()
        }
        return sizeOf(root)
    }

    private fun sourceFile(ref: String): File =
        File(notebooksDir, ref.replace('/', '_').replace(Regex("[^A-Za-z0-9._-]"), "-") + ".ipynb")

    private fun <T> readList(file: File, serializer: KSerializer<T>): List<T> {
        if (!file.exists()) return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(serializer), file.readText())
        }.getOrDefault(emptyList())
    }

    private fun <T> writeList(file: File, items: List<T>, serializer: KSerializer<T>) {
        val temp = File(file.parentFile, file.name + ".tmp")
        runCatching {
            temp.writeText(json.encodeToString(ListSerializer(serializer), items))
            if (file.exists()) file.delete()
            temp.renameTo(file)
        }
    }

    private companion object {
        const val MAX_HISTORY = 40
    }
}
