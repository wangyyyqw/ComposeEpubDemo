package dev.composeepub.demo.position

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.paginateChapter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PartialChapterPageIndexTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)

    @Test
    fun `部分索引拒绝半开末端和未交付正文并可追加到完整等值结果`() =
        withEpubBook(progressBookEntries(listOf("<p id='text'>${"abcdefghij".repeat(10)}</p><p id='later'>Later</p>"), css)) { book ->
            val chapter = book.loadChapter(0)
            val cfi = ChapterCfiIndex(chapter)
            val pages = paginateChapter(chapter, styleChapter(chapter), 40, 20, measurer)
            assertTrue(pages.size > 3)
            val index = ChapterPageIndex(chapter, pages.take(1))
            val first = pages.first().lines.first().sourceRuns.first()
            val end = assertNotNull(cfi.pointAt(first.domPath, pages.first().lines.last().sourceRuns.last().domEnd))
            assertEquals(0, index.exactPageForCfi(assertNotNull(pages.first().firstCfi)))
            assertEquals(0, index.exactPageForCfi(assertNotNull(cfi.cfiForFragment("text"))))
            assertNull(index.exactPageForCfi(end), "半开末端不能被前一页吸附")
            assertNull(index.exactPageForCfi(assertNotNull(cfi.cfiForFragment("later"))))
            assertEquals(0, index.pageForCfi(end), "保留完整旧入口的邻文回退语义")
            index.append(pages.drop(1))
            assertEquals(1, index.exactPageForCfi(end))
            val full = ChapterPageIndex(chapter, pages)
            for (page in pages.indices) {
                val anchor = assertNotNull(full.cfiForPage(page))
                assertEquals(page, index.exactPageForCfi(anchor))
                assertEquals(full.cfiForPage(page), index.cfiForPage(page))
            }
        }

    @Test
    fun `纯图和硬换行保留真实零长度来源无来源盒不能吸附后文`() =
        withEpubBook(progressBookEntries(listOf("<div style='height:40px;background:red'></div><img id='pic' src='x.png' width='10' height='20'/><p><br id='break'/><br/></p>"),
            css + "img { display:block;break-after:page }")) { book ->
            val chapter = book.loadChapter(0)
            val cfi = ChapterCfiIndex(chapter)
            val pages = paginateChapter(chapter, styleChapter(chapter), 100, 20, measurer)
            val index = ChapterPageIndex(chapter, pages.take(1))
            val image = assertNotNull(cfi.cfiForFragment("pic"))
            val lineBreak = assertNotNull(cfi.cfiForFragment("break"))
            assertNull(index.exactPageForCfi(image))
            assertNull(index.exactPageForCfi(lineBreak))
            assertNull(index.cfiForPage(0))
            index.append(pages.drop(1))
            assertTrue(pages[assertNotNull(index.exactPageForCfi(image))].images.isNotEmpty())
            assertNotNull(index.exactPageForCfi(lineBreak))
        }

    private val css = "html,body,p,div {margin:0;padding:0} body {font-size:16px;line-height:20px}"
}
