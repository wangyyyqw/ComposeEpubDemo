package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.desktopApplicationFontSupply
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 同正式 Moyu 字节的浮点 advance；固定 Flutter 的公开 TextPainter 与真实 ZIP 双重取值。 */
class FractionalAdvancePublicationTest {
    @Test
    fun `正式比例字体制表位不被intrinsic取整改为两三三空格`() {
        val source = "A\tB\nXX\tY\nABCD\tE"
        for (contract in ChapterLayoutContract.entries) for (direction in listOf("ltr", "rtl")) {
            val f = fixture(source, direction, contract)
            assertEquals("A B\nXX   Y\nABCD E", visible(f), "$contract $direction")
            val widths = f.pages.flatMap { it.lines }.map { it.rect.width }
            for ((expected, actual) in listOf(32.879989624f, 57.099990845f, 74.799987793f).zip(widths)) {
                assertEquals(expected, actual, .0001f)
            }
            assertEquals(3, widths.size)
            assertSource(f, source)
        }
    }

    @Test
    fun `尾空格组合字符代理对和零宽前缀均保留真实制表位与来源`() {
        val source = "A   \tZ\nA\u0301\tZ\nA🄐\tZ\n\u200BA\u2060\tZ\n\tZ"
        val expected = "A     Z\nA\u0301 Z\nA🄐 Z\n\u200BA\u2060 Z\n    Z"
        for (contract in ChapterLayoutContract.entries) for (direction in listOf("ltr", "rtl")) {
            val f = fixture(source, direction, contract)
            assertEquals(expected, visible(f), "$contract $direction")
            assertSource(f, source)
            val high = source.indexOfFirst { it.isHighSurrogate() }
            val page = f.pages.first { it.boundsForRange(high, high + 1).isNotEmpty() }
            assertEquals(page.boundsForRange(high, high + 1), page.boundsForRange(high + 1, high + 2))
        }
    }

    @Test
    fun `breakWord在真实词宽与向上取整之间不误插软点或词前换行`() {
        val source = "X demonstration"
        val broken = "d\u200Be\u200Bm\u200Bo\u200Bn\u200Bs\u200Bt\u200Br\u200Ba\u200Bt\u200Bi\u200Bo\u200Bn"
        for (contract in ChapterLayoutContract.entries) for (direction in listOf("ltr", "rtl")) {
            // 固定同字体 TextPainter.width(demonstration)=144.240005；旧 intrinsic=145。
            val fit = fixture(source, direction, contract, "width:144.5px;overflow-wrap:break-word")
            assertEquals(source, visible(fit), "$contract $direction")
            assertSource(fit, source)
            val narrow = fixture(source, direction, contract, "width:144px;overflow-wrap:break-word")
            assertEquals("X \n$broken", visible(narrow), "$contract $direction")
            assertSource(narrow, source)
        }
    }

    private data class Fixture(val chapter: EpubChapter, val pages: List<ReaderPage>)

    private fun fixture(source: String, direction: String, contract: ChapterLayoutContract, extra: String = ""): Fixture {
        val css = "html,body,p{margin:0;padding:0}p{font:20px builtin_song;line-height:28px;" +
            "white-space:pre-wrap;tab-size:4;direction:$direction;$extra}"
        var result: Fixture? = null
        withEpubBook(progressBookEntries(listOf("<p>$source</p>"), css)) { book ->
            val platform = desktopReaderFontPlatform(desktopApplicationFontSupply())
            val resolver = platform.createResolver()
            val fonts = platform.bookFonts(lazyOf(resolver))
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseLineHeight = null, loadResource = book::readResource)
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                val pages = paginateChapterWithImageMetadata(chapter, styled.root, 600, 720,
                    TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr), fontFamilyFor = lease.resolve,
                    trimTextEdges = false, checkCancellation = {}, layoutContract = contract)
                assertTrue(lease.resolutions.any { "builtin_song" in it.loaded })
                result = Fixture(chapter, pages)
            } finally { lease.close(); fonts.close() }
        }
        return assertNotNull(result)
    }

    private fun visible(f: Fixture): String = f.pages.flatMap { it.lines }.joinToString("") {
        it.textLayout.layoutInput.text.text.substring(it.layoutStart, it.layoutEnd)
    }

    private fun assertSource(f: Fixture, expected: String) {
        assertEquals(expected, f.pages.joinToString("") { it.sourceText })
        assertEquals(expected.length, f.pages.last().endOffset)
        val index = ChapterCfiIndex(f.chapter)
        for (offset in expected.indices.filter { expected[it] == '\t' || expected[it] in 'A'..'Z' }) {
            val page = f.pages.first { it.boundsForRange(offset, offset + 1).isNotEmpty() }
            for (rect in page.boundsForRange(offset, offset + 1)) {
                val hit = assertNotNull(page.hitTest(rect.center, index))
                assertEquals(offset, hit.offset)
                assertEquals(hit.point, index.resolve(assertNotNull(hit.cfi)))
            }
        }
    }
}
