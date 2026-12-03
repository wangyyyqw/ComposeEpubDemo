package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 以同一真实 EPUB 的 trim=false 结果为参考，注音不另占行高，也不能使基文行被裁边。 */
class RubyTextEdgeTrimTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val baseCss = "html,body,p { margin:0;padding:0 } " +
        "p { font-size:20px;line-height:40px;font-family:monospace } rt { font-size:10px } "

    @Test
    fun `页首页尾ruby保留完整行盒且透明隐藏注音不改变裁边资格`() {
        for (position in listOf("over", "under")) for (visibility in listOf("", "color:transparent", "visibility:hidden")) {
            val f = fixture("<p>A<ruby>BC<rt style='$visibility'>note</rt></ruby>D</p>",
                Options(css = "ruby { ruby-position:$position }"))
            assertEquals(1, f.pages.single().rubies.size)
            assertGeometry(f.full.single(), f.pages.single())
            assertSources(f)
        }
    }

    @Test
    fun `跨行跨页ruby续行没有绘制对象仍保留完整行盒和稳定页`() {
        val f = fixture("<p><ruby>${"山川寒雪石階".repeat(16)}<rt>long note</rt></ruby></p>",
            Options(width = 100, height = 85))
        assertTrue(f.full.size > 2)
        assertEquals(f.full.size, f.pages.size)
        assertEquals(1, f.pages.sumOf { it.rubies.size })
        assertTrue(f.pages.drop(1).all { it.rubies.isEmpty() })
        f.full.zip(f.pages).forEach { (full, actual) -> assertGeometry(full, actual) }
        assertEquals(f.pages.size, f.delivered.size)
        f.pages.indices.forEach { assertSame(f.pages[it], f.delivered[it]) }
        assertSources(f)
    }

    @Test
    fun `同段ruby前后不相交的普通行继续页首与页尾裁边`() {
        for (ruby in listOf("<ruby>漢字<rt>note</rt></ruby><br/>", "<ruby>漢字<br/><rt>note</rt></ruby>")) {
            val f = fixture("<p>Before<br/>${ruby}After</p>", Options(height = 40))
            assertEquals(3, f.full.size)
            assertEquals(f.full.size, f.pages.size)
            assertGeometry(f.full[1], f.pages[1])
            for (index in listOf(0, 2)) {
                val full = f.full[index].lines.single()
                val actual = f.pages[index].lines.single()
                assertTrue(actual.baseline < full.baseline)
                assertTrue(actual.rect.height < full.rect.height)
            }
            assertSources(f)
        }
    }

    @Test
    fun `空注音和display none没有实际ruby区间时普通基文继续裁边`() {
        val plain = fixture("<p><span>AB</span></p>")
        for (note in listOf("<rt> </rt>", "<rt style='display:none'>note</rt>")) {
            val f = fixture("<p><ruby>AB$note</ruby></p>")
            assertTrue(f.pages.single().rubies.isEmpty())
            assertEquals(plain.pages.single().lines.map { it.rect to it.baseline },
                f.pages.single().lines.map { it.rect to it.baseline })
            assertNotEquals(f.full.single().lines.single().rect, f.pages.single().lines.single().rect)
            assertSources(f)
        }
    }

    private fun fixture(body: String, options: Options = Options()): Fixture {
        lateinit var fixture: Fixture
        withEpubBook(progressBookEntries(listOf(body), baseCss + options.css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, baseLineHeight = null)
            val full = paginateChapter(chapter, styled, options.width, options.height, measurer, trimTextEdges = false)
            val delivered = mutableListOf<ReaderPage>()
            val pages = paginateChapterWithCancellation(chapter, styled, options.width, options.height, measurer,
                checkCancellation = {}, onStablePages = { added, _ -> delivered.addAll(added) })
            fixture = Fixture(chapter, full, pages, delivered)
        }
        return fixture
    }

    private fun assertGeometry(expected: ReaderPage, actual: ReaderPage) {
        assertEquals(expected.sourceText, actual.sourceText)
        assertEquals(expected.firstCfi to expected.endCfi, actual.firstCfi to actual.endCfi)
        assertEquals(expected.firstOffset to expected.endOffset, actual.firstOffset to actual.endOffset)
        assertEquals(expected.lines.size, actual.lines.size)
        expected.lines.zip(actual.lines).forEach { (full, line) ->
            assertEquals(full.rect, line.rect)
            assertEquals(full.baseline, line.baseline)
            assertEquals(full.layoutOrigin, line.layoutOrigin)
            assertEquals(full.layoutStart to full.layoutEnd, line.layoutStart to line.layoutEnd)
            assertEquals(full.sourceRuns, line.sourceRuns)
            assertEquals(full.sourceMarkers, line.sourceMarkers)
            assertEquals(full.hardBreak, line.hardBreak)
            for (offset in full.layoutStart until full.layoutEnd) {
                assertEquals(full.textLayout.getBoundingBox(offset), line.textLayout.getBoundingBox(offset))
            }
        }
        assertEquals(expected.rubies.size, actual.rubies.size)
        expected.rubies.zip(actual.rubies).forEach { (full, ruby) ->
            assertEquals(full.origin, ruby.origin)
            assertEquals(listOf(full.baseStart, full.baseEnd, full.lineIndex), listOf(ruby.baseStart, ruby.baseEnd, ruby.lineIndex))
            assertEquals(full.layout.layoutInput, ruby.layout.layoutInput)
            for (offset in full.layout.layoutInput.text.indices) {
                assertEquals(full.layout.getBoundingBox(offset), ruby.layout.getBoundingBox(offset))
            }
        }
    }

    private fun assertSources(f: Fixture) {
        val coordinates = ChapterTextCoordinates(f.chapter, styleChapter(f.chapter, baseLineHeight = null))
        val text = f.pages.joinToString("") { it.sourceText }
        assertEquals(coordinates.text, text)
        val cfi = ChapterCfiIndex(f.chapter)
        assertEquals(f.full.map { it.firstCfi to it.endCfi }, f.pages.map { it.firstCfi to it.endCfi })
        for (page in f.pages) {
            assertNotNull(cfi.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(cfi.resolve(assertNotNull(page.endCfi)))
            for (offset in page.firstOffset until page.endOffset) {
                if (text[offset].isWhitespace() || text[offset].isLowSurrogate()) continue
                val bounds = page.boundsForRange(offset, offset + 1).single()
                val hit = assertNotNull(page.hitTest(bounds.center, cfi))
                assertEquals(offset, hit.offset)
                assertNotNull(cfi.resolve(assertNotNull(hit.cfi)))
            }
        }
    }

    private data class Options(val width: Int = 240, val height: Int = 200, val css: String = "")
    private data class Fixture(val chapter: EpubChapter, val full: List<ReaderPage>, val pages: List<ReaderPage>,
        val delivered: List<ReaderPage>)
}
