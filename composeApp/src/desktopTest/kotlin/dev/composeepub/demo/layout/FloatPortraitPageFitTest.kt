package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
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

/** 真实浮动章节按完整行盒判定页底，段落续页共用绘制、命中和CFI。 */
class FloatPortraitPageFitTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val first = (1..12).map { "A$it" }
    private val second = (1..8).map { "B$it" }
    private val text = first.joinToString("\n") + second.joinToString("\n")

    @Test
    fun `浮动已离开当前页后超过页底两像素的完整行移至下一页`() {
        for (trim in listOf(true, false)) {
            render("<div class='float'></div>", trim) { chapter, pages ->
                assertEquals(2, pages.size)
                assertEquals(listOf(19, 1), pages.map { it.lines.size })
                assertEquals(text.indexOf("B8"), pages[0].endOffset)
                assertEquals("B8", pages[1].sourceText)
                assertTrue(pages[0].lines.last().rect.bottom <= 600f)
                assertEquals(0f, pages[1].lines.first().rect.top, .001f)
                assertSourcesAndHit(chapter, pages)
            }
        }
    }

    @Test
    fun `普通章节及隐藏浮动仍保留既有两像素换页余量`() {
        for (prefix in listOf("", "<div style='display:none'><div class='float'></div></div>")) {
            render(prefix, false) { chapter, pages ->
                assertEquals(1, pages.size)
                assertEquals(20, pages.single().lines.size)
                assertEquals(602f, pages.single().lines.last().rect.bottom, .001f)
                assertSourcesAndHit(chapter, pages)
            }
        }
    }

    @Test
    fun `完整行盒恰好落在页底时浮动章节不提前换页`() {
        render("<div class='float'></div>", false, "p{line-height:29px;margin-bottom:9px}#first{margin-top:11px}") { chapter, pages ->
            assertEquals(1, pages.size)
            assertEquals(20, pages.single().lines.size)
            assertEquals(600f, pages.single().lines.last().rect.bottom, .001f)
            assertSourcesAndHit(chapter, pages)
        }
    }

    @Test
    fun `正文之后的浮动也使先前页面采用完整行盒边界`() {
        render("", false, suffix = "<div class='float'></div>") { chapter, pages ->
            assertEquals(2, pages.size)
            assertEquals(listOf(19, 1), pages.map { it.lines.size })
            assertEquals(text.indexOf("B8"), pages[0].endOffset)
            assertSourcesAndHit(chapter, pages)
        }
    }

    private fun render(prefix: String, trim: Boolean, extraCss: String = "", suffix: String = "", check: (EpubChapter, List<ReaderPage>) -> Unit) {
        val body = "$prefix<p id='first'>${first.joinToString("<br/>")}</p><p>${second.joinToString("<br/>")}</p>$suffix"
        val css = "html,body,p,div{margin:0;padding:0}body{font-size:16px;line-height:28.8px}" +
            "p{margin-bottom:13px}#first{margin-top:13px}.float{float:left;width:1px;height:1px}$extraCss"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            check(chapter, paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), 360, 600, measurer,
                fontFamilyFor = { FontFamily.Monospace }, trimTextEdges = trim))
        }
    }

    private fun assertSourcesAndHit(chapter: EpubChapter, pages: List<ReaderPage>) {
        assertEquals(text, pages.joinToString("") { it.sourceText })
        val cfi = ChapterCfiIndex(chapter)
        for (page in pages) {
            assertNotNull(cfi.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(cfi.resolve(assertNotNull(page.endCfi)))
            for (line in page.lines) {
                val bounds = page.boundsForRange(line.firstOffset, line.firstOffset + 1).first()
                val hit = assertNotNull(page.hitTest(bounds.center, cfi))
                assertTrue(hit.offset in line.firstOffset until line.endOffset)
                assertNotNull(cfi.resolve(assertNotNull(hit.cfi)))
            }
        }
        pages.zipWithNext().forEach { (a, b) -> assertEquals(a.endOffset, b.firstOffset) }
    }
}
