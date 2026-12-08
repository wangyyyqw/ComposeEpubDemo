package dev.composeepub.demo.position

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ChapterLayoutContract
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapterWithImageMetadata
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EmptyElementPageNavigationTest {
    private val empty = "<div style='writing-mode:vertical-rl;height:5px'></div>"
    private val original = "<div class='frame'><p>${"横排正文".repeat(80)}</p></div>$empty"
    private val originalTarget = "epubcfi(/6/2!/4/4)"

    @Test
    fun `publication08空元素按章尾回退到第9页且不冒充精确来源`() = fixture(original) { chapter, pages, _ ->
        assertEquals(10, pages.size)
        val cfi = ChapterCfiIndex(chapter)
        assertNotNull(cfi.resolve(originalTarget))
        val index = ChapterPageIndex(chapter, pages)
        assertEquals(9, index.pageForCfi(originalTarget))
        assertNull(index.exactPageForCfi(originalTarget))
        assertNull(index.cfiForPage(9))
        assertEquals(5f, pages[9].flowExtent)
        assertEquals("", pages[9].sourceText)
        assertEquals(320 to 320, pages[9].firstOffset to pages[9].endOffset)
        assertNull(pages[9].firstCfi)
        assertNull(pages[9].endCfi)
        val lastRun = pages[8].lines.last().sourceRuns.last()
        val textEnd = assertNotNull(cfi.pointAt(lastRun.domPath, lastRun.domEnd))
        assertEquals(8, index.pageForCfi(textEnd), "文本末端保持原来源页，不扩入元素回退")
        val frame = "epubcfi(/6/2!/4/2)"
        assertEquals(0, index.pageForCfi(frame), "有真实后代来源的元素仍定位首次页")
        assertEquals(0, index.exactPageForCfi(frame))
    }

    @Test
    fun `纯空正流高章节可回退到唯一物理页但没有文字页首`() = fixture(empty) { chapter, pages, _ ->
        assertEquals(1, pages.size)
        val target = assertNotNull(ChapterCfiIndex(chapter).pointAt(listOf(1, 0)))
        val index = ChapterPageIndex(chapter, pages)
        assertEquals(0, index.pageForCfi(target))
        assertNull(index.exactPageForCfi(target))
        assertNull(index.cfiForPage(0))
        assertEquals(5f, pages.single().flowExtent)
        assertEquals("", pages.single().sourceText)
    }

    @Test
    fun `正文间空元素有后继来源时继续向后定位而不抢章尾页`() = fixture(
        "<p style='height:120px'>前</p><div id='gap' style='height:5px'></div>" +
            "<p id='next' style='height:120px'>后</p>$empty",
    ) { chapter, pages, _ ->
        val cfi = ChapterCfiIndex(chapter)
        val index = ChapterPageIndex(chapter, pages)
        val gap = assertNotNull(cfi.pointAt(chapter.resolveFragment("gap")))
        val next = assertNotNull(cfi.pointAt(chapter.resolveFragment("next")))
        val nextPage = assertNotNull(index.exactPageForCfi(next))
        assertTrue(nextPage < pages.lastIndex)
        assertEquals(nextPage, index.pageForCfi(gap))
        assertNull(index.exactPageForCfi(gap))
        assertEquals(nextPage, index.pageForCfi(next))
    }

    @Test
    fun `增量交付只回退当前物理末页且真实精确来源仍为空`() = fixture(original) { chapter, pages, _ ->
        val index = ChapterPageIndex(chapter, emptyList())
        assertNull(index.pageForCfi(originalTarget))
        for ((ordinal, page) in pages.withIndex()) {
            index.append(listOf(page))
            assertEquals(ordinal, index.pageForCfi(originalTarget))
            assertNull(index.exactPageForCfi(originalTarget))
        }
        val retained = ChapterPageIndex(chapter, pages.takeLast(1))
        assertEquals(0, retained.pageForCfi(originalTarget))
        assertNull(retained.exactPageForCfi(originalTarget))
        assertNull(retained.cfiForPage(0))
    }

    @Test
    fun `无效和跨章CFI不取得空页回退资格`() = fixture(empty, otherChapter = true) { chapter, pages, foreign ->
        val index = ChapterPageIndex(chapter, pages)
        assertNull(index.pageForCfi("无效CFI"))
        assertNull(index.pageForCfi("epubcfi(/6/2!/4/998)"))
        assertNull(index.pageForCfi(assertNotNull(foreign)))
        assertNull(index.exactPageForCfi(foreign))
        assertNull(index.pageForPoint(DocumentPoint(listOf(1, 999), null)))
    }

    private fun fixture(body: String, otherChapter: Boolean = false, test: (EpubChapter, List<ReaderPage>, String?) -> Unit) {
        val css = "html,body,p,div,figure{margin:0;padding:0}body{font-size:16px;line-height:20px}" +
            ".frame{border:1px solid red;box-decoration-break:clone}"
        val bodies = if (otherChapter) listOf(body, "<p id='other'>另一章</p>") else listOf(body)
        withEpubBook(progressBookEntries(bodies, css)) { book ->
            val chapter = book.loadChapter(0)
            val foreign = if (otherChapter) book.loadChapter(1).let {
                assertNotNull(ChapterCfiIndex(it).pointAt(it.resolveFragment("other")))
            } else null
            val pages = paginateChapterWithImageMetadata(chapter, styleChapter(chapter), 100, 120,
                TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr), trimTextEdges = false,
                checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication)
            test(chapter, pages, foreign)
        }
    }
}
