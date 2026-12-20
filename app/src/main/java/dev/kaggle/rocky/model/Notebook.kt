package dev.kaggle.rocky.model

import kotlinx.serialization.Serializable

enum class CellKind { Markdown, Code, Raw }

data class NotebookCell(
    val kind: CellKind,
    val source: String,
    val executionCount: Int? = null,
    val outputs: List<CellOutput> = emptyList(),
)

sealed interface CellOutput {
    val isResult: Boolean

    data class Text(
        val text: String,
        val isError: Boolean = false,
        override val isResult: Boolean = false,
    ) : CellOutput

    data class Image(
        val base64: String,
        override val isResult: Boolean = false,
    ) : CellOutput

    data class Html(
        val html: String,
        val plain: String?,
        override val isResult: Boolean = false,
    ) : CellOutput
}

data class TocEntry(
    val cellIndex: Int,
    val level: Int,
    val title: String,
)

data class Notebook(
    val ref: String,
    val title: String,
    val author: String,
    val language: String,
    val kernelType: String,
    val votes: Int,
    val lastRun: String?,
    val version: Int,
    val gpu: Boolean,
    val tpu: Boolean,
    val internet: Boolean,
    val machineShape: String?,
    val dockerImage: String?,
    val cells: List<NotebookCell>,
    val rawSource: String,
    val isPrivate: Boolean = false,
    val categoryIds: List<String> = emptyList(),
    val datasetDataSources: List<String> = emptyList(),
    val competitionDataSources: List<String> = emptyList(),
    val kernelDataSources: List<String> = emptyList(),
    val modelDataSources: List<String> = emptyList(),
) {
    val owner: String get() = ref.substringBefore('/')
    val slug: String get() = ref.substringAfter('/', ref)
    val webUrl: String get() = "https://www.kaggle.com/code/$ref"
    val commentsUrl: String get() = "$webUrl/comments"

    val codeCellCount: Int get() = cells.count { it.kind == CellKind.Code }
    val markdownCellCount: Int get() = cells.count { it.kind == CellKind.Markdown }
    val totalOutputCount: Int get() = cells.sumOf { it.outputs.size }
    val totalInputSources: Int
        get() = datasetDataSources.size +
            competitionDataSources.size +
            kernelDataSources.size +
            modelDataSources.size
}

@Serializable
data class SavedNotebook(
    val ref: String,
    val title: String,
    val author: String,
    val language: String = "python",
    val kernelType: String = "notebook",
    val votes: Int = 0,
    val lastRun: String? = null,
    val version: Int = 0,
    val gpu: Boolean = false,
    val tpu: Boolean = false,
    val internet: Boolean = false,
    val machineShape: String? = null,
    val dockerImage: String? = null,
    val savedAt: Long = 0L,
    val sizeBytes: Long = 0L,
    val isPrivate: Boolean = false,
    val categoryIds: List<String> = emptyList(),
    val datasetDataSources: List<String> = emptyList(),
    val competitionDataSources: List<String> = emptyList(),
    val kernelDataSources: List<String> = emptyList(),
    val modelDataSources: List<String> = emptyList(),
) {
    val owner: String get() = ref.substringBefore('/')
    val slug: String get() = ref.substringAfter('/', ref)
    val webUrl: String get() = "https://www.kaggle.com/code/$ref"
}

@Serializable
data class HistoryEntry(
    val ref: String,
    val title: String,
    val author: String,
    val viewedAt: Long = 0L,
) {
    val owner: String get() = ref.substringBefore('/')
    val slug: String get() = ref.substringAfter('/', ref)
    val webUrl: String get() = "https://www.kaggle.com/code/$ref"
}
