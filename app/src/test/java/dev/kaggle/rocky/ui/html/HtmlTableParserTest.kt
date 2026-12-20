package dev.kaggle.rocky.ui.html

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HtmlTableParserTest {

    @Test
    fun `parses pandas style table`() {
        val html = """
            <div>
            <style scoped> .dataframe tbody tr th { vertical-align: top; } </style>
            <table border="1" class="dataframe">
              <thead>
                <tr style="text-align: right;">
                  <th></th>
                  <th>passengerId</th>
                  <th>survived</th>
                </tr>
              </thead>
              <tbody>
                <tr>
                  <th>0</th>
                  <td>892</td>
                  <td>0</td>
                </tr>
                <tr>
                  <th>1</th>
                  <td>893</td>
                  <td>1</td>
                </tr>
              </tbody>
            </table>
            </div>
        """.trimIndent()

        val parsed = HtmlTableParser.parse(html)!!
        assertEquals(listOf("", "passengerId", "survived"), parsed.header)
        assertEquals(listOf(listOf("0", "892", "0"), listOf("1", "893", "1")), parsed.rows)
    }

    @Test
    fun `decodes entities tags and line breaks`() {
        val html = "<table><tr><th>A &amp; B</th><th>&lt;C&gt;</th></tr>" +
            "<tr><td>baris 1<br>baris 2</td><td>&#x1F600; &#46; &nbsp;ok</td></tr></table>"
        val parsed = HtmlTableParser.parse(html)!!
        assertEquals(listOf("A & B", "<C>"), parsed.header)
        assertEquals(listOf("baris 1\nbaris 2", "\uD83D\uDE00 .  ok"), parsed.rows.single())
    }

    @Test
    fun `returns null when there is no table`() {
        assertNull(HtmlTableParser.parse("<div class='plotly-graph-div'></div>"))
        assertNull(HtmlTableParser.parse("<table></table>"))
    }
}
