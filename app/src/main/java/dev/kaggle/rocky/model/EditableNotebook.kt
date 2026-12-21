package dev.kaggle.rocky.model

import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

data class EditableCell(
    val id: String = UUID.randomUUID().toString(),
    val kind: CellKind,
    val source: String,
    val executionCount: Int? = null,
    val outputs: List<CellOutput> = emptyList(),
    val rawMetadata: JsonObject = JsonObject(emptyMap()),
    val rawOutputs: JsonArray = JsonArray(emptyList()),
)

data class EditableNotebookDocument(
    val isScript: Boolean,
    val nbformat: Int = 4,
    val nbformatMinor: Int = 4,
    val metadata: JsonObject = JsonObject(emptyMap()),
    val cells: List<EditableCell> = emptyList(),
)

/**
 * Lossless `.ipynb` parser/serializer for the native Jetpack Compose editor.
 * Preserves top-level `metadata`, `nbformat`, and per-cell `outputs` / `metadata`
 * when syncing edits back to Kaggle via `UpdateKernelDraft`.
 */
object EditableNotebookCodec {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun parse(rawSource: String, language: String = "python", kernelType: String = "notebook"): EditableNotebookDocument {
        if (kernelType.equals("script", ignoreCase = true)) {
            return EditableNotebookDocument(
                isScript = true,
                cells = listOf(EditableCell(kind = CellKind.Code, source = rawSource)),
            )
        }
        val parsedRoot = runCatching {
            json.parseToJsonElement(rawSource).jsonObject
        }.getOrNull()

        if (parsedRoot == null || parsedRoot["cells"] !is JsonArray) {
            return EditableNotebookDocument(
                isScript = false,
                metadata = defaultMetadata(language),
                cells = if (rawSource.isBlank()) {
                    listOf(EditableCell(kind = CellKind.Code, source = ""))
                } else {
                    listOf(EditableCell(kind = CellKind.Code, source = rawSource))
                },
            )
        }

        val nbformat = (parsedRoot["nbformat"] as? JsonPrimitive)?.intOrNull ?: 4
        val nbformatMinor = (parsedRoot["nbformat_minor"] as? JsonPrimitive)?.intOrNull ?: 4
        val meta = parsedRoot["metadata"] as? JsonObject ?: defaultMetadata(language)
        val rawCells = parsedRoot["cells"]?.jsonArray.orEmpty()

        val parsedDisplay = NotebookParser.parse(rawSource).cells
        val editableCells = rawCells.mapIndexedNotNull { idx, el ->
            val obj = el as? JsonObject ?: return@mapIndexedNotNull null
            val typeStr = (obj["cell_type"] as? JsonPrimitive)?.content.orEmpty()
            val kind = when (typeStr) {
                "markdown", "heading" -> CellKind.Markdown
                "raw" -> CellKind.Raw
                else -> CellKind.Code
            }
            val source = extractSource(obj["source"])
            val execCount = (obj["execution_count"] as? JsonPrimitive)?.intOrNull
            val cellMeta = obj["metadata"] as? JsonObject ?: JsonObject(emptyMap())
            val rawOut = obj["outputs"] as? JsonArray ?: JsonArray(emptyList())
            val displayOutputs = parsedDisplay.getOrNull(idx)?.outputs.orEmpty()
            EditableCell(
                kind = kind,
                source = source,
                executionCount = execCount,
                outputs = displayOutputs,
                rawMetadata = cellMeta,
                rawOutputs = rawOut,
            )
        }

        return EditableNotebookDocument(
            isScript = false,
            nbformat = nbformat,
            nbformatMinor = nbformatMinor,
            metadata = meta,
            cells = editableCells.ifEmpty { listOf(EditableCell(kind = CellKind.Code, source = "")) },
        )
    }

    fun serialize(
        doc: EditableNotebookDocument,
        cells: List<EditableCell>,
        language: String,
        isInternetEnabled: Boolean,
        accelerator: String,
        isGpuEnabled: Boolean,
    ): String {
        if (doc.isScript) {
            return cells.joinToString("\n\n") { it.source }
        }
        val mergedMeta = buildJsonObject {
            doc.metadata.forEach { (k, v) ->
                if (k != "kaggle") put(k, v)
            }
            val prevKaggle = doc.metadata["kaggle"] as? JsonObject ?: JsonObject(emptyMap())
            put(
                "kaggle",
                buildJsonObject {
                    prevKaggle.forEach { (k, v) ->
                        if (k !in KAGGLE_OVERRIDE_KEYS) put(k, v)
                    }
                    put("accelerator", accelerator)
                    put("isInternetEnabled", isInternetEnabled)
                    put("isGpuEnabled", isGpuEnabled)
                    put("language", language.lowercase())
                    put("sourceType", "notebook")
                },
            )
        }

        val root = buildJsonObject {
            put("metadata", mergedMeta)
            put("nbformat_minor", doc.nbformatMinor)
            put("nbformat", doc.nbformat)
            put(
                "cells",
                buildJsonArray {
                    cells.forEach { cell ->
                        add(
                            buildJsonObject {
                                val cellType = when (cell.kind) {
                                    CellKind.Markdown -> "markdown"
                                    CellKind.Raw -> "raw"
                                    CellKind.Code -> "code"
                                }
                                put("cell_type", cellType)
                                put("source", cell.source)
                                put("metadata", cell.rawMetadata)
                                if (cell.kind == CellKind.Code) {
                                    put(
                                        "execution_count",
                                        cell.executionCount?.let { JsonPrimitive(it) } ?: JsonNull,
                                    )
                                    put("outputs", cell.rawOutputs)
                                }
                            },
                        )
                    }
                },
            )
        }
        return root.toString()
    }

    private fun extractSource(el: JsonElement?): String = when (el) {
        null, is JsonNull -> ""
        is JsonPrimitive -> el.content
        is JsonArray -> el.mapNotNull { (it as? JsonPrimitive)?.content }.joinToString("")
        is JsonObject -> el.toString()
    }

    private fun defaultMetadata(language: String): JsonObject = buildJsonObject {
        put(
            "kernelspec",
            buildJsonObject {
                put("language", language.lowercase())
                put("display_name", if (language.equals("r", ignoreCase = true)) "R" else "Python 3")
                put("name", if (language.equals("r", ignoreCase = true)) "ir" else "python3")
            },
        )
    }

    private val KAGGLE_OVERRIDE_KEYS = setOf(
        "accelerator",
        "isInternetEnabled",
        "isGpuEnabled",
        "language",
        "sourceType",
    )
}
