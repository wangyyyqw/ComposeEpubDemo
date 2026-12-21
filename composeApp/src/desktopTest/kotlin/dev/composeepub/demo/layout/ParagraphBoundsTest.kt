package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 行框必须覆盖正式绘制的位置，不能把缩进重复施加给绘制或裁掉可命中的文字。 */
class ParagraphBoundsTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `文字末尾换行不在后续块标题前增加空行`() {
        val title = EpubElement("b", emptyMap(), listOf(EpubText("章名")))
        for (count in 1..3) {
            val breaks = Array(count) { EpubElement("br", emptyMap(), emptyList()) }
            val page = pages(chapter("b {display:block}", EpubText("第01章"), *breaks, title)).single()
            assertEquals(count + 1, page.lines.size)
            assertEquals("第01章" + "\n".repeat(count) + "章名", page.sourceText)
            assertTrue(page.lines.take(count).all { it.hardBreak && it.sourceMarkers.size == 1 })
        }
    }

    @Test
    fun `纯换行段落每个换行只占一行并保留来源`() {
        for (count in 1..3) {
            val breaks = Array(count) { EpubElement("br", emptyMap(), emptyList()) }
            val page = pages(chapter("p { text-indent: 2em }", *breaks)).single()
            assertEquals(count, page.lines.size)
            assertTrue(page.lines.all { it.hardBreak && it.sourceMarkers.size == 1 })
            assertEquals("", page.sourceText)
        }
    }

    @Test
    fun `正负首行缩进只应用一次并保留后续行起点`() {
        val text = "ABCD ".repeat(8).trimEnd()
        for (indent in listOf(32, -20)) {
            val chapter = chapter("p { text-indent: ${indent}px }", EpubText(text))
            val page = pages(chapter).single()
            val first = page.lines.first()
            val second = page.lines[1]

            assertEquals(40f + indent, first.rect.left, 0.001f)
            assertEquals(40f, second.rect.left, 0.001f)
            assertEquals(40f, first.layoutOrigin.x, 0.001f)
            assertEquals(first.layoutOrigin.x, second.layoutOrigin.x, 0.001f)
            assertEquals(text, page.sourceText)
            assertTrue(!first.hardBreak)
            assertMatchesDrawing(page, first)
            assertMatchesDrawing(page, second)
            assertTextHit(page, first, first.layoutStart, chapter)
            assertTextHit(page, first, first.layoutEnd - 2, chapter)
        }
    }

    @Test
    fun `居中靠右及混合双向行框沿用实际字形边界`() {
        val cases = listOf("center" to "ABCD", "right" to "ABCD", "start; direction: rtl" to "אבג ABC דהו")
        for ((alignment, text) in cases) {
            val chapter = chapter("p { text-align: $alignment }", EpubText(text))
            val page = pages(chapter).single()
            val line = page.lines.single()

            assertMatchesDrawing(page, line)
            when (alignment) {
                "center" -> assertEquals(160f, line.rect.center.x, 0.001f)
                else -> assertEquals(280f, line.rect.right, 0.001f)
            }
            val latin = text.indexOf('A')
            assertTextHit(page, line, latin, chapter)
            assertEquals(text, page.sourceText)
            assertEquals(0, line.firstOffset)
            assertEquals(text.length, line.endOffset)
        }
    }

    @Test
    fun `真实EPUB兼容对齐与标准值保持分页几何命中和CFI一致`() {
        val cases = listOf(
            "-webkit-center" to "center", "-webkit-left" to "left", "-webkit-right" to "right",
            "-webkit-auto" to "start", "auto" to "start",
        )
        for ((value, standard) in cases) {
            val previous = if (standard == "left") "right" else "left"
            val rtl = standard == "start"
            withAlignedEpub(standard, previous, rtl) { referenceChapter, reference ->
                withAlignedEpub(value, previous, rtl) { chapter, actual ->
                    assertTrue(actual.size > 1, value)
                    assertEquals("ABCD".repeat(14), actual.joinToString("") { it.sourceText })
                    val first = actual.first().lines.first()
                    assertEquals(if (rtl) TextDirection.Rtl else TextDirection.Ltr, first.textLayout.layoutInput.style.textDirection)
                    when (standard) {
                        "center" -> assertEquals(160f, first.rect.center.x, 0.001f)
                        "left" -> assertEquals(40f, first.rect.left, 0.001f)
                        else -> assertEquals(280f, first.rect.right, 0.001f)
                    }
                    assertAlignedPages(referenceChapter, reference, chapter, actual)
                }
            }
        }
    }

    @Test
    fun `硬换行与尾空白不扩大可见行框且空行保留光标位置`() {
        val text = "AB  \n\nCD  "
        val chapter = chapter("p { white-space: pre-wrap; text-align: right }", EpubText(text))
        val page = pages(chapter).single()
        val (first, empty, last) = page.lines

        assertEquals(text, page.sourceText)
        assertEquals(listOf(true, true, false), page.lines.map(ReaderLine::hardBreak))
        assertEquals(0f, empty.rect.width, 0.001f)
        assertEquals(
            empty.textLayout.getHorizontalPosition(empty.layoutStart, usePrimaryDirection = true) + empty.layoutOrigin.x,
            empty.rect.left, 0.001f,
        )
        assertEquals(glyph(first, 1).right, first.rect.right, 0.001f)
        assertEquals(glyph(last, last.layoutStart + 1).right, last.rect.right, 0.001f)
        assertMatchesDrawing(page, first)
        assertMatchesDrawing(page, last)
        assertTextHit(page, last, last.layoutStart + 1, chapter)
    }

    @Test
    fun `行内图和代理对的行框范围与来源不变`() {
        val image = EpubElement("img", mapOf("src" to "marker.png"), emptyList())
        val chapter = chapter(
            "p { text-indent: 32px } img { width: 22px; height: 12px }",
            EpubText("A"), image, EpubText("😀B"),
        )
        val page = pages(chapter).single()
        val line = page.lines.single()

        assertEquals("A\uFFFC😀B", page.sourceText)
        assertEquals(5, line.endOffset)
        assertEquals(72f, line.rect.left, 0.001f)
        assertMatchesDrawing(page, line)
        assertTrue(page.images.single().rect.left >= line.rect.left)
        assertTrue(page.images.single().rect.right <= line.rect.right)
        val emoji = page.boundsForRange(2, 4).single()
        assertEquals(listOf(emoji), page.boundsForRange(3, 4))
        assertEquals(2, assertNotNull(page.hitTest(emoji.center, ChapterCfiIndex(chapter))).offset)
        assertTextHit(page, line, line.layoutEnd - 1, chapter)
    }

    private fun withAlignedEpub(
        value: String, previous: String, rtl: Boolean, test: (EpubChapter, List<ReaderPage>) -> Unit,
    ) = withEpubBook(progressBookEntries(
        listOf("<p>ABCD</p>".repeat(14)),
        "html, body, p { margin: 0; padding: 0 } p { margin-left: 40px; width: 240px; " +
            "font-family: monospace; font-size: 18px; line-height: 32px; " +
            "direction: ${if (rtl) "rtl" else "ltr"}; text-align: $previous; text-align: $value }",
    )) { book ->
        val chapter = book.loadChapter(0)
        test(chapter, pages(chapter))
    }

    private fun assertAlignedPages(
        referenceChapter: EpubChapter, reference: List<ReaderPage>, chapter: EpubChapter, actual: List<ReaderPage>,
    ) {
        assertEquals(reference.size, actual.size)
        val referenceIndex = ChapterCfiIndex(referenceChapter)
        val index = ChapterCfiIndex(chapter)
        for ((before, after) in reference.zip(actual)) {
            assertEquals(before.sourceText, after.sourceText)
            assertEquals(before.firstOffset to before.endOffset, after.firstOffset to after.endOffset)
            assertEquals(before.firstCfi to before.endCfi, after.firstCfi to after.endCfi)
            assertNotNull(index.resolve(assertNotNull(after.firstCfi)))
            assertNotNull(index.resolve(assertNotNull(after.endCfi)))
            assertEquals(before.lines.size, after.lines.size)
            for ((old, line) in before.lines.zip(after.lines)) {
                assertEquals(old.rect, line.rect)
                assertEquals(old.layoutOrigin, line.layoutOrigin)
                assertEquals(old.firstOffset to old.endOffset, line.firstOffset to line.endOffset)
                assertEquals(old.firstCfi to old.endCfi, line.firstCfi to line.endCfi)
                assertEquals(old.sourceRuns, line.sourceRuns)
                assertMatchesDrawing(after, line)
            }
            for (offset in before.firstOffset until before.endOffset) {
                val rect = before.boundsForRange(offset, offset + 1).single()
                assertEquals(listOf(rect), after.boundsForRange(offset, offset + 1))
                val expected = assertNotNull(before.hitTest(rect.center, referenceIndex))
                val hit = assertNotNull(after.hitTest(rect.center, index))
                assertEquals(offset, hit.offset)
                assertEquals(expected, hit)
                assertNotNull(index.resolve(assertNotNull(hit.cfi)))
            }
        }
    }

    private fun assertMatchesDrawing(page: ReaderPage, line: ReaderLine) {
        val layout = line.textLayout
        val row = layout.getLineForOffset(line.layoutStart)
        val boxes = (line.layoutStart until layout.getLineEnd(row, visibleEnd = true))
            .map { glyph(line, it) }.filter { it.width > 0f }
        assertEquals(boxes.minOf(Rect::left), line.rect.left, 0.001f)
        assertEquals(boxes.maxOf(Rect::right), line.rect.right, 0.001f)
        assertEquals(TextMotion.Animated, layout.layoutInput.style.textMotion)
        assertEquals(page.firstCfi, page.lines.first().firstCfi)
        assertEquals(page.endCfi, page.lines.last().endCfi)
    }

    private fun assertTextHit(page: ReaderPage, line: ReaderLine, offset: Int, chapter: EpubChapter) {
        val run = line.sourceRuns.single { offset in it.layoutStart until it.layoutEnd }
        val source = run.firstOffset + offset - run.layoutStart
        val expected = glyph(line, offset).intersect(Rect(0f, line.rect.top, 320f, line.rect.bottom))
        assertEquals(listOf(expected), page.boundsForRange(source, source + 1))
        val hit = assertNotNull(page.hitTest(expected.center, ChapterCfiIndex(chapter)))
        assertEquals(source, hit.offset)
        assertEquals(expected, hit.rect)
        assertNotNull(hit.cfi)
    }

    private fun glyph(line: ReaderLine, offset: Int): Rect =
        line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin)

    private fun pages(chapter: EpubChapter) = paginateChapter(
        chapter, styleChapter(chapter), 320, 400, measurer, trimTextEdges = false,
    )

    private fun chapter(css: String, vararg content: EpubNode): EpubChapter {
        val path = "EPUB/chapter.xhtml"
        val paragraph = EpubElement("p", emptyMap(), content.toList())
        val body = EpubElement("body", emptyMap(), listOf(paragraph))
        return EpubChapter(
            0, path, EpubElement("html", emptyMap(), listOf(body)),
            listOf(EpubStyleSheet(path, "body { margin: 0 } p { margin: 0 0 0 40px; width: 240px; " +
                "font-family: monospace; font-size: 18px; line-height: 32px; text-align: left } $css")),
        )
    }
}
