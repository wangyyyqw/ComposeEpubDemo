package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RubyStablePagesTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `avoid搬移与超长回退不重复ruby且已发布实例不变`() {
        for (count in listOf(2, 12)) {
            val body = "<p style='height:65px'>Lead</p><div style='break-inside:avoid'>" +
                (0 until count).joinToString("") { "<p><ruby>山$it<rt>note$it</rt></ruby></p>" } + "</div><p>Tail</p>"
            val css = "html,body,p,div { margin:0;padding:0 } p { font-size:16px;line-height:25px }"
            withEpubBook(progressBookEntries(listOf(body), css)) { book ->
                val chapter = book.loadChapter(0)
                val delivered = mutableListOf<ReaderPage>()
                val snapshots = mutableListOf<List<List<Any>>>()
                val pages = paginateChapterWithCancellation(chapter, styleChapter(chapter), 180, 100, measurer,
                    checkCancellation = {}, onStablePages = { added, _ ->
                        delivered.addAll(added)
                        snapshots += delivered.map(::value)
                    })
                assertTrue(pages.size > 1)
                assertEquals(count, pages.sumOf { it.rubies.size })
                assertEquals((0 until count).map { "note$it" }, pages.flatMap { it.rubies }.map { it.layout.layoutInput.text.text })
                assertEquals("Lead" + (0 until count).joinToString("") { "山$it" } + "Tail", pages.joinToString("") { it.sourceText })
                pages.indices.forEach { assertSame(pages[it], delivered[it]) }
                snapshots.forEach { assertEquals(pages.take(it.size).map(::value), it) }
                for (page in pages) for (ruby in page.rubies) {
                    assertTrue(ruby.lineIndex in page.lines.indices)
                    assertTrue(ruby.baseStart < ruby.baseEnd)
                }
            }
        }
    }

    private fun value(page: ReaderPage): List<Any> = listOf(page.sourceText, page.firstOffset, page.endOffset,
        page.rubies.map { listOf(it.layout, it.origin, it.baseStart, it.baseEnd, it.lineIndex) })
}
