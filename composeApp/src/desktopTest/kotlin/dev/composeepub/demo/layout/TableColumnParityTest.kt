package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals

class TableColumnParityTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 合并标题后按实际列汇总百分比且跨行占位不串列() {
        val rows = "<tr><th colspan='3'>标题</th></tr>" +
            "<tr><td rowspan='2' width='20%'>A</td><td width='30%'>B</td><td>C</td></tr>" +
            "<tr><td style='width:50%'>D</td><td>E</td></tr>"
        checkWidths(listOf(300f, 60f, 150f, 90f, 150f, 90f), widths(rows))
    }

    @Test
    fun 后续绝对宽度约束自动列且不覆盖列声明和固定布局() {
        val rows = "<tr><td width='60'>A</td><td>B</td></tr>" +
            "<tr><td style='width:120px'>C</td><td>D</td></tr>"
        checkWidths(listOf(120f, 180f, 120f, 180f), widths(rows))
        checkWidths(listOf(70f, 230f, 70f, 230f), widths("<colgroup><col width='70'/><col/></colgroup>$rows"))
        checkWidths(listOf(60f, 240f, 60f, 240f), widths(rows, "table-layout:fixed"))
    }

    @Test
    fun 自然表宽受后续定宽格约束且百分比按自然表宽求值() {
        val rows = "<tr><td colspan='2'>标题</td></tr>" +
            "<tr><td width='120'>A</td><td width='80'>B</td></tr>" +
            "<tr><td width='55%'>C</td><td>D</td></tr>"
        checkWidths(listOf(200f, 120f, 80f, 120f, 80f), widths(rows, "width:auto"))
    }

    private fun checkWidths(expected: List<Float>, actual: List<Float>) {
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) assertEquals(expected[i], actual[i], .01f, "第 ${i + 1} 格")
    }

    private fun widths(rows: String, extra: String = ""): List<Float> {
        val css = "html,body,table,th,td{padding:0;margin:0;border:none}" +
            "table{width:300px;border-collapse:collapse;$extra}"
        var result = emptyList<Float>()
        withEpubBook(progressBookEntries(listOf("<table>$rows</table>"), css)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapter(chapter, styleChapter(chapter), 360, 500, measurer, trimTextEdges = false)
            result = pages.single().tableFlowLines.single().cells.map { it.rect.width }
        }
        return result
    }
}
