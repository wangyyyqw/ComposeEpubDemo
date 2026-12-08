package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterScrollIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 正式 EPUB ZIP、冻结 Flutter 字体和公开 ReaderPage/CFI/选区链的 automatic LF 回归。 */
class PureAutoHyphenPublicationTest {
    private val reset = "@font-face{font-family:FrozenPure;src:url(font.otf)}" +
        "html,body,p{margin:0;padding:0}" +
        "body{font:16px FrozenPure;line-height:24px;color:#000000}" +
        "p{width:48px;hyphens:auto}"
    private val font by lazy {
        val directory = checkNotNull(System.getenv("EPUB_READER_FONTS_DIR")) { "需要固定离线字体目录" }
        File(directory, "MoyuSerif-Regular.otf").readBytes().also { bytes ->
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            assertEquals("31769352272eb94d5544821db34c933850eb37f534fe708c1912ff2335bf5ec8", digest)
        }
    }

    @Test
    fun `纯正文LF断点和尾宽匹配固定Flutter且CFI选区仍指向原串`() {
        val narrow = fixture("<p>hyphenation</p>")
        val narrowLines = narrow.pages.single().lines
        assertEquals(listOf(0 to 2, 2 to 6, 6 to 11), narrowLines.map { it.firstOffset to it.endOffset })
        assertEquals(listOf(true, false, false), narrowLines.map { it.hyphenTail != null })
        assertEquals(listOf(true, false, false), narrowLines.map { it.hardBreak })
        assertEquals(listOf("hy", "phen", "ation"), narrowLines.map { it.textLayout.layoutInput.text.text })
        assertWidths(listOf(35.007996f, 40.032013f, 40.207993f), narrowLines.map { it.rect.width })

        val wide = fixture("<p>hyphenation</p>", "p{width:64px}")
        val wideLines = wide.pages.single().lines
        assertEquals(listOf(0 to 2, 2 to 6, 6 to 11), wideLines.map { it.firstOffset to it.endOffset })
        assertEquals(listOf(true, true, false), wideLines.map { it.hyphenTail != null })
        assertEquals(listOf(true, true, false), wideLines.map { it.hardBreak })
        assertWidths(listOf(35.007996f, 56.032013f, 40.207993f), wideLines.map { it.rect.width })
        for (result in listOf(narrow, wide)) {
            assertEquals("hyphenation", result.source)
            assertEquals("hyphenation", ChapterTextCoordinates(result.chapter, result.styled).text)
            val page = result.pages.single()
            val bounds = page.boundsForRange(2, 3).single()
            val hit = assertNotNull(page.hitTest(bounds.center, ChapterCfiIndex(result.chapter)))
            assertEquals(2, hit.offset)
            assertEquals(2, ChapterCfiIndex(result.chapter).resolve(assertNotNull(hit.cfi))?.offset)
            assertPositionIndexes(result)
        }
    }

    @Test
    fun `自然硬LF及行首多空格不画尾并跨页保留原始offset`() {
        val text = "alpha    hyphenation beta"
        val result = fixture("<p>$text</p>", "p{width:64px;white-space:pre-wrap}", height = 48)
        val lines = result.pages.flatMap { it.lines }
        assertEquals(text, result.source)
        assertEquals(text, ChapterTextCoordinates(result.chapter, result.styled).text)
        assertTrue(lines.first().hardBreak)
        assertEquals(null, lines.first().hyphenTail, "自然词边界是硬 LF，但不补连字符")
        assertEquals(listOf(0, 5, 11, 15, 20), lines.map { it.firstOffset })
        assertEquals(listOf(5, 11, 15, 20, text.length), lines.map { it.endOffset })
        assertPositionIndexes(result)
        val index = ChapterCfiIndex(result.chapter)
        for (page in result.pages) {
            val run = page.lines.flatMap { it.sourceRuns }.firstOrNull { it.firstOffset < it.endOffset } ?: continue
            val point = assertNotNull(index.pointAt(run.domPath, run.domStart))
            assertEquals(run.domStart, index.resolve(point)?.offset)
            val bounds = page.boundsForRange(run.firstOffset, run.endOffset).firstOrNull()
            if (bounds != null) {
                val hit = assertNotNull(page.hitTest(bounds.center, index))
                assertEquals(hit.point, index.resolve(assertNotNull(hit.cfi)))
            }
        }
    }

