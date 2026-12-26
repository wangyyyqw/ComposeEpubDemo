package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TableIntrinsicWidthTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val baseCss = "html,body,p,table,td {margin:0;padding:0} " +
        "body {font-family:monospace;font-size:16px;line-height:24px;text-align:left} " +
        "table {border-spacing:0} td {background:#ffeecc;vertical-align:top}"

    @Test
    fun 窄列扣除内边距后不足一字时居中文字仍留在格内() {
        val body = "<table border='1'><tr><td>第一张</td><td>1.平民</td><td>老爷</td></tr></table>"
        val css = "table{border-collapse:collapse;table-layout:fixed;width:132px}" +
            "td{font-size:33px;line-height:48px;padding:14px;text-align:center}"
        val result = render(body, css)
        assertSource(result, "第一张1.平民老爷")
        val page = result.pages.single()
        val cells = page.tableFlowLines.single().cells
        for (line in page.tableLines) {
            val text = line.textLayout.layoutInput.text.text
            val cell = cells[listOf("第一张", "1.平民", "老爷").indexOf(text)].rect
            assertTrue(line.rect.left >= cell.left && line.rect.right <= cell.right, "$text 越过格线")
            assertEquals(cell.center.x, line.rect.center.x, 1f, text)
        }
    }

    @Test
    fun `数字列最小宽保留实际小数且不会被原生整数约束拆行`() {
        val natural = render("<p>12</p>").pages.single().lines.single().rect.width
        val other = "文".repeat(40)
        val result = render("<table><tr><td>12</td><td>$other</td></tr></table>", "table{width:80px}")
        val first = result.pages.single().backgrounds.first().rect
        assertTrue(first.width >= natural - .001f && first.width < kotlin.math.ceil(natural))
        assertEquals("12", result.pages.single().tableLines.first().textLayout.layoutInput.text.text)
        assertEquals(2, result.pages.single().tableLines.first().layoutEnd)
        assertSource(result, "12$other")
    }

    @Test
    fun `自动表格不以紧急逐字换行代替西文词的最小宽`() {
        for (word in listOf("longword", "right/bottom", "AA\u00A0BB", "e\u0301clair")) {
            val natural = render("<p>$word</p>").pages.single().lines.single().rect.width
            val other = "a a a a a a a a a a a a a a a a"
            val result = render("<table><tr><td>$word</td><td>$other</td></tr></table>", "table {width:140px}")
            assertSource(result, word + other)
            val first = result.pages.single().backgrounds.first().rect
            assertTrue(first.width >= natural - .01f, "$word 的完整词宽必须保留")
            assertEquals(1, result.pages.single().tableLines.count { it.textLayout.layoutInput.text.text == word }, "$word：$first")
        }
    }

    @Test
    fun `nowrap与pre单元格以完整硬行作为最小宽`() {
        for ((mode, text, expectedLines) in listOf(
            Triple("nowrap", "AA BB CC", 1), Triple("pre", "AA  BB\nC", 2),
        )) {
            val natural = render("<p>$text</p>", "p {white-space:$mode}").pages.single().lines.maxOf { it.rect.width }
            val other = "a a a a a a a a a a a a a a a a"
            val result = render(
                "<table><tr><td class='keep'>$text</td><td>$other</td></tr></table>",
                "table {width:120px} .keep {white-space:$mode}",
            )
            assertSource(result, text + other)
            val first = result.pages.single().backgrounds.first().rect
            assertTrue(first.width >= natural - .01f, mode)
            assertEquals(expectedLines, result.pages.single().tableLines.count { it.textLayout.layoutInput.text.text == text })
        }
    }

    @Test
    fun `CJK仍逐字贡献最小宽而不是整句占满表格`() {
        val text = "天地玄黄宇宙洪荒"
        val natural = render("<p>$text</p>").pages.single().lines.single().rect.width
        val other = "a a a a a a a a a a a a a a a a"
        val result = render("<table><tr><td>$text</td><td>$other</td></tr></table>", "table {width:100px}")
        assertSource(result, text + other)
        val first = result.pages.single().backgrounds.first().rect
        assertTrue(first.width < natural - 1f)
        assertTrue(result.pages.single().tableLines.count { it.textLayout.layoutInput.text.text == text } > 1)
    }

    @Test
    fun `跨行内样式的完整词以真实字号测量且跨页来源不丢失`() {
        val word = "a<span style='font-size:24px'>WW</span>b"
        val natural = render("<p>$word</p>").pages.single().lines.single().rect.width
        val other = "a a a a a a a a a a a a a a a a"
        val rows = (0..5).joinToString("") { "<tr><td>$word</td><td>$other</td></tr>" }
        val result = render("<table>$rows</table><p>尾😀</p>", "table {width:120px}", height = 120)
        assertTrue(result.pages.size > 1)
        assertSource(result, ("aWWb" + other).repeat(6) + "尾😀")
        val cells = result.pages.flatMap { it.backgrounds }.filter { it.rect.left == 0f }
        assertTrue(cells.isNotEmpty())
        assertTrue(cells.all { it.rect.width >= natural - .01f }, "自然宽=$natural，单元格=${cells.map { it.rect }}")
        assertTrue(result.pages.flatMap { it.tableLines }.filter {
            it.textLayout.layoutInput.text.text == "aWWb"
        }.all { it.layoutStart == 0 && it.layoutEnd == 4 })
    }

    @Test
    fun `行内图在最小宽测量副本中保留占位宽与原始CFI`() {
        val other = "a a a a a a a a a a a a a a a a"
        val result = render(
            "<table><tr><td>AA<img src='mark.png'/>BB</td><td>$other</td></tr></table>",
            "table {width:100px} img {width:60px;height:14px}",
        )
        assertSource(result, "AA\uFFFCBB$other")
        val page = result.pages.single()
        assertTrue(page.backgrounds.first().rect.width >= 60f)
        val image = page.images.single()
        assertEquals(60f, image.rect.width, .01f)
        assertNotNull(ChapterCfiIndex(result.chapter).resolve(assertNotNull(image.cfi)))
    }

    @Test
    fun `自动跨列格的固有宽包含内部间距并保留图片命中`() {
        fun renderSpan(span: Int) = render(
            "<table><tr><td colspan='$span'>甲<img src='mark.png'/>乙</td></tr></table>",
            "table{border-collapse:separate;border-spacing:10px 0;background:blue} img{width:100px;height:14px}",
        )
        val naturalWidth = renderSpan(1).pages.single().tableFlowLines.single().cells.single().rect.width
        val result = renderSpan(2)
        assertSource(result, "甲\uFFFC乙")
        val page = result.pages.single()
        val cell = page.tableFlowLines.single().cells.single().rect
        val table = page.backgrounds.single { it.color == Color.Blue }.rect
        assertEquals(naturalWidth, cell.width, .01f)
        assertEquals(naturalWidth + 20f, table.width, .01f)
        assertEquals(10f, cell.left - table.left, .01f)
        assertEquals(10f, table.right - cell.right, .01f)
        val image = page.images.single()
        assertEquals(100f, image.rect.width, .01f)
        assertEquals(assertNotNull(image.cfi), page.hitTest(image.contentRect.center, ChapterCfiIndex(result.chapter))?.cfi)
    }

    @Test
    fun `长词固有宽度准备可取消且同一测量器随后正常分页`() {
        val text = "longword ".repeat(200).trimEnd()
        withEpubBook(progressBookEntries(listOf("<table><tr><td>$text</td></tr></table>"), baseCss)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter)
            var armed = false
            var checks = 0
            assertFailsWith<CancellationException> {
                paginateChapterWithCancellation(
                    chapter, styled, 320, 120, measurer,
                    fontFamilyFor = { armed = true; null },
                    checkCancellation = {
                        if (armed && ++checks == 80) throw CancellationException("取消固有宽度准备")
                    },
                )
            }
            assertEquals(80, checks)
            val pages = paginateChapter(chapter, styled, 320, 120, measurer, trimTextEdges = false)
            assertSource(Result(chapter, pages), text)
        }
    }

    private data class Result(val chapter: EpubChapter, val pages: List<ReaderPage>)

    private fun render(body: String, css: String = "", height: Int = 800): Result {
        var result: Result? = null
        withEpubBook(progressBookEntries(listOf(body), baseCss + css)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapter(
                chapter, styleChapter(chapter), 320, height, measurer, trimTextEdges = false,
                imageFor = { ImageBitmap(60, 14) },
            )
            result = Result(chapter, pages)
        }
        return assertNotNull(result)
    }

    private fun assertSource(result: Result, expected: String) {
        assertEquals(expected, result.pages.joinToString("") { it.sourceText })
        val cfi = ChapterCfiIndex(result.chapter)
        var offset = 0
        for (page in result.pages) {
            assertEquals(offset, page.firstOffset)
            offset = page.endOffset
            assertNotNull(cfi.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(cfi.resolve(assertNotNull(page.endCfi)))
            for (line in page.lines + page.tableLines) for (run in line.sourceRuns) {
                assertNotNull(cfi.resolve(assertNotNull(cfi.pointAt(run.domPath, run.domStart))))
                assertNotNull(cfi.resolve(assertNotNull(cfi.pointAt(run.domPath, run.domEnd))))
            }
        }
        assertEquals(expected.length, offset)
    }
}
