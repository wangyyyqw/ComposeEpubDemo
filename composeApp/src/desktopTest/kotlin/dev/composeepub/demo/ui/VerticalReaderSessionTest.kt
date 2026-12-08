package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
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

/** 会话只以正式章末页可用判断完成，避免把已发布的竖排前缀误当整章。 */
class VerticalReaderSessionTest {
    @Test
    fun `两种列向改宽改字号再还原均保留已提交CFI且不重复保存位置`() {
        for ((mode, writingMode) in listOf("vertical-rl" to CssWritingMode.VerticalRl, "vertical-lr" to CssWritingMode.VerticalLr)) {
            val body = "<p>前</p><p class='v'>${"天地玄黄宇宙洪荒".repeat(40)}</p><p>后</p>"
            val css = "html,body,p { margin:0;padding:0 } body { font-size:16px;line-height:20px } .v { writing-mode:$mode }"
            withEpubBook(progressBookEntries(listOf(body), css)) { book ->
                runBlocking {
                    val job = Job(coroutineContext[Job])
                    val fonts = BookFonts { null }
                    val resolver = createFontFamilyResolver()
                    val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)
                    val positions = mutableListOf<String>()
                    val reader = ReaderSession(book, { null }, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job),
                        null, positions::add)
                    try {
                        val initial = IntSize(72, 100) to CssReaderStyle(fontSize = 16f, lineHeightMultiplier = 1.25f)
                        reader.setViewport(initial.first, measurer, initial.second)
                        val original = awaitChapter(reader)
                        assertTrue(original.size > 4)
                        reader.commit(PageTarget(0, 3))
                        val anchor = assertNotNull(reader.readingCfi)
                        val percent = assertNotNull(reader.readingPercent)
                        val saved = positions.toList()
                        for ((viewport, style) in listOf(
                            IntSize(132, 100) to initial.second,
                            IntSize(96, 130) to CssReaderStyle(fontSize = 23f, lineHeightMultiplier = 1.5f), initial,
                        )) {
                            reader.setViewport(viewport, measurer, style)
                            val pages = awaitChapter(reader)
                            val mapped = assertNotNull(ChapterPageIndex(book.loadChapter(0), pages).pageForCfi(anchor))
                            assertSame(pages[mapped], reader.currentPage)
                            assertTrue(assertNotNull(reader.currentPage).lines.any { it.writingMode == writingMode })
                            assertTrue(reader.isCfiOnCurrentPage(anchor))
                            assertEquals(anchor, reader.readingCfi)
                            assertEquals(percent, reader.readingPercent)
                            assertEquals(saved, positions)
                            if (viewport == initial.first && style == initial.second) {
                                assertEquals(original[3].sourceText, reader.currentPage?.sourceText)
                                assertEquals(original[3].firstOffset, reader.currentPage?.firstOffset)
                            }
                        }
                    } finally {
                        job.cancelAndJoin()
                        fonts.close()
                    }
                }
            }
        }
    }

    private suspend fun awaitChapter(reader: ReaderSession): List<ReaderPage> {
        val last = PageTarget(0, null)
        withTimeout(10_000) {
            while (reader.pageAt(last) == null) {
                assertFalse(reader.failed(last), "竖排章节分页失败")
                delay(1)
            }
        }
        return buildList {
            var index = 0
            while (true) add(reader.pageAt(PageTarget(0, index++)) ?: break)
        }
    }
}
