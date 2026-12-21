package dev.kaggle.rocky.model

import dev.kaggle.rocky.data.KernelMetadataDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotebookParserTest {

    private val esc = '\u001B'

    private val sampleIpynb = """
        {
          "nbformat": 4,
          "nbformat_minor": 5,
          "metadata": {"kernelspec": {"language": "python", "name": "python3"}},
          "cells": [
            {
              "cell_type": "markdown",
              "metadata": {},
              "source": ["# Judul\n", "\n", "Teks **tebal** dan `kode`."]
            },
            {
              "cell_type": "code",
              "execution_count": 3,
              "metadata": {},
              "source": ["import pandas as pd\n", "df.head()"],
              "outputs": [
                {
                  "output_type": "stream",
                  "name": "stdout",
                  "text": ["hello\n", "world\n"]
                },
                {
                  "output_type": "execute_result",
                  "execution_count": 3,
                  "data": {
                    "text/html": ["<table><tr><th>a</th></tr><tr><td>1</td></tr></table>"],
                    "text/plain": ["   a\n0  1"]
                  },
                  "metadata": {}
                }
              ]
            },
            {
              "cell_type": "code",
              "execution_count": 4,
              "metadata": {},
              "source": "plt.plot(x)",
              "outputs": [
                {
                  "output_type": "display_data",
                  "data": {"image/png": "aGVsbG8=", "text/plain": "<Figure>"},
                  "metadata": {}
                }
              ]
            },
            {
              "cell_type": "code",
              "execution_count": 5,
              "metadata": {},
              "source": "raise ValueError('boom')",
              "outputs": [
                {
                  "output_type": "error",
                  "ename": "ValueError",
                  "evalue": "boom",
                  "traceback": ["${esc}[31mValueError${esc}[0m: boom"]
                },
                {
                  "output_type": "stream",
                  "name": "stderr",
                  "text": "${esc}[33mwarn${esc}[0m\n"
                }
              ]
            }
          ]
        }
    """.trimIndent()

    @Test
    fun `parses cells and metadata from an ipynb`() {
        val notebook = NotebookParser.parse(
            rawSource = sampleIpynb,
            metadata = KernelMetadataDto(
                ref = "owner/demo",
                title = "Demo Notebook",
                author = "owner",
                language = "python",
                kernelType = "notebook",
                totalVotes = 12,
                currentVersionNumber = 2,
                enableGpu = true,
            ),
            fallbackRef = "fallback/ref",
        )

        assertEquals("owner/demo", notebook.ref)
        assertEquals("Demo Notebook", notebook.title)
        assertEquals("owner", notebook.author)
        assertEquals(12, notebook.votes)
        assertEquals(2, notebook.version)
        assertTrue(notebook.gpu)
        assertEquals("https://www.kaggle.com/code/owner/demo", notebook.webUrl)
        assertEquals(3, notebook.codeCellCount)
        assertEquals(4, notebook.cells.size)
    }

    @Test
    fun `markdown cell keeps joined source`() {
        val cell = NotebookParser.parse(sampleIpynb).cells[0]
        assertEquals(CellKind.Markdown, cell.kind)
        assertEquals("# Judul\n\nTeks **tebal** dan `kode`.", cell.source)
        assertTrue(cell.outputs.isEmpty())
    }

    @Test
    fun `code cell parses stream and html outputs`() {
        val cell = NotebookParser.parse(sampleIpynb).cells[1]
        assertEquals(CellKind.Code, cell.kind)
        assertEquals(3, cell.executionCount)
        assertEquals("import pandas as pd\ndf.head()", cell.source)
        assertEquals(2, cell.outputs.size)

        val stream = cell.outputs[0] as CellOutput.Text
        assertEquals("hello\nworld\n", stream.text)
        assertFalse(stream.isError)

        val html = cell.outputs[1] as CellOutput.Html
        assertTrue(html.html.contains("<table>"))
        assertEquals("   a\n0  1", html.plain)
    }

    @Test
    fun `image output wins over plain text fallback`() {
        val cell = NotebookParser.parse(sampleIpynb).cells[2]
        val output = cell.outputs.single() as CellOutput.Image
        assertEquals("aGVsbG8=", output.base64)
    }

    @Test
    fun `error traceback is stripped of ansi codes and stderr is flagged`() {
        val outputs = NotebookParser.parse(sampleIpynb).cells[3].outputs
        val error = outputs[0] as CellOutput.Text
        assertTrue(error.isError)
        assertEquals("ValueError: boom", error.text)

        val stderr = outputs[1] as CellOutput.Text
        assertTrue(stderr.isError)
        assertEquals("warn\n", stderr.text)
    }

    @Test
    fun `script kernels become one code cell`() {
        val notebook = NotebookParser.parse(
            rawSource = "print('hello')\n",
            metadata = KernelMetadataDto(ref = "owner/script", language = "python", kernelType = "script"),
        )
        assertEquals(1, notebook.cells.size)
        assertEquals(CellKind.Code, notebook.cells[0].kind)
        assertEquals("print('hello')\n", notebook.cells[0].source)
    }

    @Test
    fun `invalid ipynb falls back to a single code cell`() {
        val notebook = NotebookParser.parse("not json at all", fallbackRef = "owner/broken")
        assertEquals("owner/broken", notebook.ref)
        assertEquals("broken", notebook.title)
        assertEquals("owner", notebook.author)
        assertEquals(1, notebook.cells.size)
        assertEquals(CellKind.Code, notebook.cells[0].kind)
    }

    @Test
    fun `saved notebook can be reconstructed offline`() {
        val saved = SavedNotebook(
            ref = "owner/demo",
            title = "Offline Demo",
            author = "owner",
            language = "python",
            kernelType = "notebook",
            votes = 5,
            savedAt = 123L,
        )
        val notebook = NotebookParser.parseSaved(sampleIpynb, saved)
        assertEquals("Offline Demo", notebook.title)
        assertEquals(4, notebook.cells.size)
        assertEquals("owner", notebook.owner)
        assertEquals("demo", notebook.slug)
    }

    @Test
    fun `parses kaggle input sources categories and privacy flag`() {
        val notebook = NotebookParser.parse(
            rawSource = sampleIpynb,
            metadata = KernelMetadataDto(
                ref = "owner/full",
                title = "Full Structure",
                author = "owner",
                isPrivate = true,
                categoryIds = "eda, nlp , eda",
                datasetDataSources = "owner/ds-one, other/ds-two",
                competitionDataSources = "titanic",
                kernelDataSources = "alice/helper-nb",
                modelDataSources = "google/gemma",
            ),
        )

        assertTrue(notebook.isPrivate)
        assertEquals(listOf("eda", "nlp"), notebook.categoryIds)
        assertEquals(listOf("owner/ds-one", "other/ds-two"), notebook.datasetDataSources)
        assertEquals(listOf("titanic"), notebook.competitionDataSources)
        assertEquals(listOf("alice/helper-nb"), notebook.kernelDataSources)
        assertEquals(listOf("google/gemma"), notebook.modelDataSources)
        assertEquals(5, notebook.totalInputSources)
        assertEquals(1, notebook.markdownCellCount)
        assertEquals(5, notebook.totalOutputCount)
    }

    @Test
    fun `marks execute_result outputs with isResult flag`() {
        val cells = NotebookParser.parse(sampleIpynb).cells
        val code1Outputs = cells[1].outputs
        assertFalse(code1Outputs[0].isResult) // stream
        assertTrue(code1Outputs[1].isResult)  // execute_result
        val code2Output = cells[2].outputs.single()
        assertFalse(code2Output.isResult)     // display_data
    }

    @Test
    fun `extracts table of contents ignoring headings inside fenced code blocks`() {
        val cells = listOf(
            NotebookCell(
                kind = CellKind.Markdown,
                source = "# Intro\n\nParagraph\n\n```python\n# not a heading\n```\n\n## Setup ##",
            ),
            NotebookCell(kind = CellKind.Code, source = "# python comment"),
            NotebookCell(kind = CellKind.Markdown, source = "### Results"),
        )
        val toc = NotebookParser.extractTableOfContents(cells)
        assertEquals(
            listOf(
                TocEntry(cellIndex = 0, level = 1, title = "Intro"),
                TocEntry(cellIndex = 0, level = 2, title = "Setup"),
                TocEntry(cellIndex = 2, level = 3, title = "Results"),
            ),
            toc,
        )
    }

    @Test
    fun `saved notebook preserves input sources and categories offline`() {
        val saved = SavedNotebook(
            ref = "owner/demo",
            title = "Offline Full",
            author = "owner",
            isPrivate = true,
            categoryIds = listOf("cv"),
            datasetDataSources = listOf("owner/data"),
            competitionDataSources = listOf("comp-1"),
            kernelDataSources = listOf("bob/nb"),
            modelDataSources = listOf("meta/llama"),
        )
        val notebook = NotebookParser.parseSaved(sampleIpynb, saved)
        assertTrue(notebook.isPrivate)
        assertEquals(listOf("cv"), notebook.categoryIds)
        assertEquals(4, notebook.totalInputSources)
    }
}
