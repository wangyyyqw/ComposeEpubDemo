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
