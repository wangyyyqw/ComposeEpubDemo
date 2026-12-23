package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.ApplicationFontAsset
import dev.composeepub.demo.ui.ApplicationFontSupply
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import okio.ByteString.Companion.toByteString

class TableCalculationPaginationTest {
    @Test
    fun 满宽表格默认包含左右边框并尊重作者显式盒模型() {
        val body = "<table><tr><td>甲</td><td>乙</td></tr></table>"
        for ((sizing, right) in listOf("" to 320f, "box-sizing:content-box" to 322f)) {
            val css = "table{width:100%;margin:0 auto;border-collapse:collapse;border:1px solid black;$sizing}"
            render(body, css, "甲乙") { _, pages ->
                val frame = pages.single().borders.single { !it.tableCell }
                assertEquals(0f, frame.rect.left, .01f)
                assertEquals(right, frame.rect.right, .01f)
                assertEquals(right - 1f, cells(pages).maxOf { it.right }, .01f)
            }
        }
    }

    @Test
    fun 折叠表格末列与外框共用右边线且保留列间线() {
        val body = "<table><tr><td>甲</td><td>乙</td></tr></table>"
        val css = "table{width:100%;border-collapse:collapse;border:1px solid #333;border-top-width:2px}" +
            "td{border-right:1px solid #555;border-top:1px solid #555}"
        render(body, css, "甲乙") { _, pages ->
            val borders = pages.single().borders.filter { it.tableCell }
            assertEquals(320f, borders.last().rect.right, .01f)
            assertEquals(borders.last().rect.left, borders.first().rect.right, .01f)
            assertEquals(0f, borders.first().sides.top.effectiveWidth)
        }
    }

    @Test
    fun `表宽calc及百分比只按真实父盒求值一次`() {
        for ((width, expected) in listOf("calc(75% - 20px)" to 220f, "75%" to 240f)) {
            render("<table><tr><td>甲😀</td><td>乙</td></tr></table>", "table {width:$width}", "甲😀乙") { _, pages ->
                assertEquals(expected, cells(pages).maxOf { it.right }, .01f, width)
            }
        }
        render("<div class='parent'><table><tr><td>甲😀</td><td>乙</td></tr></table></div>",
            ".parent {width:calc(100% - 40px)} table {width:calc(50% + 20px)}", "甲😀乙") { _, pages ->
            assertEquals(160f, cells(pages).maxOf { it.right }, .01f)
        }
    }

    @Test
    fun `自动布局列calc以已求值的表内容宽为百分比基准`() {
        render("""
            <table><colgroup><col style='width:calc(25% + 10px)'/><col/></colgroup>
              <tr><td>甲😀</td><td>乙</td></tr><tr><td>丙</td><td>丁</td></tr>
            </table>
        """.trimIndent(), "table {width:75%}", "甲😀乙丙丁") { _, pages ->
            assertEquals(listOf(70f, 170f, 70f, 170f), cells(pages).map { it.width })
        }
    }

    @Test
    fun `自动布局首行格宽calc补未声明列且col声明优先`() {
        for ((column, expected) in listOf("" to 100f,
            "<colgroup><col style='width:calc(25% + 10px)'/><col/></colgroup>" to 70f)) {
            render("""
                <table>$column<tr><td style='width:calc(50% - 20px)'>甲😀</td><td>乙</td></tr>
                  <tr><td style='width:200px'>丙</td><td>丁</td></tr>
                </table>
            """.trimIndent(), "table {width:75%}", "甲😀乙丙丁") { _, pages ->
                assertEquals(expected, cells(pages).first().width, .01f)
                assertEquals(expected, cells(pages)[2].width, .01f, "后续行不能重写列声明")
                assertEquals(240f, cells(pages).maxOf { it.right }, .01f)
            }
        }
    }

    @Test
    fun `首行跨列声明仅约束起始列且来源和合并区域保留`() {
        render("""
            <table><tr><td colspan='2' style='width:calc(50% - 20px)'>合😀</td><td>末</td></tr>
              <tr><td>甲</td><td>乙</td><td>丙</td></tr>
            </table>
        """.trimIndent(), "table {width:240px}", "合😀末甲乙丙") { _, pages ->
            val rects = cells(pages)
            assertEquals(100f, rects[2].width, .01f)
            assertEquals(rects[2].width + rects[3].width, rects[0].width, .01f)
            assertEquals(rects[0].right, rects[1].left, .01f)
        }
    }

