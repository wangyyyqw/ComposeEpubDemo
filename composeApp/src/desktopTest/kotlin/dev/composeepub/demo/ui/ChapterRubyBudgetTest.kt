package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderRuby
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChapterRubyBudgetTest {
    @Test
    fun `注音真实TLR计入受管负载并与正文共享同一引用去重及分批算法`() {
        val css = "html,body,p { margin:0 } p { font-size:20px;line-height:30px }"
        withEpubBook(progressBookEntries(listOf("<p><ruby>山<rt>note</rt></ruby>${"山".repeat(80)}</p>"), css)) { book ->
            val chapter = book.loadChapter(0)
            val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
            val pages = paginateChapter(chapter, styleChapter(chapter), 100, 65, measurer)
            val page = pages.first()
            val ruby = page.rubies.single()
            val noRuby = copy(page, emptyList())
            val plain = estimateChapterPayload(chapter, listOf(noRuby), emptyMap()).bytes
            val with = estimateChapterPayload(chapter, listOf(page), emptyMap()).bytes
            val glyphs = 128L + ruby.layout.layoutInput.text.length * 26L + ruby.layout.lineCount * 64L
            assertEquals(64L + glyphs, with - plain)
            val repeated = copy(page, listOf(ruby, ruby))
            assertEquals(64L, estimateChapterPayload(chapter, listOf(repeated), emptyMap()).bytes - with)
            val shared = copy(page, listOf(ruby.copy(layout = page.lines.first().textLayout)))
            assertEquals(64L, estimateChapterPayload(chapter, listOf(shared), emptyMap()).bytes - plain)
            assertTrue(pages.size > 1)
            val meter = ChapterPayloadMeter(chapter)
            for (index in pages.indices) {
                meter.append(listOf(pages[index]))
                assertEquals(estimateChapterPayload(chapter, pages.take(index + 1), emptyMap()), meter.estimate(emptyMap()))
            }
        }
    }

    private fun copy(page: ReaderPage, rubies: List<ReaderRuby>): ReaderPage = ReaderPage(
        page.spineIndex, page.chapterPath, page.viewportWidth, page.viewportHeight, page.firstOffset, page.endOffset,
        page.sourceText, page.firstCfi, page.endCfi, page.lines, page.images, page.backgrounds, page.textSlices,
        page.borders, page.authorPageBackground, page.authorPageGradient, page.authorPageBackgroundImage, rubies,
    )
}
