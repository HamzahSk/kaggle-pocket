package dev.kaggle.rocky.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditableNotebookTest {

    @Test
    fun `round trips ipynb preserving nbformat metadata and outputs`() {
        val raw = """
            {
              "nbformat": 4,
              "nbformat_minor": 5,
              "metadata": {
                "kernelspec": {"language": "python", "name": "python3"},
                "kaggle": {"dataSources": ["demo"], "isInternetEnabled": false, "accelerator": "ACCELERATOR_TYPE_NONE"}
              },
              "cells": [
                {
                  "cell_type": "markdown",
                  "source": ["# Title"],
                  "metadata": {"custom": true}
                },
                {
                  "cell_type": "code",
                  "source": "print(1)",
                  "execution_count": 3,
                  "metadata": {},
                  "outputs": [{"output_type": "stream", "name": "stdout", "text": "1\n"}]
                }
              ]
            }
        """.trimIndent()

        val doc = EditableNotebookCodec.parse(raw, language = "python", kernelType = "notebook")
        assertFalse(doc.isScript)
        assertEquals(2, doc.cells.size)
        assertEquals(CellKind.Markdown, doc.cells[0].kind)
        assertEquals("# Title", doc.cells[0].source)
        assertEquals(CellKind.Code, doc.cells[1].kind)
        assertEquals(3, doc.cells[1].executionCount)
        assertEquals(1, doc.cells[1].outputs.size)

        val edited = doc.cells.toMutableList()
        edited[1] = edited[1].copy(source = "print(42)")
        edited.add(EditableCell(kind = CellKind.Code, source = "x = 99"))

        val serialized = EditableNotebookCodec.serialize(
            doc = doc,
            cells = edited,
            language = "python",
            isInternetEnabled = true,
            accelerator = "ACCELERATOR_TYPE_NVIDIA_TESLA_T4_X2",
            isGpuEnabled = true,
        )
        val root = Json.parseToJsonElement(serialized).jsonObject
        assertEquals("4", root["nbformat"]?.jsonPrimitive?.content)
        assertEquals("5", root["nbformat_minor"]?.jsonPrimitive?.content)
        val kaggleMeta = root["metadata"]!!.jsonObject["kaggle"]!!.jsonObject
        assertEquals("true", kaggleMeta["isInternetEnabled"]?.jsonPrimitive?.content)
        assertEquals("true", kaggleMeta["isGpuEnabled"]?.jsonPrimitive?.content)
        assertEquals("ACCELERATOR_TYPE_NVIDIA_TESLA_T4_X2", kaggleMeta["accelerator"]?.jsonPrimitive?.content)
        assertTrue(kaggleMeta["dataSources"]!!.jsonArray.isNotEmpty())

        val cells = root["cells"]!!.jsonArray
        assertEquals(3, cells.size)
        assertEquals("print(42)", cells[1].jsonObject["source"]?.jsonPrimitive?.content)
        assertEquals(1, cells[1].jsonObject["outputs"]!!.jsonArray.size)
        assertEquals("x = 99", cells[2].jsonObject["source"]?.jsonPrimitive?.content)
    }
}