    @Test
    fun `固定列calc按扣除间距后的表宽求值并保持跨页表头与原文`() {
        val value = "甲".repeat(36) + "😀"
        val rows = (0..5).joinToString("") { "<tr><td>$value</td><td>乙$it</td></tr>" }
        render("""
            <table><colgroup><col style='width:calc(50% - 10px)'/><col/></colgroup>
              <thead><tr><th style='width:999px'>列甲</th><th>列乙</th></tr></thead>
              <tbody>$rows</tbody>
            </table>
        """.trimIndent(), """
            table {width:calc(75% - 20px);table-layout:fixed;border-spacing:4px}
            td,th {padding:2px;border:1px solid black}
        """.trimIndent(), "列甲列乙" + (0..5).joinToString("") { value + "乙$it" }, height = 90) { _, pages ->
            assertTrue(pages.size > 1)
            val rects = cells(pages)
            assertEquals(setOf(4.5f to 99.75f, 108.75f to 106.75f), rects.map { it.left to it.width }.toSet())
            assertEquals(220f, rects.maxOf { it.right } + 4.5f, .01f)
            assertTrue(pages.drop(1).all { page -> page.textSlices.any { it.layout.layoutInput.text.text == "列甲" } })
        }
    }

    @Test
    fun `固定列百分比与等价calc使用同一可分配宽`() {
        val widths = mutableListOf<List<Float>>()
        for (width in listOf("50%", "calc(50%)")) {
            render("<table><colgroup><col style='width:$width'/><col/></colgroup><tr><td>甲😀</td><td>乙</td></tr></table>",
                "table {width:220px;table-layout:fixed;border-spacing:4px} td {padding:2px;border:1px solid black}",
                "甲😀乙") { _, pages -> widths += cells(pages).map { it.width } }
        }
        assertEquals(listOf(109.75f, 96.75f), widths[0])
        assertEquals(widths[0], widths[1])
    }

    @Test
    fun `合并边框半宽仅参与网格测量而文字按整边框定位`() {
        render("<table><tr><td>甲😀</td></tr></table>", """
            table {width:160px;border-collapse:collapse}
            td {font-size:16px;line-height:27.2px;padding:6.4px 9.6px;border:1px solid black}
        """.trimIndent(), "甲😀") { _, pages ->
            val line = pages.single().tableLines.first()
            assertEquals(11.8f, line.layoutOrigin.x, .01f)
            assertEquals(8.2f, line.rect.top, .01f)
            assertEquals(15.4f, cells(pages).single().height - line.rect.height, .01f,
                "emoji可抬高真实行框，但网格内缩仍只含半条合并边框")
        }
    }

    private fun cells(pages: List<ReaderPage>): List<Rect> = pages.flatMap { page -> page.backgrounds.map { it.rect } }

    private fun render(
        body: String, css: String, expected: String, height: Int = 812,
        test: (EpubChapter, List<ReaderPage>) -> Unit,
    ) {
        val base = "html,body,p,table,td,th {margin:0;padding:0} table {border-spacing:0} " +
            "td,th {background:white;font-size:8px;line-height:12px;text-align:left;vertical-align:top}"
        withEpubBook(progressBookEntries(listOf(body), base + css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseFontSize = 16f, baseLineHeight = null,
                readerStyle = CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.6f), loadResource = book::readResource)
            val bytes = syntheticTrueTypeFont()
            val supply = ApplicationFontSupply(listOf(400, 700).map { weight ->
                ApplicationFontAsset("probe-$weight.ttf", "builtin_song", weight, FontStyle.Normal,
                    bytes.size.toLong(), bytes.toByteString().sha256().hex())
            }) { bytes }
            val platform = desktopReaderFontPlatform(supply)
            val resolver = platform.createResolver()
            val fonts = platform.bookFonts(lazyOf(resolver))
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                val pages = paginateChapter(chapter, styled.root, 320, height,
                    TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr), fontFamilyFor = lease.resolve, trimTextEdges = true)
                assertSource(chapter, pages, expected)
                test(chapter, pages)
            } finally { lease.close(); fonts.close() }
        }
    }

    private fun assertSource(chapter: EpubChapter, pages: List<ReaderPage>, expected: String) {
        assertEquals(expected, pages.joinToString("") { it.sourceText })
        val index = ChapterCfiIndex(chapter)
        var offset = 0
        for (page in pages) {
            assertEquals(offset, page.firstOffset)
            offset = page.endOffset
            assertNotNull(index.resolve(assertNotNull(page.firstCfi, "页首 $offset，原文 ${page.sourceText}")))
            assertNotNull(index.resolve(assertNotNull(page.endCfi, "页末 $offset，原文 ${page.sourceText}")))
            for (line in page.lines + page.tableLines) for (run in line.sourceRuns) {
                assertNotNull(index.resolve(assertNotNull(index.pointAt(run.domPath, run.domStart))))
                assertNotNull(index.resolve(assertNotNull(index.pointAt(run.domPath, run.domEnd))))
            }
        }
        assertEquals(expected.length, offset)
    }
}
