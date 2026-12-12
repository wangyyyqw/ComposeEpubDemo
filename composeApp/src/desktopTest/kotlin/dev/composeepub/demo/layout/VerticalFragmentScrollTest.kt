package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 正式 EPUB 章节入口的竖排片段裁剪已经确定可绘制范围，滚动几何复用同一载荷。 */
class VerticalFragmentScrollTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val css = "html,body,p,div,figure{margin:0;padding:0}body{font-size:16px;line-height:20px}"

    @Test
    fun `原完整publication00零高竖排尾片不以未裁列框撑高滚动片`() {
        val body = "<div class='frame'><p>${"横排正文".repeat(80)}</p></div>" +
            "<p style='writing-mode:vertical-rl'>末</p>"
        withPages(body, ".frame{border:1px solid red;box-decoration-break:clone}") { pages ->
            assertEquals(9, pages.size)
            val page = pages.last()
            val line = page.lines.last()
            val clip = assertNotNull(line.verticalFragment).clip
            assertEquals(121f, page.flowExtent)
            assertEquals(0f, clip.height)
            assertEquals(137f, line.rect.bottom)
            val scroll = ScrollChapterLayout.fromPages(0, pages)
            val tail = scroll.segments.last()
            assertEquals(121f, tail.extent)
            assertEquals(121, tail.content.viewportHeight)
            assertEquals(scroll.offsetOfPage(tail.pageIndex) + 121f, scroll.extent)
            assertSourceUnchanged(page, tail.content)
        }
    }

    @Test
    fun `仅剩六像素的部分竖排片不按完整48像素列高增加滚动占位`() {
        val body = "<p style='height:114px'>前</p><p class='v'>${"甲乙丙".repeat(10)}</p>"
        withPages(body, ".v{writing-mode:vertical-rl;text-orientation:upright}") { pages ->
            val page = pages.first()
            val line = page.lines.first { it.verticalFragment != null }
            val clip = assertNotNull(line.verticalFragment).clip
            assertEquals(6f, clip.height)
            assertEquals(48f, line.rect.height)
            assertTrue(line.rect.bottom > clip.bottom)
            val segment = ScrollChapterLayout.fromPages(0, pages).segments.first()
            assertEquals(120f, segment.extent)
            assertSourceUnchanged(page, segment.content)
        }
    }

    @Test
    fun `非零完整竖排片保留实际片高与既有特殊轴视口`() {
        withPages("<p style='writing-mode:vertical-rl;height:80px'>甲乙丙</p>") { pages ->
            val page = pages.single()
            val line = page.lines.single()
            assertEquals(Rect(0f, 0f, 100f, 80f), assertNotNull(line.verticalFragment).clip)
            assertEquals(80f, page.flowExtent)
            assertTrue(line.verticalGlyphs.isNotEmpty())
            assertTrue(line.rect.bottom <= page.flowExtent)
            val segment = ScrollChapterLayout.fromPages(0, pages).segments.single()
            assertEquals(120f, segment.extent)
            assertSourceUnchanged(page, segment.content)
        }
    }

    @Test
    fun `普通横排没有竖排片时保持真实流高与来源`() {
        withPages("<p>横排正文</p>") { pages ->
            val page = pages.single()
            assertTrue(page.lines.all { it.verticalFragment == null })
            val segment = ScrollChapterLayout.fromPages(0, pages).segments.single()
            assertEquals(page.flowExtent, segment.extent)
            assertTrue(segment.extent < 120f)
            assertSourceUnchanged(page, segment.content)
        }
    }

    private fun withPages(body: String, extraCss: String = "", test: (List<ReaderPage>) -> Unit) =
        withEpubBook(progressBookEntries(listOf(body), css + extraCss)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapterWithImageMetadata(chapter, styleChapter(chapter), 100, 120, measurer,
                trimTextEdges = false, checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication,
                imageFor = { null })
            test(pages)
        }

    private fun assertSourceUnchanged(page: ReaderPage, content: ReaderPage) {
        assertEquals(page.sourceText, content.sourceText)
        assertEquals(page.firstOffset to page.endOffset, content.firstOffset to content.endOffset)
        assertEquals(page.firstCfi to page.endCfi, content.firstCfi to content.endCfi)
        assertEquals(page.lines.map { it.rect }, content.lines.map { it.rect })
        assertEquals(page.lines.map { it.sourceRuns }, content.lines.map { it.sourceRuns })
        assertEquals(page.lines.map { it.verticalFragment }, content.lines.map { it.verticalFragment })
    }
}
