package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 浮动章节后段的自然换页保留真实块首段距，段内续页不再重复。 */
class FloatPageBoundaryMarginTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val text = "A\nBC\nD\nE"

    @Test
    fun `浮动已离开当前页后自然换页仍保留段距且绘制命中共用来源几何`() {
        for (trim in listOf(true, false)) {
            render("<div class='float'></div>", trim = trim) { chapter, pages ->
                assertEquals(3, pages.size)
                assertEquals(listOf("A\nB", "C\nD\n", "E"), pages.map { it.sourceText })
                assertEquals(13f, pages[1].lines.first().rect.top, .001f)
                assertEquals(0f, pages[2].lines.first().rect.top, .001f)
                assertSourceAndHit(chapter, pages)
            }
        }
    }

    @Test
    fun `无浮动和隐藏浮动继续使用既有关闭裁边时的普通页首段距`() {
        for (prefix in listOf("", "<div style='display:none'><div class='float'></div></div>")) {
            render(prefix, trim = false) { chapter, pages ->
                assertEquals(2, pages.size)
                assertEquals(0f, pages[1].lines.first().rect.top, .001f)
                assertSourceAndHit(chapter, pages)
            }
        }
    }

    @Test
    fun `作者强制断页清除上一段未消费段距`() {
        render("<div class='float'></div>", trim = true, nextStyle = "break-before:page") { chapter, pages ->
            assertEquals(2, pages.size)
            assertEquals(0f, pages[1].lines.first().rect.top, .001f)
            assertSourceAndHit(chapter, pages)
        }
    }

    private fun render(prefix: String, trim: Boolean, nextStyle: String = "",
        check: (dev.composeepub.demo.epub.EpubChapter, List<ReaderPage>) -> Unit) {
        val body = "$prefix<p>A<br/>B</p><p style='$nextStyle'>C<br/>D<br/>E</p>"
        val css = "html,body,p,div{margin:0;padding:0}body{font-size:16px;line-height:20px}" +
            "p{margin-bottom:13px}.float{float:left;width:1px;height:1px}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), 320, 65, measurer,
                fontFamilyFor = { FontFamily.Monospace }, trimTextEdges = trim)
            check(chapter, pages)
        }
    }

    private fun assertSourceAndHit(chapter: dev.composeepub.demo.epub.EpubChapter, pages: List<ReaderPage>) {
        assertEquals(text, pages.joinToString("") { it.sourceText })
        val index = ChapterCfiIndex(chapter)
        for (page in pages) {
            assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(index.resolve(assertNotNull(page.endCfi)))
            for (line in page.lines) {
                val glyph = page.boundsForRange(line.firstOffset, line.firstOffset + 1).first()
                val hit = assertNotNull(page.hitTest(glyph.center, index))
                assertTrue(hit.offset in line.firstOffset until line.endOffset)
                assertNotNull(index.resolve(assertNotNull(hit.cfi)))
            }
        }
        pages.zipWithNext().forEach { (a, b) -> assertEquals(a.endOffset, b.firstOffset) }
    }
}
