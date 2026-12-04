package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderVerticalGlyph
import dev.composeepub.demo.layout.ReaderVerticalRuby
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame

class VerticalChapterCacheBudgetTest {
    private val chapter = EpubChapter(0, "OPS/chapter.xhtml", EpubElement("html", emptyMap(), emptyList()), emptyList())
    private val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)

    @Test
    fun `竖排共享字形注音列表几何和真实布局跨行只计一次`() {
        val line = line()
        val one = estimate(listOf(page(listOf(line))))
        val shared = estimate(listOf(page(listOf(line, line))))
        assertEquals(192L, shared.bytes - one.bytes)

        val independent = independentGeometry(line)
        val separate = estimate(listOf(page(listOf(line, independent))))
        // 两个正文/注音字形列表、一个注音列表、两个字形对象和一个注音对象。
        assertEquals(3 * 32L + 2 * 96L + 48L, separate.bytes - shared.bytes)
    }

    @Test
    fun `相同内容的独立正文与注音真实布局仍分别计费`() {
        val line = line()
        val sameLayouts = independentGeometry(line)
        val text = layout("12")
        val ruby = layout("山")
        assertNotSame(line.verticalGlyphs.single().layout, text)
        assertNotSame(line.verticalRubies.single().glyphs.single().layout, ruby)
        val separateLayouts = sameLayouts.copy(
            verticalGlyphs = listOf(sameLayouts.verticalGlyphs.single().copy(layout = text)),
            verticalRubies = listOf(sameLayouts.verticalRubies.single().copy(
                glyphs = listOf(sameLayouts.verticalRubies.single().glyphs.single().copy(layout = ruby)),
            )),
        )
        val shared = estimate(listOf(page(listOf(line, sameLayouts))))
        val separate = estimate(listOf(page(listOf(line, separateLayouts))))
        assertEquals(layoutBytes(text) + layoutBytes(ruby), separate.bytes - shared.bytes)
    }

    @Test
    fun `竖排跨批共享与独立几何和布局在任意分批下与整章计量等值`() {
        val shared = line()
        val geometry = independentGeometry(shared)
        val separate = line()
        val pages = listOf(page(listOf(shared)), page(listOf(shared, geometry)), page(listOf(separate)), page(listOf(geometry)))
        for (mask in 0 until (1 shl (pages.size - 1))) {
            val meter = ChapterPayloadMeter(chapter, 1234L)
            var start = 0
            for (end in 1..pages.size) if (end == pages.size || mask and (1 shl (end - 1)) != 0) {
                meter.append(emptyList())
                meter.append(pages.subList(start, end))
                assertEquals(estimate(pages.take(end)), meter.estimate(emptyMap()), "分批掩码 $mask，第 $end 页")
                start = end
            }
        }
    }

    private fun line(): ReaderLine {
        val host = layout("12")
        val glyph = ReaderVerticalGlyph(0, 2, Rect(0f, 0f, 20f, 20f), layout("12"), Offset.Zero, 0f, combined = true)
        val ruby = ReaderVerticalGlyph(0, 1, Rect(20f, 0f, 30f, 10f), layout("山"), Offset(20f, 0f), 0f)
        return ReaderLine(0, 2, Rect(0f, 0f, 20f, 20f), 0f, emptyList(), emptyList(), false, null, null,
            0, 2, host, Offset.Zero, CssWritingMode.VerticalRl, listOf(glyph), listOf(ReaderVerticalRuby(0, 2, listOf(ruby))))
    }

    private fun independentGeometry(line: ReaderLine): ReaderLine = line.copy(
        verticalGlyphs = line.verticalGlyphs.map { it.copy() },
        verticalRubies = line.verticalRubies.map { ruby -> ruby.copy(glyphs = ruby.glyphs.map { it.copy() }) },
    )

    private fun layout(text: String): TextLayoutResult = measurer.measure(AnnotatedString(text), skipCache = true)

    private fun layoutBytes(layout: TextLayoutResult): Long = 128L + layout.layoutInput.text.length * 26L + layout.lineCount * 64L

    private fun estimate(pages: List<ReaderPage>): ChapterPayloadEstimate = estimateChapterPayload(chapter, pages, emptyMap(), 1234L)

    private fun page(lines: List<ReaderLine>): ReaderPage = ReaderPage(0, chapter.path, 100, 100, 0, 2, "12", null, null,
        lines, emptyList(), emptyList(), emptyList())
}
