package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterScrollIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 正式分页产物直接进入滚动布局；不由采集器补片或补造 CFI。 */
class EmptyFlowScrollTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val css = "html,body,p,div,figure{margin:0;padding:0}body{font-size:16px;line-height:20px}" +
        ".frame{border:1px solid red;box-decoration-break:clone}"
    private val original = "<div class='frame'><p>${"横排正文".repeat(80)}</p></div>" +
        "<div style='writing-mode:vertical-rl;height:5px'></div>"

    @Test
    fun `原完整publication08的真实空末页保留滚动绘制载荷但不制造来源`() =
        withEpubBook(progressBookEntries(listOf(original), css)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapterWithImageMetadata(chapter, styleChapter(chapter), 100, 120, measurer,
                trimTextEdges = false, checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication,
                imageFor = { null })
            assertEquals(10, pages.size)
            val tail = pages.last()
            assertEquals(5f, tail.flowExtent)
            assertEmptySource(tail)
            assertEquals(320, tail.firstOffset)
            assertEquals(320, tail.endOffset)
            val layout = ScrollChapterLayout.fromPages(chapter.spineIndex, pages)
            assertEquals(pages.indices.toList(), layout.segments.map { it.pageIndex })
            assertEquals(5f, layout.segments.last().extent)
            assertEquals(5, layout.segments.last().content.viewportHeight)
            assertEmptySource(layout.segments.last().content)
            assertEquals(layout.segments.dropLast(1).sumOf { it.extent.toDouble() }.toFloat(), layout.offsetOfPage(9))
            assertEquals(layout.offsetOfPage(9) + 5f, layout.extent)
            assertEquals(9, layout.pageAtOffset(layout.offsetOfPage(9)))
            assertEquals(9, layout.pageAtOffset(layout.extent))
            assertNull(ChapterPageIndex(chapter, pages).cfiForPage(9))
            assertNull(ChapterScrollIndex(chapter, layout).cfiAt(9, 0f))
            assertNull(tail.hitTest(Offset(1f, 1f), ChapterCfiIndex(chapter)))
        }

    @Test
    fun `正文之间的正流高空页参与偏移和页号但无来源`() {
        val body = original.replace("height:5px", "height:37px") + "<p style='break-before:page'>后😀</p>"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapterWithImageMetadata(chapter, styleChapter(chapter), 100, 120, measurer,
                trimTextEdges = false, checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication,
                imageFor = { null })
            val blank = pages.indexOfFirst { it.flowExtent == 37f && it.sourceText.isEmpty() && it.lines.isEmpty() }
            assertTrue(blank > 0 && blank < pages.lastIndex)
            assertEmptySource(pages[blank])
            val layout = ScrollChapterLayout.fromPages(chapter.spineIndex, pages)
            assertEquals(pages.indices.toList(), layout.segments.map { it.pageIndex })
            assertEquals(37f, layout.segments.single { it.pageIndex == blank }.extent)
            val top = layout.offsetOfPage(blank)
            assertEquals(top + 37f, layout.offsetOfPage(blank + 1))
            assertEquals(blank, layout.pageAtOffset(top))
            assertEquals(blank, layout.pageAtOffset(top + 36f))
            assertEquals(blank + 1, layout.pageAtOffset(top + 37f))
            assertEquals("横排正文".repeat(80) + "后😀", pages.joinToString("") { it.sourceText })
        }
    }

    @Test
    fun `无绘制零流高空壳及非有限流高不凭视口制造滚动片`() {
        for (extent in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertTrue(ScrollChapterLayout.fromPages(0, listOf(emptyPage(extent))).segments.isEmpty())
        }
        val layout = ScrollChapterLayout.fromPages(0, listOf(emptyPage(0f), emptyPage(0f), emptyPage(0f)))
        assertEquals(0f, layout.extent)
        assertEquals(0, layout.pageAtOffset(0f))
        assertEquals(0f, layout.offsetOfPage(1))
    }

    private fun emptyPage(extent: Float) = ReaderPage(0, "OPS/chapter0.xhtml", 100, 120,
        0, 0, "", null, null, emptyList(), emptyList(), emptyList(), emptyList(), flowExtent = extent)

    private fun assertEmptySource(page: ReaderPage) {
        assertTrue(page.lines.isEmpty() && page.tableLines.isEmpty() && page.images.isEmpty())
        assertTrue(page.backgrounds.isEmpty() && page.borders.isEmpty() && page.textSlices.isEmpty())
        assertTrue(page.paintGroups.isEmpty() && page.inlineBoxes.isEmpty() && page.rubies.isEmpty() && page.galleries.isEmpty())
        assertEquals("", page.sourceText)
        assertNull(page.firstCfi)
        assertNull(page.endCfi)
        assertTrue(page.boundsForRange(page.firstOffset, page.endOffset).isEmpty())
    }
}
