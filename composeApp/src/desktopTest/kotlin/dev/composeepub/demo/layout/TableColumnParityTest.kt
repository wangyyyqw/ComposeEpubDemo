package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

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
    fun 冻结表格样式按首行定固定列并让自动列响应后续强宽内容() {
        val longWord = "W".repeat(30)
        val rows = "<tr><td class='w'>固定宽40%</td><td>短</td></tr>" +
            "<tr><td class='w'>$longWord</td><td>后续窄格</td></tr>"
        val cellCss = "td{border:1px solid #666;padding:2px 4px}.w{width:40%}"
        val fixed = widths(rows, "width:100%;font:13px monospace;table-layout:fixed;" +
            "border-collapse:separate;border-spacing:4px 6px", cellCss)
        val auto = widths(rows, "width:100%;font:13px monospace;table-layout:auto;border-collapse:collapse", cellCss)
        val naturalWordWidth = naturalWidth(longWord)

        assertEquals(4, fixed.size)
        // 360px 表宽减去 3 个 4px 横向间距；首格 40% 的内容宽再加 10px padding/border。
        val fixedFirstColumn = (360f - 3 * 4f) * .4f + 10f
        assertEquals(fixedFirstColumn, fixed[0], .1f)
        assertEquals(360f - 3 * 4f - fixedFirstColumn, fixed[1], .1f)
        assertEquals(fixed[0], fixed[2], .01f, "固定布局后续行的长词不得改列宽")
        assertEquals(fixed[1], fixed[3], .01f)

        assertTrue(auto[2] > fixed[0] + 10f,
            "auto 应受后续行的强宽内容约束，fixed=${fixed[0]} auto=${auto[2]}")
        assertTrue(auto[2] >= naturalWordWidth + 8f,
            "自动列必须容纳独立测得的长词宽度 $naturalWordWidth 与水平 padding")
        assertEquals(auto[0], auto[2], .01f, "自动表格列宽须在所有行保持一致")
        assertEquals(auto[1], auto[3], .01f)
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

    private fun widths(rows: String, extra: String = "", cellCss: String = ""): List<Float> {
        val css = "html,body,table,th,td{padding:0;margin:0;border:none}" +
            "table{width:300px;border-collapse:collapse;$extra}$cellCss"
        var result = emptyList<Float>()
        withEpubBook(progressBookEntries(listOf("<table>$rows</table>"), css)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapter(chapter, styleChapter(chapter), 360, 500, measurer, trimTextEdges = false)
            result = pages.single().tableFlowLines.single().cells.map { it.rect.width }
        }
        return result
    }

    private fun naturalWidth(text: String): Float {
        var result = 0f
        withEpubBook(progressBookEntries(listOf("<p class='probe'>$text</p>"),
            "html,body,p{margin:0;padding:0}body{font-family:monospace;font-size:17px}" +
                "p.probe{font:13px monospace;white-space:nowrap}")) { book ->
            val chapter = book.loadChapter(0)
            result = paginateChapter(chapter, styleChapter(chapter), 360, 500, measurer,
                trimTextEdges = false).single().lines.single().rect.width
        }
        return result
    }
}
