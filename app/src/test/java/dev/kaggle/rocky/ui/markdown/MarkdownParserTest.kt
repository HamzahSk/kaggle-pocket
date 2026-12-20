package dev.kaggle.rocky.ui.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {

    @Test
    fun `parses headings paragraphs and rules`() {
        val blocks = MarkdownParser.parse(
            """
            # Judul

            Paragraf pertama
            masih di paragraf yang sama.

            ---

            ## Sub judul
            """.trimIndent()
        )
        assertEquals(4, blocks.size)
        assertEquals(MdBlock.Heading(1, "Judul"), blocks[0])
        assertEquals(MdBlock.Paragraph("Paragraf pertama\nmasih di paragraf yang sama."), blocks[1])
        assertEquals(MdBlock.Rule, blocks[2])
        assertEquals(MdBlock.Heading(2, "Sub judul"), blocks[3])
    }

    @Test
    fun `parses fenced code with language`() {
        val blocks = MarkdownParser.parse(
            """
            ```python
            def hello():
                return 1
            ```
            """.trimIndent()
        )
        assertEquals(1, blocks.size)
        val code = blocks.single() as MdBlock.Code
        assertEquals("python", code.language)
        assertEquals("def hello():\n    return 1", code.code)
    }

    @Test
    fun `parses unordered and ordered lists`() {
        val bullets = MarkdownParser.parse(
            """
            - satu
              - nested
            - dua
            """.trimIndent()
        ).single() as MdBlock.Bullets
        assertEquals(false, bullets.ordered)
        assertEquals(3, bullets.items.size)
        assertEquals(0, bullets.items[0].depth)
        assertEquals(1, bullets.items[1].depth)
        assertEquals("nested", bullets.items[1].text)

        val ordered = MarkdownParser.parse(
            """
            1. pertama
            2. kedua
            """.trimIndent()
        ).single() as MdBlock.Bullets
        assertTrue(ordered.ordered)
        assertEquals(1, ordered.items[0].number)
        assertEquals(2, ordered.items[1].number)
    }

    @Test
    fun `parses markdown table`() {
        val table = MarkdownParser.parse(
            """
            | Nama | Nilai |
            | --- | ---: |
            | A | 1 |
            | B | 2 |
            """.trimIndent()
        ).single() as MdBlock.Table
        assertEquals(listOf("Nama", "Nilai"), table.header)
        assertEquals(listOf(listOf("A", "1"), listOf("B", "2")), table.rows)
    }

    @Test
    fun `parses image quote and math`() {
        val image = MarkdownParser.parse("![plot](https://example.com/a.png)").single() as MdBlock.Image
        assertEquals("https://example.com/a.png", image.url)
        assertEquals("plot", image.alt)

        val quote = MarkdownParser.parse("> kutipan penting").single() as MdBlock.Quote
        assertEquals(MdBlock.Paragraph("kutipan penting"), quote.blocks.single())

        val math = MarkdownParser.parse(
            """
            $$
            E = mc^2
            $$
            """.trimIndent()
        ).single() as MdBlock.Math
        assertEquals("E = mc^2", math.latex)
    }

    @Test
    fun `blank input yields no blocks`() {
        assertTrue(MarkdownParser.parse("   \n\n  ").isEmpty())
    }
}
