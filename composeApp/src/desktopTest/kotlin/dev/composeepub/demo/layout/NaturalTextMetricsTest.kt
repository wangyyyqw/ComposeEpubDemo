package dev.composeepub.demo.layout

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 通过正式分页验证自然范围、CSS 行高与实际绘制 baseline 的共同消费者。 */
class NaturalTextMetricsTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 仅同一章节的相同样式字串和方向复用度量() {
        val cache = ChapterTextMetrics()
        var calls = 0
        fun measure(value: String, direction: LayoutDirection = LayoutDirection.Ltr) =
            cache.natural(AnnotatedString(value), TextStyle.Default, direction) {
                NaturalFontExtents((++calls).toFloat(), 2f)
            }
        assertEquals(measure("汉字"), measure("汉字"))
        measure("汉字", LayoutDirection.Rtl)
        measure("汉文")
        assertEquals(3, calls)
        repeat(256) { measure(it.toString()) }
        assertEquals(260f, measure("汉字").ascent)
    }

    @Test
    fun `显式小数行高保持自然基线比例和连续分页`() {
        val chapter = chapter("p { line-height: 40.75px }", EpubText("Alpha\nAlpha\nAlpha"))
        val pages = pages(chapter, height = 85)
        assertEquals(listOf(2, 1), pages.map { it.lines.size })
        for (line in pages.flatMap(ReaderPage::lines)) {
            val raw = naturalReference(line)
            assertEquals(40.75f, line.rect.height, 0.001f)
            assertEquals(line.rect.top + raw.ascent + (40.75f - raw.ascent - raw.descent) / 2f, line.baseline, 0.001f)
            assertDrawingBaseline(line)
        }
        assertSource(pages, "Alpha\nAlpha\nAlpha")
    }

    @Test
    fun `normal行高分别取整两侧而自然baseline保留小数`() {
        var fractionalBaseline = false
        for (size in listOf(17.25f, 18.4f, 21.75f)) {
            val chapter = chapter("p { font-size: ${size}px; line-height: normal }", EpubText("Alpha\nAlpha"))
            val pages = pages(chapter)
            for (line in pages.single().lines) {
                val raw = naturalReference(line)
                val expectedHeight = (raw.ascent.roundToInt() + raw.descent.roundToInt()).toFloat()
                assertEquals(expectedHeight, line.rect.height, 0.001f)
                assertEquals(line.rect.top + raw.ascent, line.baseline, 0.001f)
                fractionalBaseline = fractionalBaseline || abs(raw.ascent - raw.ascent.roundToInt()) > 0.001f
                assertDrawingBaseline(line)
            }
            assertSource(pages, "Alpha\nAlpha")
        }
        assertTrue(fractionalBaseline, "测试必须实际经过小数字体自然度量")
    }

    @Test
    fun `混合脚本粗斜体fallback范围参与正式normal行框`() {
        val emphasis = EpubElement("em", emptyMap(), listOf(EpubText("漢字 אבג العربية")))
        val chapter = chapter(
            "p { line-height: normal } em { font-family: sans-serif; font-size: 25.6px; font-weight: 700; font-style: italic }",
            EpubText("A "), emphasis, EpubText(" Z"),
        )
        val page = pages(chapter).single()
        val line = page.lines.single()
        val raw = naturalReference(line)
        assertEquals(raw.ascent.roundToInt() + raw.descent.roundToInt().toFloat(), line.rect.height, 0.001f)
        assertEquals(raw.ascent, line.baseline, 0.001f)
        assertDrawingBaseline(line)
        assertSource(listOf(page), "A 漢字 אבג العربية Z")
    }

    @Test
    fun `基线位移沿用原生自然范围且页边裁切不增加第二次位移`() {
        val raised = EpubElement("span", emptyMap(), listOf(EpubText("2")))
        val chapter = chapter(
            "p { line-height: 42.5px } span { font-size: 12.75px; vertical-align: super; line-height: normal }",
            EpubText("A"), raised, EpubText("Z"),
        )
        val full = pages(chapter).single().lines.single()
        val trimmed = pages(chapter, trim = true).single().lines.single()
        assertEquals(42.5f, full.rect.height, 0.001f)
        assertEquals(full.baseline, trimmed.baseline, 0.001f)
        assertDrawingBaseline(full)
        assertDrawingBaseline(trimmed)
        assertSource(pages(chapter), "A2Z")
    }

    private fun naturalReference(line: ReaderLine): NaturalFontExtents {
        val input = line.textLayout.layoutInput
        val style = input.style.copy(lineHeight = TextUnit.Unspecified, textIndent = TextIndent.None, textAlign = TextAlign.Start)
        fun measure(text: AnnotatedString): NaturalFontExtents {
            val result = measurer.measure(text, style, overflow = TextOverflow.Visible, softWrap = false,
                layoutDirection = input.layoutDirection, density = cssDensity)
            val cursor = result.getCursorRect(0)
            return NaturalFontExtents(result.firstBaseline - cursor.top, cursor.bottom - result.firstBaseline)
        }
        val strut = measure(AnnotatedString("x"))
        val end = line.layoutEnd - if (line.hardBreak) 1 else 0
        val raw = measure(input.text.subSequence(line.layoutStart, end))
        return NaturalFontExtents(maxOf(strut.ascent, raw.ascent), maxOf(strut.descent, raw.descent))
    }

    private fun assertDrawingBaseline(line: ReaderLine) {
        val row = line.textLayout.getLineForOffset(line.layoutStart)
        assertEquals(line.baseline, line.textLayout.getLineBaseline(row) + line.layoutOrigin.y, 0.001f)
    }

    private fun assertSource(pages: List<ReaderPage>, text: String) {
        assertEquals(text, pages.joinToString("") { it.sourceText })
        assertEquals(0, pages.first().firstOffset)
        assertEquals(text.length, pages.last().endOffset)
        pages.forEach { page ->
            assertNotNull(page.firstCfi)
            assertNotNull(page.endCfi)
            assertEquals(page.firstCfi, page.lines.first().firstCfi)
            assertEquals(page.endCfi, page.lines.last().endCfi)
        }
        pages.zipWithNext().forEach { (first, next) -> assertEquals(first.endOffset, next.firstOffset) }
    }

    private fun pages(chapter: EpubChapter, height: Int = 400, trim: Boolean = false) = paginateChapter(
        chapter, styleChapter(chapter, baseLineHeight = null), 320, height, measurer, trimTextEdges = trim,
    )

    private fun chapter(css: String, vararg content: EpubNode): EpubChapter {
        val path = "EPUB/chapter.xhtml"
        val paragraph = EpubElement("p", emptyMap(), content.toList())
        val body = EpubElement("body", emptyMap(), listOf(paragraph))
        return EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(body)), listOf(EpubStyleSheet(path,
            "html, body, p { margin: 0; padding: 0 } p { font-family: serif; font-size: 18.4px; white-space: pre-wrap } $css")))
    }
}
