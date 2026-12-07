package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import kotlin.test.Test
import kotlin.test.assertEquals

class RunFontContextProductTest {
    @Test
    fun `正式run投影保留行内字号字重及全段作者字体列表`() {
        val css = "html,body,p{margin:0;padding:0}p{font-family:Menlo;font-size:18px;line-height:28.8px;writing-mode:vertical-rl}"
        withEpubBook(progressBookEntries(listOf("<p>A<span style='font-family:B23MissingFont,Menlo;font-size:22px;font-weight:700'>B山</span>A</p>"), css)) { book ->
            val platform = desktopReaderFontPlatform()
            val resolver = platform.createResolver()
            val fonts = platform.bookFonts(lazyOf(resolver))
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseLineHeight = null, loadResource = book::readResource)
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                val pages = paginateChapterWithImageMetadata(chapter, styled.root, 358, 812,
                    TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr), fontFamilyFor = lease.resolve,
                    trimTextEdges = false, checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication)
                val line = pages.single().lines.single()
                assertEquals(listOf("Menlo"), line.baseFontFamilies)
                assertEquals(18.sp, line.verticalGlyphs.first().layout.layoutInput.style.fontSize)
                for (glyph in line.verticalGlyphs.subList(1, 3)) {
                    assertEquals(22.sp, glyph.layout.layoutInput.style.fontSize)
                    assertEquals(FontWeight.Bold, glyph.layout.layoutInput.style.fontWeight)
                }
                assertEquals("AB山A", pages.single().sourceText)
            } finally { lease.close(); fonts.close() }
        }
    }
}
