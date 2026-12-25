package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TablePageFlowRegressionTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val css = "html,body,table,p,td,th{margin:0;padding:0;font-size:16px;line-height:20px}" +
        "table{width:240px;table-layout:fixed;border-collapse:collapse}td,th{padding:4px;vertical-align:middle}"

    @Test
    fun 表格属性生成的折叠格线逐页闭合且合并表头只画一条分隔线() {
        val head = "<tr><th style='color:#ff002d' colspan='2'>标题</th></tr>"
        val lines = (1..19).joinToString("<br/>") { "A$it" }
        checkFlow("<table border='1'><tbody>$head<tr><td>甲</td><td>$lines</td></tr></tbody></table>") { pages ->
            assertTrue(pages.size >= 3)
            for ((index, page) in pages.withIndex()) {
                val frame = page.borders.single { !it.tableCell }
                assertTrue(frame.clone)
                val cells = page.borders.filter { it.tableCell }
                val (left, right) = cells.takeLast(2)
                assertEquals(1f, left.sides.right.effectiveWidth + right.sides.left.effectiveWidth)
                assertEquals(frame.rect.top, cells.first().rect.top, .01f)
                assertEquals(frame.rect.bottom, right.rect.bottom, .01f)
                if (index == 0) {
                    assertEquals(1f, cells.first().sides.bottom.effectiveWidth + left.sides.top.effectiveWidth)
                    assertEquals(1f, cells.first().sides.bottom.effectiveWidth + right.sides.top.effectiveWidth)
                }
            }
        }
    }

    @Test
    fun 左右同时跨行的合并格在续页与中间列共用竖线() {
        val rows = "<tr><td rowspan='9'>左</td><td>甲</td><td rowspan='9'>右</td></tr>" +
            "<tr><td>乙</td></tr>".repeat(8)
        checkFlow("<table border='1'>$rows</table>") { pages ->
            assertTrue(pages.size > 1)
            for (page in pages) {
                val cells = page.borders.filter { it.tableCell }
                val left = cells.minBy { it.rect.left }
                val right = cells.maxBy { it.rect.right }
                for (middle in cells.filter { it !== left && it !== right }) {
                    assertEquals(1f, left.sides.right.effectiveWidth + middle.sides.left.effectiveWidth)
                    assertEquals(1f, middle.sides.right.effectiveWidth + right.sides.left.effectiveWidth)
                }
            }
        }
    }

    @Test
    fun 无边框内表不沿用外表的格线() {
        checkFlow("<table border='1'><tr><td><table><tr><td>内表</td></tr></table></td></tr></table>") { pages ->
            assertEquals(1, pages.single().borders.count { it.tableCell })
        }
    }

    @Test
    fun 同一行跨页时普通短格按本页可见高度居中且只出现一次() {
        val lines = (1..17).joinToString("<br/>") { "A$it" }
        checkFlow("<table><tr><td>短格</td><td>$lines</td></tr></table>") { pages ->
            val label = pages.flatMap { it.tableLines }.single { it.textLayout.layoutInput.text.text == "短格" }
            val first = pages.first().tableFlowLines.single().cells.first()
            assertEquals(first.rect.center.y, label.rect.center.y, .01f)
        }
    }

    @Test
    fun 跨页表框贴着每页实际格位封边且不叠加折叠细线() {
        val rows = "<tr><td style='border:.5px solid black'>甲</td></tr>".repeat(10)
        checkFlow("<table style='border:1px solid black'>$rows</table>") { pages ->
            assertTrue(pages.size >= 3)
            for (page in pages) {
                val frame = page.borders.single { !it.tableCell }
                val cells = page.tableFlowLines.single().cells
                assertTrue(frame.clone)
                assertEquals(frame.rect.top + 1f, cells.first().rect.top, .01f)
                assertEquals(cells.last().rect.bottom + 1f, frame.rect.bottom, .01f)
                assertTrue(frame.rect.bottom <= page.viewportHeight)
                val borders = page.borders.filter { it.tableCell }
                assertEquals(0f, borders.first().sides.top.effectiveWidth)
                assertEquals(0f, borders.last().sides.bottom.effectiveWidth)
                assertEquals(.5f, borders[0].sides.bottom.effectiveWidth + borders[1].sides.top.effectiveWidth)
            }
        }
    }

    @Test
    fun 单元格独立跨页时逐页封边且保留显式切片() {
        val lines = (1..17).joinToString("<br/>") { "A$it" }
        for (rule in listOf("", "box-decoration-break:slice", "-webkit-box-decoration-break:slice")) {
            val frame = if (rule.isEmpty()) "" else "border:2px solid black;"
            val body = "<table style='$frame$rule'><tr><td style='border:1px solid black'>$lines</td></tr></table>"
            checkFlow(body) { pages ->
                assertTrue(pages.size >= 3)
                for ((index, page) in pages.withIndex()) {
                    assertEquals(if (rule.isEmpty()) 1 else 2, page.borders.size)
                    for (border in page.borders) {
                        assertEquals(rule.isEmpty(), border.clone)
                        assertEquals(index == 0, border.starts)
                        assertEquals(index == pages.lastIndex, border.ends)
                    }
                }
            }
        }
    }

    @Test
    fun 重复表头与跨行跨列单元格共用细线且页首页尾保留外框() {
        val cell = "style='border:.5px solid black'"
        val rows = "<tr><th rowspan='8' $cell>题</th><td $cell>甲</td></tr>" +
            "<tr><td $cell>乙</td></tr>".repeat(7)
        val head = "<thead><tr><th colspan='2' $cell>表头</th></tr></thead>"
        checkFlow("<table style='border:1px solid black'>$head<tbody>$rows</tbody></table>") { pages ->
            assertTrue(pages.size > 1)
            for (page in pages) {
                val frame = page.borders.single { !it.tableCell }
                val borders = page.borders.filter { it.tableCell }
                assertTrue(frame.clone)
                assertEquals(.5f, borders.first().sides.bottom.effectiveWidth)
                assertEquals(.5f, borders[1].sides.right.effectiveWidth)
                assertTrue(borders.all { it.sides.top.effectiveWidth == 0f && it.sides.left.effectiveWidth == 0f })
                assertEquals(0f, borders[1].sides.bottom.effectiveWidth)
                assertEquals(0f, borders.last().sides.bottom.effectiveWidth)
            }
        }
    }

    @Test
    fun 跨页合并格短标题按本页可见高度居中且只出现一次() {
        val rows = "<tr><th rowspan='8'>题</th><td>甲</td></tr>" + "<tr><td>乙</td></tr>".repeat(7)
        checkFlow("<table>$rows</table>") { pages ->
            val title = pages.flatMap { it.tableLines }.single { it.textLayout.layoutInput.text.text == "题" }
            val first = pages.first().tableFlowLines.single().cells.first()
            assertEquals(first.rect.center.y, title.rect.center.y, .01f)
        }
    }

    @Test
    fun 试排表格时先为续页底部内边距留位() {
        val rows = "<tr><td>A</td></tr>".repeat(10)
        val body = "<p>前文</p><div style='padding-bottom:20px;box-decoration-break:clone'>" +
            "<table>$rows</table></div>"
        checkFlow(body) { pages ->
            assertEquals("前文AAA", pages.first().sourceText)
            assertTrue(pages.all { page -> page.tableLines.all { it.rect.bottom <= 124f } })
        }
    }

    @Test
    fun 面板跨页背景与边框使用相同圆角() {
        val rows = "<tr><td>A</td></tr>".repeat(14)
        for (mode in listOf("clone", "slice")) {
            val body = "<div style='background:blue;border:1px solid;border-radius:16px;box-decoration-break:$mode'>" +
                "<table>$rows</table></div>"
            checkFlow(body) { pages ->
                assertTrue(pages.size >= 3)
                pages.forEachIndexed { index, page ->
                    val box = assertNotNull(page.backgrounds.single().backgroundBox)
                    assertEquals(mode == "clone" || index == 0, box.starts)
                    assertEquals(mode == "clone" || index == pages.lastIndex, box.ends)
                }
            }
        }
    }

    @Test
    fun 长行续完后下一短行的底色与文字一起换页() {
        val lines = (1..11).joinToString("<br/>") { "A$it" }
        val body = "<table><tr><td>$lines</td></tr>" +
            "<tr style='background:blue'><td style='line-height:40px'>标题</td></tr></table>"
        checkFlow(body) { pages ->
            assertEquals(3, pages.size)
            assertEquals("标题", pages.last().sourceText)
            assertEquals(listOf(1, 1, 1), pages.map { page -> page.tableFlowLines.single().cells.size })
        }
    }

    @Test
    fun 超高单行利用前页余高且表头只重复绘制() {
        val text = List(27) { "A$it" }
        val body = "<p>引</p><table><thead><tr><th>头</th></tr></thead>" +
            "<tbody><tr><td>${text.joinToString("<br/>")}</td></tr></tbody></table><p>尾</p>"
        checkFlow(body) { pages ->
            assertTrue(pages.size >= 5)
            assertTrue("A0" in pages.first().sourceText)
            assertEquals(text, tokens(pages, "A"))
            for (page in pages.filter { it.tableLines.isNotEmpty() }) {
                assertTrue(page.textSlices.any { it.layout.layoutInput.text.text == "头" })
            }
        }
    }

    @Test
    fun 合并格和相邻长格独立续排且每行来源唯一() {
        val left = List(36) { "S$it" }
        val right = List(49) { "B$it" }
        val body = "<p>引</p><table><tr><td rowspan='2'>${left.joinToString("<br/>")}</td>" +
            "<td>短格</td></tr><tr><td>${right.joinToString("<br/>")}</td></tr></table><p>尾</p>"
        checkFlow(body) { pages ->
            assertTrue(pages.size > 3)
            assertTrue("S0" in pages.first().sourceText)
            assertEquals(left, tokens(pages, "S"))
            assertEquals(right, tokens(pages, "B"))
        }
    }

    @Test
    fun 跨行格只有一行文字也不得按页裁成两半() {
        val rows = (0..3).joinToString("") { n ->
            val span = if (n == 0) "<td rowspan='4'>S0</td>" else ""
            "<tr>$span<td style='height:55px'>R$n</td></tr>"
        }
        checkFlow("<table>$rows</table>") { pages ->
            assertEquals(2, pages.size)
            assertEquals(listOf("S0"), tokens(pages, "S"))
        }
    }

    @Test
    fun 内嵌单元格续排不插入额外原文分隔() {
        val rows = (0..10).joinToString("") { "<tr><td>N$it</td></tr>" }
        val body = "<table><tr><td>前<table>$rows</table>后</td></tr></table>"
        checkFlow(body) { pages ->
            assertTrue(pages.size > 1)
            assertEquals((0..10).map { "N$it" }, tokens(pages, "N"))
        }
    }

    @Test
    fun 重复容器边框压缩可用高度时单个超高行仍须推进() {
        val body = "<div style='box-decoration-break:clone;border-top:10px solid black'>" +
            "<table><tr><td style='line-height:40px;padding:2px'>A0<br/>A1<br/>A2</td></tr></table></div>"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, baseLineHeight = null)
            var checks = 0
            val pages = paginateChapterWithCancellation(chapter, styled, 240, 44, measurer,
                trimTextEdges = false, checkCancellation = { check(++checks < 100000) })
            assertEquals(listOf("A0", "A1", "A2"), tokens(pages, "A"))
            assertEquals(ChapterTextCoordinates(chapter, styled).text, pages.joinToString("") { it.sourceText })
            assertTrue(pages.size <= 5)
        }
    }

    private fun tokens(pages: List<ReaderPage>, prefix: String) = pages.flatMap { it.tableLines }.mapNotNull {
        val text = it.textLayout.layoutInput.text.text.substring(it.layoutStart, it.layoutEnd).trim()
        text.takeIf { it.startsWith(prefix) }
    }

    private fun checkFlow(body: String, verify: (List<ReaderPage>) -> Unit) {
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, baseLineHeight = null)
            val pages = paginateChapter(chapter, styled, 240, 144, measurer, trimTextEdges = false)
            verify(pages)
            val coordinates = ChapterTextCoordinates(chapter, styled)
            assertEquals(coordinates.text, pages.joinToString("") { it.sourceText })
            val index = ChapterPageIndex(chapter, pages)
            val cfis = ChapterCfiIndex(chapter)
            pages.zipWithNext().forEach { (a, b) -> assertEquals(a.endOffset, b.firstOffset) }
            pages.forEachIndexed { ordinal, page ->
                assertEquals(page.sourceText.length, page.endOffset - page.firstOffset)
                for (line in page.tableLines) {
                    assertTrue(line.rect.top >= -.01f && line.rect.bottom <= page.viewportHeight + .01f)
                    for (run in line.sourceRuns) {
                        val cfi = assertNotNull(cfis.pointAt(run.domPath, run.domStart))
                        assertEquals(ordinal, index.pageForCfi(cfi))
                    }
                }
            }
        }
    }
}
