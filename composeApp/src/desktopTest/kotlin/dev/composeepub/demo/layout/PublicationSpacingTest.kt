package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PublicationSpacingTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 正式分页回收页边行距但保留章首标题和局部上边距() {
        val css = "body{line-height:2}h1{font-size:1.5em;margin:12px 0 0}p{margin:.4em 0}.intro{margin-top:15px}"
        val body = "<h1>标题</h1><p>正文</p><p>结尾</p>"
        val trimmed = pages(body, css).single().lines
        val full = pages(body, css, trim = false).single().lines
        assertEquals(12f, trimmed.first().rect.top, .01f)
        assertEquals(43.2f, full.first().rect.height, .01f)
        assertTrue(trimmed.first().rect.height < full.first().rect.height)
        assertEquals(28.8f, trimmed[1].rect.height, .01f)
        assertEquals(6.4f, trimmed[1].rect.top - trimmed.first().rect.bottom, .01f)
        assertTrue(trimmed.last().rect.height < full.last().rect.height)
        assertEquals(0f, pages("<p>正文</p>", css).single().lines.first().rect.top)
        assertEquals(15f, pages("<p class='intro'>题记</p>", css).single().lines.first().rect.top)
    }

    private fun pages(body: String, css: String, height: Int = 160, trim: Boolean = true): List<ReaderPage> {
        val reset = "html,body,p,figure,figcaption{margin:0;padding:0}"
        val entries = progressBookEntries(listOf(body), reset + css)
        lateinit var result: List<ReaderPage>
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, CssReaderStyle(fontSize = 18f), baseFontSize = 16f, baseLineHeight = null)
            result = paginateChapterWithImageMetadata(chapter, styled, 240, height, measurer,
                trimTextEdges = trim, checkCancellation = {},
                layoutContract = ChapterLayoutContract.FrozenPublication)
        }
        return result
    }
}
