package dev.kaggle.rocky.data

import dev.kaggle.rocky.model.Notebook
import dev.kaggle.rocky.model.NotebookParser
import java.io.IOException

data class LoadedNotebook(
    val notebook: Notebook,
    val offline: Boolean,
)

class NotebookRepository(
    private val api: KaggleApi,
    private val library: LibraryStore,
) {

    /**
     * Loads a notebook from Kaggle, falling back to the offline copy when the network
     * (or Kaggle) is unavailable.
     */
    suspend fun load(owner: String, slug: String, offlineOnly: Boolean = false): LoadedNotebook {
        val ref = "$owner/$slug"
        if (offlineOnly) {
            val saved = library.loadSaved(ref) ?: throw IOException("Notebook tidak tersimpan offline.")
            return LoadedNotebook(saved, offline = true)
        }
        return try {
            val pull = api.pullKernel(owner, slug)
            val blob = pull.blob ?: throw IOException("Kaggle tidak mengirim isi notebook.")
            LoadedNotebook(
                NotebookParser.parse(blob.source, pull.metadata, ref),
                offline = false,
            )
        } catch (e: IOException) {
            val saved = library.loadSaved(ref) ?: throw e
            LoadedNotebook(saved, offline = true)
        }
    }

    suspend fun outputFiles(owner: String, slug: String): List<KernelFileDto> = runCatching {
        api.listFiles(owner, slug).files
    }.getOrDefault(emptyList())

    /** Signed (pre-authorized) URLs for the notebook's output files. */
    suspend fun outputLinks(owner: String, slug: String): Map<String, String> = runCatching {
        api.listOutput(owner, slug).files.associate { it.fileName to it.url }
    }.getOrDefault(emptyMap())

    /** Full output response including file links and execution log. */
    suspend fun outputWithLog(owner: String, slug: String): KernelOutputResponse? = runCatching {
        api.listOutput(owner, slug)
    }.getOrNull()

    /** Latest execution status (complete / running / queued / error). */
    suspend fun status(owner: String, slug: String): KernelStatusResponse? = runCatching {
        api.status(owner, slug)
    }.getOrNull()

    suspend fun recordView(notebook: Notebook) = library.recordView(notebook)
}
