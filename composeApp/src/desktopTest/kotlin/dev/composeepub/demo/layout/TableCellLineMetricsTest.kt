package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 冻结 Flutter 的格根 strut 与跨块分隔字体盒，经正式 EPUB 分页共同验证。 */
class TableCellLineMetricsTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `块字号变化保留格根strut和下一块分隔的字体上下沿`() {
        for ((size, height) in listOf(18 to 36, 20 to 40, 30 to 60)) {
            val css = "td{font:${size}px monospace;line-height:${height}px}.small{font-size:${size / 2}px}"
            val inline = page("A<span class='small'>x</span>", css).second.tableLines.single()
            val blocks = page("A<div class='small'>x</div>", css).second.tableLines
            assertEquals(2, blocks.size)
            blocks.forEach { assertEquals(inline.rect.height, it.rect.height) }
            assertEquals(inline.baseline - inline.rect.top, blocks[1].baseline - blocks[1].rect.top)
            assertEquals(blocks[0].rect.bottom, blocks[1].rect.top)
        }
    }

    @Test
    fun `不同块字号的真实行框基线与冻结表格一致`() {
        val (_, page) = page(
            "前<ruby>𠮷<rt style='display:block'>😀中</rt>後" +
                "<rp style='display:block'>[</rp>尾<rt>note</rt></ruby>末",
            "td{font:20px monospace;line-height:40px}rt,rtc{font-size:10px}",
        )
        val lines = page.tableLines
        assertEquals(listOf(44f, 44f, 40f, 40f, 40f), lines.map { it.rect.height })
        assertEquals(listOf(0f, 44f, 88f, 128f, 168f), lines.map { it.rect.top })
        lines.zip(listOf(27.55859375f, 71.55859375f, 115.55859375f, 155.55859375f, 195.55859375f))
            .forEach { (line, baseline) -> assertEquals(baseline, line.baseline, .001f) }
    }

    @Test
    fun `分隔字体盒保留UTF16锚点与真实DOM的CFI命中`() {
        val (chapter, page) = page(
            "前<ruby>𠮷<rt style='display:block'>😀中</rt>後" +
                "<rp style='display:block'>[</rp>尾<rt>note</rt></ruby>末",
            "td{font:20px monospace;line-height:40px}rt,rtc{font-size:10px}",
        )
        assertEquals("前𠮷\n😀中\n後\n[\n尾末", page.sourceText)
        assertEquals(14, page.endOffset)
        val cfi = ChapterCfiIndex(chapter)
        for (line in page.tableLines) for (run in line.sourceRuns) {
            val bounds = page.boundsForRange(run.firstOffset, run.endOffset)
            val hit = assertNotNull(page.hitTest(bounds.first().center, cfi))
            assertEquals(hit.point, cfi.resolve(assertNotNull(hit.cfi)))
            assertTrue(hit.offset in run.firstOffset until run.endOffset)
            assertTrue(bounds.all { it.intersect(line.rect) == it })
        }
        val separators = page.tableLines.flatMap { it.sourceMarkers }.filter { it.domPath == null }
        assertEquals(listOf(3, 7, 9, 11), separators.map { it.firstOffset })
        separators.forEach {
            assertEquals(it.firstOffset + 1, it.endOffset)
            assertTrue(page.boundsForRange(it.firstOffset, it.endOffset).isEmpty())
        }
    }

    private fun page(content: String, css: String): Pair<EpubChapter, ReaderPage> {
        var result: Pair<EpubChapter, ReaderPage>? = null
        val reset = "html,body,p,div,table,td{margin:0;padding:0}table{border-spacing:0}"
        withEpubBook(progressBookEntries(listOf("<table><tr><td>$content</td></tr></table>"), reset + css)) { book ->
            val chapter = book.loadChapter(0)
            val page = paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), 240, 400,
                measurer, trimTextEdges = false).single()
            result = chapter to page
        }
        return assertNotNull(result)
    }
}
