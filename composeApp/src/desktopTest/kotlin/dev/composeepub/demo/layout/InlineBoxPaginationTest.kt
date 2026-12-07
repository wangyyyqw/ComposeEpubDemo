package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.ApplicationFontAsset
import dev.composeepub.demo.ui.ApplicationFontSupply
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import okio.ByteString.Companion.toByteString

class InlineBoxPaginationTest {
    @Test
    fun `正式分页保留空原子盒两侧独立空白与坐标CFI`() {
        val body = "<p>前😀 <span class='atom'></span> 后</p><p>末段</p>"
        render(body) { chapter, pages, coordinates ->
            assertEquals("前😀  后末段", pages.joinToString("") { it.sourceText })
            assertEquals(coordinates, pages.joinToString("") { it.sourceText })
            val cfi = ChapterCfiIndex(chapter)
            for (page in pages) for (line in page.lines) {
                assertNotNull(cfi.resolve(assertNotNull(line.firstCfi)))
                assertNotNull(cfi.resolve(assertNotNull(line.endCfi)))
                for (run in line.sourceRuns) {
                    assertNotNull(cfi.resolve(assertNotNull(cfi.pointAt(run.domPath, run.domStart))))
                    assertNotNull(cfi.resolve(assertNotNull(cfi.pointAt(run.domPath, run.domEnd))))
                }
            }
        }
    }

    @Test
    fun `原子盒内尾部空白不进入外侧折叠空白而正文来源连续`() {
        render("<p>甲 <span class='atom'>乙 </span> 丙</p>") { _, pages, coordinates ->
            assertEquals("甲 乙 丙", pages.joinToString("") { it.sourceText })
            assertEquals(coordinates, pages.joinToString("") { it.sourceText })
            assertTrue(pages.flatMap { it.lines }.flatMap { it.sourceRuns }.isNotEmpty())
        }
    }

    private fun render(body: String,
        test: (dev.composeepub.demo.epub.EpubChapter, List<ReaderPage>, String) -> Unit) {
        val css = "html,body,p {margin:0;padding:0} body {font-size:16px;line-height:27.2px} " +
            ".atom {display:inline-block;width:19px;height:19px;margin:0 .25em;vertical-align:middle}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseFontSize = 16f, baseLineHeight = null,
                readerStyle = CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.6f), loadResource = book::readResource)
            val bytes = syntheticTrueTypeFont()
            val platform = desktopReaderFontPlatform(ApplicationFontSupply(listOf(400, 700).map { weight ->
                ApplicationFontAsset("atom-$weight.ttf", "builtin_song", weight, FontStyle.Normal,
                    bytes.size.toLong(), bytes.toByteString().sha256().hex())
            }) { bytes })
            val resolver = platform.createResolver()
            val fonts = platform.bookFonts(lazyOf(resolver))
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                val pages = paginateChapter(chapter, styled.root, 220, 100,
                    TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr), fontFamilyFor = lease.resolve, trimTextEdges = true)
                test(chapter, pages, ChapterTextCoordinates(chapter, styled.root).text)
            } finally { lease.close(); fonts.close() }
        }
    }
}