    @Test
    fun `取消后重新分页仍生成相同强制LF来源`() {
        val text = List(12) { "hyphenation" }.joinToString(" ")
        var checks = 0
        assertFailsWith<CancellationException> {
            fixture("<p>$text</p>", cancel = { if (++checks == 40) throw CancellationException("取消纯自动 LF") })
        }
        assertEquals(40, checks)
        val retried = fixture("<p>$text</p>")
        assertEquals(text, retried.source)
        assertTrue(retried.pages.flatMap { it.lines }.any { it.hyphenTail != null })
        assertPositionIndexes(retried)
    }

    private data class Fixture(
        val chapter: EpubChapter,
        val styled: StyledElement,
        val pages: List<ReaderPage>,
    ) {
        val source get() = pages.joinToString("") { it.sourceText }
    }

    private fun fixture(body: String, css: String = "", height: Int = 400, cancel: () -> Unit = {}): Fixture {
        var fixture: Fixture? = null
        val entries = (progressBookEntries(listOf(body), reset + css) + mapOf("OPS/font.otf" to font)).toMutableMap()
        entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString().replace("</manifest>",
            "<item id='font' href='font.otf' media-type='font/otf'/></manifest>").encodeToByteArray()
        withEpubBook(entries) { book ->
            assertTrue(assertNotNull(book.readFont("OPS/font.otf")).bytes.contentEquals(font))
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseLineHeight = null, loadResource = book::readResource)
            val platform = desktopReaderFontPlatform()
            val resolver = platform.createResolver()
            val fonts = platform.bookFonts(lazyOf(resolver))
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                val pages = paginateChapterWithImageMetadata(chapter, styled.root, 240, height,
                    TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr), fontFamilyFor = lease.resolve,
                    trimTextEdges = false, checkCancellation = cancel, imageMetadataFor = { book.probeImageResource(it) },
                    layoutContract = ChapterLayoutContract.FrozenPublication)
                assertTrue(lease.resolutions.any { resolution -> resolution.loaded.any { it.equals("FrozenPure", true) } })
                fixture = Fixture(chapter, styled.root, pages)
            } finally { lease.close(); fonts.close() }
        }
        return assertNotNull(fixture)
    }

    private fun assertPositionIndexes(fixture: Fixture) {
        val cfi = ChapterCfiIndex(fixture.chapter)
        val pages = ChapterPageIndex(fixture.chapter, fixture.pages)
        val scroll = ChapterScrollIndex(fixture.chapter, ScrollChapterLayout.fromPages(0, fixture.pages))
        assertEquals(0, fixture.pages.first().firstOffset)
        assertEquals(fixture.source.length, fixture.pages.last().endOffset)
        for ((pageIndex, page) in fixture.pages.withIndex()) for (line in page.lines) for (run in line.sourceRuns) {
            assertEquals(run.domStart, cfi.resolve(assertNotNull(cfi.pointAt(run.domPath, run.domStart)))?.offset)
            assertEquals(run.domEnd, cfi.resolve(assertNotNull(cfi.pointAt(run.domPath, run.domEnd)))?.offset)
            assertEquals(pageIndex, pages.pageForCfi(assertNotNull(cfi.pointAt(run.domPath, run.domStart))))
            assertNotNull(scroll.positionForCfi(assertNotNull(cfi.pointAt(run.domPath, run.domStart))))
        }
    }

    private fun assertWidths(expected: List<Float>, actual: List<Float>) {
        assertEquals(expected.size, actual.size)
        for ((want, got) in expected.zip(actual)) assertEquals(want, got, .01f)
    }
}
