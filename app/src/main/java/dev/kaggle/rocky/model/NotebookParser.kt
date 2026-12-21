package dev.kaggle.rocky.model

import dev.kaggle.rocky.data.KernelMetadataDto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/**
 * Turns the raw `.ipynb` JSON that Kaggle returns from `kernels/pull` into the small
 * model the Compose UI renders. Script kernels (plain `.py`/`.R`) become a single
 * code cell.
 */
object NotebookParser {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val ansi = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")
    private val headingRe = Regex("^(#{1,6})\\s+(.+?)\\s*#*$")
    private val fenceRe = Regex("^```")

    fun parse(
        rawSource: String,
        metadata: KernelMetadataDto? = null,
        fallbackRef: String = "",
    ): Notebook {
        val blobRef = metadata?.ref?.takeIf { it.isNotBlank() } ?: fallbackRef
        val language = (metadata?.language ?: "python").ifBlank { "python" }
        val kernelType = (metadata?.kernelType ?: "notebook").ifBlank { "notebook" }
        return Notebook(
            ref = blobRef,
            title = metadata?.title?.takeIf { it.isNotBlank() } ?: blobRef.substringAfter('/'),
            author = metadata?.author?.takeIf { it.isNotBlank() } ?: blobRef.substringBefore('/'),
            language = language,
            kernelType = kernelType,
            votes = metadata?.totalVotes ?: 0,
            lastRun = metadata?.lastRunTime,
            version = metadata?.currentVersionNumber ?: 0,
            gpu = metadata?.enableGpu == true,
            tpu = metadata?.enableTpu == true,
            internet = metadata?.enableInternet == true,
            machineShape = metadata?.machineShape,
            dockerImage = metadata?.dockerImage,
            cells = parseCells(rawSource, language, kernelType),
            rawSource = rawSource,
            isPrivate = metadata?.isPrivate == true,
            categoryIds = splitCsv(metadata?.categoryIds),
            datasetDataSources = splitCsv(metadata?.datasetDataSources),
            competitionDataSources = splitCsv(metadata?.competitionDataSources),
            kernelDataSources = splitCsv(metadata?.kernelDataSources),
            modelDataSources = splitCsv(metadata?.modelDataSources),
        )
    }

    fun parseSaved(rawSource: String, saved: SavedNotebook): Notebook = Notebook(
        ref = saved.ref,
        title = saved.title,
        author = saved.author,
        language = saved.language,
        kernelType = saved.kernelType,
        votes = saved.votes,
        lastRun = saved.lastRun,
        version = saved.version,
        gpu = saved.gpu,
        tpu = saved.tpu,
        internet = saved.internet,
        machineShape = saved.machineShape,
        dockerImage = saved.dockerImage,
        cells = parseCells(rawSource, saved.language, saved.kernelType),
        rawSource = rawSource,
        isPrivate = saved.isPrivate,
        categoryIds = saved.categoryIds,
        datasetDataSources = saved.datasetDataSources,
        competitionDataSources = saved.competitionDataSources,
        kernelDataSources = saved.kernelDataSources,
        modelDataSources = saved.modelDataSources,
    )

    /** Builds a Table of Contents from Markdown headings while ignoring fenced code blocks. */
    fun extractTableOfContents(cells: List<NotebookCell>): List<TocEntry> {
        val entries = mutableListOf<TocEntry>()
        cells.forEachIndexed { index, cell ->
            if (cell.kind != CellKind.Markdown) return@forEachIndexed
            var inFence = false
            for (line in cell.source.lineSequence()) {
                val trimmed = line.trim()
                if (fenceRe.containsMatchIn(trimmed)) {
                    inFence = !inFence
                    continue
                }
                if (inFence) continue
                val match = headingRe.matchEntire(trimmed) ?: continue
                val level = match.groupValues[1].length
                val title = match.groupValues[2].trim()
                if (title.isNotEmpty()) {
                    entries.add(TocEntry(cellIndex = index, level = level, title = title))
                }
            }
        }
        return entries
    }

    private fun splitCsv(raw: String?): List<String> =
        raw.orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()

    private fun parseCells(source: String, language: String, kernelType: String): List<NotebookCell> {
        if (kernelType.equals("script", ignoreCase = true)) {
            return listOf(NotebookCell(CellKind.Code, source, null, emptyList()))
        }
        val cells = runCatching {
            val root = json.parseToJsonElement(source).jsonObject
            root["cells"]?.jsonArray?.mapNotNull { parseCell(it) }
        }.getOrNull()

        return when {
            cells.isNullOrEmpty() -> listOf(NotebookCell(CellKind.Code, source, null, emptyList()))
            else -> cells
        }
    }

    private fun parseCell(element: JsonElement): NotebookCell? {
        val cell = element as? JsonObject ?: return null
        val type = cell.text("cell_type")
        val source = stripAnsi(cell.text("source"))
        val executionCount = (cell["execution_count"] as? JsonPrimitive)?.intOrNull

        return when (type) {
            "markdown" -> NotebookCell(CellKind.Markdown, source)
            "code" -> NotebookCell(
                kind = CellKind.Code,
                source = source,
                executionCount = executionCount,
                outputs = (cell["outputs"] as? JsonArray)?.mapNotNull { parseOutput(it) }.orEmpty(),
            )
            "raw" -> NotebookCell(CellKind.Raw, source)
            "heading" -> {
                val level = (cell["level"] as? JsonPrimitive)?.intOrNull ?: 2
                NotebookCell(CellKind.Markdown, "#".repeat(level.coerceIn(1, 6)) + " " + source)
            }
            else -> null
        }
    }

    private fun parseOutput(element: JsonElement): CellOutput? {
        val output = element as? JsonObject ?: return null
        val type = output.text("output_type")
        return when (type) {
            "stream" -> {
                val text = stripAnsi(output.text("text"))
                if (text.isBlank()) null
                else CellOutput.Text(text, isError = output.text("name") == "stderr")
            }

            "error" -> {
                val traceback = stripAnsi(output.text("traceback")).trim()
                val header = listOf(output.text("ename"), output.text("evalue"))
                    .filter { it.isNotBlank() }
                    .joinToString(": ")
                CellOutput.Text(traceback.ifBlank { header }, isError = true)
            }

            "execute_result", "display_data" -> {
                val isResult = type == "execute_result"
                val data = output["data"] as? JsonObject ?: return null
                val png = data.text("image/png")
                val jpeg = data.text("image/jpeg")
                val html = data.text("text/html")
                val plain = data.text("text/plain")
                when {
                    png.isNotBlank() -> CellOutput.Image(png, isResult = isResult)
                    jpeg.isNotBlank() -> CellOutput.Image(jpeg, isResult = isResult)
                    html.isNotBlank() -> CellOutput.Html(html, plain.ifBlank { null }, isResult = isResult)
                    plain.isNotBlank() -> CellOutput.Text(stripAnsi(plain), isResult = isResult)
                    else -> null
                }
            }

            else -> null
        }
    }

    private fun JsonObject.text(key: String): String = this[key].asText()

    private fun JsonElement?.asText(): String = when (this) {
        null, is JsonNull -> ""
        is JsonPrimitive -> content
        is JsonArray -> joinToString("") { (it as? JsonPrimitive)?.content.orEmpty() }
        else -> ""
    }

    fun stripAnsi(value: String): String = value.replace(ansi, "")
}
