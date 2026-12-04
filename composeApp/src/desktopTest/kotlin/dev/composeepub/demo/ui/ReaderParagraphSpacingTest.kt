package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 正式 EPUB→CSS→分页／会话链路，不以独立盒尺寸探针代替实际消费。 */
class ReaderParagraphSpacingTest {
    @Test
    fun `正文段前后经正式分页只折叠一次且不叠加成双倍段距`() = withBook { book, measurer, _ ->
        val chapter = book.loadChapter(0)
        for (spacing in listOf(0f, 10f, 40f)) {
            val preferences = ReaderPreferences(fontSizePx = 20f, lineHeightMultiplier = 1.5f, paragraphSpacingPx = spacing)
            val styled = styleChapter(chapter, preferences.readerStyle(), baseFontSize = 16f, baseLineHeight = null)
            val page = paginateChapter(chapter, styled, 300, 500, measurer, trimTextEdges = false).first()
            val lines = page.lines
            assertEquals(spacing, lines.first().rect.top, .001f)
            assertEquals(spacing, lines[1].rect.top - lines[0].rect.bottom, .001f)
            assertEquals(spacing, lines[2].rect.top - lines[1].rect.bottom, .001f)
            assertEquals(30f, lines[1].rect.height, .001f)
        }
    }

    @Test
    fun `段距确实改变正式分页但全部原文UTF16及CFI端点保持一致`() = withBook { book, measurer, _ ->
        val chapter = book.loadChapter(0)
        fun pages(spacing: Float): List<ReaderPage> {
            val style = ReaderPreferences(fontSizePx = 20f, lineHeightMultiplier = 1.5f,
                paragraphSpacingPx = spacing).readerStyle()
            return paginateChapter(chapter, styleChapter(chapter, style, baseFontSize = 16f, baseLineHeight = null),
                300, 100, measurer, trimTextEdges = false)
        }
        val compact = pages(0f)
        val spaced = pages(40f)
        assertTrue(spaced.size > compact.size)
        assertEquals(compact.joinToString("") { it.sourceText }, spaced.joinToString("") { it.sourceText })
        assertEquals(compact.flatMap { it.lines }.map { listOf(it.firstOffset, it.endOffset, it.firstCfi, it.endCfi) },
            spaced.flatMap { it.lines }.map { listOf(it.firstOffset, it.endOffset, it.firstCfi, it.endCfi) })
    }

    @Test
    fun `同视口只改段距走正式会话重排保留稳定CFI比例且不重复持久化`() = withBook { book, measurer, resolver ->
        runBlocking {
            val job = Job(coroutineContext[Job])
            val fonts = BookFonts { null }
            val positions = mutableListOf<String>()
            val reader = ReaderSession(book, { null }, fonts, lazyOf(resolver),
                CoroutineScope(coroutineContext + job), onPositionChanged = positions::add)
            try {
                val preferences = ReaderPreferences(paragraphSpacingPx = 0f)
                reader.setViewport(IntSize(300, 100), measurer, preferences.readerStyle())
                awaitChapter(reader)
                reader.commit(PageTarget(0, 2))
                val anchor = assertNotNull(reader.currentCfi)
                val percent = assertNotNull(reader.readingPercent)
                val saved = positions.toList()
                val firstCount = chapterPages(reader).size
                for (spacing in listOf(40f, 10f, 0f)) {
                    reader.setViewport(IntSize(300, 100), measurer, preferences.copy(paragraphSpacingPx = spacing).readerStyle())
                    val page = awaitChapter(reader)
                    val pages = chapterPages(reader)
                    val index = ChapterPageIndex(book.loadChapter(0), pages)
                    assertSame(page, pages[assertNotNull(index.pageForCfi(anchor))])
                    assertEquals(anchor, reader.currentCfi)
                    assertEquals(percent, reader.readingPercent)
                    assertEquals(saved, positions)
                    if (spacing == 40f) assertTrue(pages.size > firstCount)
                }
            } finally {
                job.cancelAndJoin()
                fonts.close()
            }
        }
    }

    private suspend fun awaitChapter(reader: ReaderSession): ReaderPage {
        withTimeout(5_000) {
            while (reader.pageAt(PageTarget(0, null)) == null) {
                assertFalse(reader.currentChapterFailed)
                delay(1)
            }
        }
        return assertNotNull(reader.currentPage)
    }

    private fun chapterPages(reader: ReaderSession): List<ReaderPage> = buildList {
        var index = 0
        while (true) add(reader.pageAt(PageTarget(0, index++)) ?: break)
    }

    private fun withBook(test: (EpubBook, TextMeasurer, FontFamily.Resolver) -> Unit) {
        val body = (1..12).joinToString("") { "<p>Paragraph $it</p>" }
        val entries = progressBookEntries(listOf(body), "html, body, p { margin: 0; padding: 0; } p { text-align: left; }")
        withEpubBook(entries) { book ->
            val resolver = createFontFamilyResolver()
            test(book, TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr), resolver)
        }
    }
}
