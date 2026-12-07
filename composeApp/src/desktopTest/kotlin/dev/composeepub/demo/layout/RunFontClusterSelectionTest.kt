package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 单独证明字簇选族；逐码元重音选区残差仍保留在原六诊断中。 */
class RunFontClusterSelectionTest {
    @Test
    fun `横排组合簇缺覆盖整体选择后族并使用同一实际TLR`() {
        var expected = emptyList<Float>()
        fixture("Menlo", false) { pages ->
            expected = (0..2).map { pages.single().lines.single().textLayout.getHorizontalPosition(it, true) }
        }
        fixture("B23Embedded,Menlo", false) { pages ->
            val line = pages.single().lines.single()
            assertEquals(expected, (0..2).map { line.textLayout.getHorizontalPosition(it, true) })
            assertTrue(pages.single().boundsForRange(0, 2).isNotEmpty())
        }
    }

    @Test
    fun `竖排组合簇选族后每个正式glyph也使用后族`() {
        var expected = emptyList<Float>()
        fixture("Menlo", true) { pages ->
            expected = pages.single().lines.single().verticalGlyphs.map { it.layout.getLineRight(0) }
        }
        fixture("B23Embedded,Menlo", true) { pages ->
            assertEquals(expected, pages.single().lines.single().verticalGlyphs.map { it.layout.getLineRight(0) })
            assertTrue(pages.single().boundsForRange(0, 2).isNotEmpty())
        }
    }

    private fun fixture(family: String, vertical: Boolean, body: (List<ReaderPage>) -> Unit) {
        val css = "@font-face{font-family:B23Embedded;src:url(font.ttf)}html,body,p{margin:0;padding:0}" +
            "p{font-family:$family;font-size:18px;line-height:28.8px;writing-mode:${if (vertical) "vertical-rl" else "horizontal-tb"}}"
        val entries = progressBookEntries(listOf("<p>A\u0301B</p>"), css).toMutableMap()
        entries["OPS/font.ttf"] = File(checkNotNull(System.getenv("B24_FIXED_FONT"))).readBytes()
        entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString().replace("</manifest>",
            "<item id='font' href='font.ttf' media-type='font/ttf'/></manifest>").encodeToByteArray()
        withEpubBook(entries) { book ->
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
                assertEquals("A\u0301B", pages.joinToString("") { it.sourceText })
                body(pages)
            } finally { lease.close(); fonts.close() }
        }
    }
}
