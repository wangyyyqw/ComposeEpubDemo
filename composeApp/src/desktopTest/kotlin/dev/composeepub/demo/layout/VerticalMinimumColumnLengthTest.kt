package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 仅覆盖 auto 列长下限与零余高的冻结分列次序。 */
class VerticalMinimumColumnLengthTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val baseCss = "html,body,p {margin:0;padding:0} " +
        "body {font-family:monospace;font-size:16px;line-height:24px;text-align:left} " +
        ".v {writing-mode:vertical-rl;text-orientation:upright}"

    @Test
    fun `auto初排和零极小余高都传入三em列长且视口高不是作者高度`() {
        withChapter("<p class='v'>甲乙丙丁戊己</p>") { chapter ->
            val p = assertNotNull(paragraph(styleChapter(chapter)))
            val layout = ParagraphLayout(measurer, ChapterCfiIndex(chapter), { null })
            val content = InlineContent(0)
            val text = p.children.single() as StyledText
            content.addText(text.text, layout.span(p.style, null), p.style.whiteSpace, text.sourcePath)
            val source = content.finish()
            val requests = mutableListOf<Float>()
            val box = FlowBox(0f, 32f, 100f, false)
            val vertical = MeasuredVerticalParagraph(source, p.style, box, VerticalParagraphLayout(measurer)) {
                requests += it
                source to layout.measure(source, p.style, box.copy(width = it))
            }
            for (room in listOf(0f, 1f, 6f, 47f, 48f, 74f)) vertical.measure(room)
            assertEquals(listOf(48f, 48f, 48f, 48f, 48f, 48f, 74f), requests)
        }
    }

    @Test
    fun `显式height32和48仍按作者列长且按全页宽切列`() {
        for (height in listOf(32, 48)) {
            withChapter("<p class='v' style='height:${height}px;margin-left:10px;margin-right:10px'>${"甲乙丙丁戊己".repeat(10)}</p>") { chapter ->
                val pages = paginateChapter(chapter, styleChapter(chapter), 100, 140, measurer, trimTextEdges = false)
                assertTrue(pages.size > 1)
                assertEquals(4, pages.first().lines.size)
                assertEquals(106f, pages.first().lines.first().rect.right, .5f)
                assertEquals(10f, pages.first().lines.last().rect.left, .5f)
                assertTrue(pages.flatMap { it.lines }.all { it.rect.height <= height })
                assertEquals(60, pages.last().endOffset)
            }
        }
    }

    @Test
    fun `零余高先重排并将首个列组保留在当前页底`() = assertSmallRemainder(0)

    @Test
    fun `六像素余高按三em分列且后续页不退化为逐字列`() = assertSmallRemainder(6)

    @Test
    fun 阅读字号放大后页尾不足一列时换页且原文和点击位置连续() {
        val text = "甲乙丙".repeat(10)
        withChapter("<p style='height:94px'>前</p><p class='v'>$text</p>") { chapter ->
            val root = styleChapter(chapter, CssReaderStyle(fontSize = 20f))
            for (contract in listOf(ChapterLayoutContract.RawViewport, ChapterLayoutContract.FrozenPublication)) {
                val pages = paginateChapterWithImageMetadata(chapter, root, 96, 100, measurer,
                    trimTextEdges = false, checkCancellation = {}, layoutContract = contract)
                assertEquals("前", pages.first().sourceText)
                assertTrue(pages.flatMap { it.lines }.all { it.rect.bottom <= 100f })
                assertSourceAndHits(chapter, pages, "前$text")
            }
        }
    }

    private fun assertSmallRemainder(room: Int) {
        val text = "甲乙丙".repeat(10)
        withChapter("<p style='height:${100 - room}px'>前</p><p class='v'>$text</p>") { chapter ->
            val pages = paginateChapter(chapter, styleChapter(chapter), 96, 100, measurer, trimTextEdges = false)
            assertEquals(3, pages.size)
            assertEquals(listOf(4, 4, 2), pages.map { page -> page.lines.count { it.writingMode == CssWritingMode.VerticalRl } })
            assertEquals((100 - room).toFloat(), pages.first().lines[1].rect.top, .5f)
            assertTrue(pages.flatMap { it.lines }.filter { it.writingMode == CssWritingMode.VerticalRl }
                .all { it.endOffset - it.firstOffset == 3 && it.rect.height == 48f })
            assertSourceAndHits(chapter, pages, "前$text")
        }
    }

    @Test
    fun `极小余高带ruby取消后恢复且稳定页不被后续重排修改`() {
        val body = "<p style='height:94px'>前</p><p class='v'><ruby>山<rt>shan</rt></ruby>" +
            "甲乙丙丁戊己".repeat(30) + "</p>"
        withChapter(body) { chapter ->
            val styled = styleChapter(chapter)
            val expected = paginateChapter(chapter, styled, 96, 100, measurer, trimTextEdges = false)
            var checks = 0
            assertFailsWith<CancellationException> {
                paginateChapterWithCancellation(chapter, styled, 96, 100, measurer, trimTextEdges = false,
                    checkCancellation = { if (++checks == 200) throw CancellationException("取消极小余高竖排") })
            }
            assertEquals(200, checks)
            val delivered = mutableListOf<ReaderPage>()
            val snapshots = mutableListOf<Pair<List<ReaderPage>, List<Any?>>>()
            var completed = 0
            val actual = paginateChapterWithCancellation(chapter, styled, 96, 100, measurer, trimTextEdges = false,
                checkCancellation = {}, onStablePages = { added, complete ->
                    delivered.addAll(added)
                    snapshots += delivered.toList() to delivered.map(::value)
                    if (complete) completed++
                })
            assertEquals(1, completed)
            assertEquals(actual.map(::value), delivered.map(::value))
            assertEquals(expected.map(::value), actual.map(::value))
            for ((prefix, values) in snapshots) assertEquals(values, prefix.map(::value))
            assertEquals(1, actual.flatMap { it.lines }.sumOf { it.verticalRubies.size })
            assertSourceAndHits(chapter, actual, "前山" + "甲乙丙丁戊己".repeat(30))
        }
    }

    private fun assertSourceAndHits(chapter: EpubChapter, pages: List<ReaderPage>, text: String) {
        val cfi = ChapterCfiIndex(chapter)
        assertEquals(text, pages.joinToString("") { it.sourceText })
        var offset = 0
        for (page in pages) for (line in page.lines) {
            assertEquals(offset, line.firstOffset)
            offset = line.endOffset
            assertNotNull(cfi.resolve(assertNotNull(line.firstCfi)))
            assertNotNull(cfi.resolve(assertNotNull(line.endCfi)))
            for (glyph in line.verticalGlyphs) {
                if (glyph.rect.center.y >= page.viewportHeight) continue
                val hit = assertNotNull(page.hitTest(glyph.rect.center, cfi))
                assertTrue(hit.offset in line.firstOffset until line.endOffset)
                assertNotNull(cfi.resolve(assertNotNull(hit.cfi)))
            }
        }
        assertEquals(text.length, offset)
    }

    private fun value(page: ReaderPage): Any = listOf(page.firstCfi, page.endCfi, page.sourceText,
        page.lines.map { line -> listOf(line.rect, line.firstOffset, line.endOffset,
            line.verticalGlyphs.map { listOf(it.rect, it.origin, it.layout.layoutInput.text.text) },
            line.verticalRubies.map { ruby -> ruby.glyphs.map { listOf(it.rect, it.origin, it.layout.layoutInput.text.text) } }) })

    private fun paragraph(node: StyledElement): StyledElement? =
        if (node.tag == "p") node else node.children.filterIsInstance<StyledElement>().firstNotNullOfOrNull(::paragraph)

    private fun withChapter(body: String, test: (EpubChapter) -> Unit) =
        withEpubBook(progressBookEntries(listOf(body), baseCss)) { test(it.loadChapter(0)) }
}
