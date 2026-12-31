package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 正式分页输出的小数字号必须同时用于绘制、自然范围和来源命中。 */
class FractionalFontSizeTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 无单位零字号不占宽且保留行内正字号和原文() {
        val source = chapter(16f, EpubText("甲"),
            EpubElement("span", mapOf("style" to "font-size:12px"), listOf(EpubText("局部"))),
            EpubText("乙"), paragraphClass = "zero")
        val book = source.copy(styleSheets = source.styleSheets + EpubStyleSheet(source.path, ".zero{font-size:0}"))
        val reader = CssReaderStyle(fontSize = 18f)
        val actual = paginateChapter(book, styleChapter(book, reader), 300, 200, measurer, trimTextEdges = false).single()
        val reference = chapter(12f, EpubText("局部"))
        val expected = paginateChapter(reference, styleChapter(reference), 300, 200, measurer, trimTextEdges = false).single()
        assertEquals("甲局部乙", actual.sourceText)
        assertEquals(0f.sp, actual.lines.single().textLayout.layoutInput.style.fontSize)
        assertEquals(expected.lines.single().rect.width, actual.lines.single().rect.width, .01f)
    }

    @Test
    fun `阅读字号替换段落固定字号且保留行内小数字号与来源`() {
        val content = arrayOf<EpubNode>(
            EpubElement("span", mapOf("style" to "font-size:25.2px"), listOf(EpubText("25.2：海潮"))),
            EpubElement("span", mapOf("style" to "font-size:12.75px"), listOf(EpubText("12.75：归帆"))),
            EpubElement("span", emptyMap(), listOf(EpubText("，18.4正文。"))),
        )
        val chapter = chapter(18.4f, *content, paragraphClass = "fractional")
        val style = CssReaderStyle(fontSize = 18f, lineHeightMultiplier = null, justifyUnspecifiedProse = false)
        val actual = paginateChapter(chapter, styleChapter(chapter, style, baseLineHeight = null),
            600, 200, measurer, trimTextEdges = false).single()
        val referenceChapter = chapter(18f, *content)
        val reference = paginateChapter(referenceChapter, styleChapter(referenceChapter, baseLineHeight = null),
            600, 200, measurer, trimTextEdges = false).single()
        val line = actual.lines.single()
        val layout = line.textLayout
        assertEquals(18f.sp, layout.layoutInput.style.fontSize)
        assertEquals(reference.lines.single().textLayout.layoutInput.text, layout.layoutInput.text)
        assertEquals(reference.lines.single().rect.width, line.rect.width)
        for (offset in layout.layoutInput.text.indices) {
            assertEquals(reference.lines.single().textLayout.getBoundingBox(offset), layout.getBoundingBox(offset))
        }
        assertEquals(reference.firstCfi, actual.firstCfi)
        assertEquals(reference.endCfi, actual.endCfi)
        assertSourceHits(chapter, listOf(actual), "25.2：海潮12.75：归帆，18.4正文。")
    }

    @Test
    fun `同质任意小数字号与无字号跨度的真实测量严格一致`() {
        for (size in listOf(25.2f, 18.4f)) {
            val chapter = chapter(size, EpubText("Fractional HHH"))
            val page = pages(chapter).single()
            val line = page.lines.single()
            val layout = line.textLayout
            val input = layout.layoutInput
            assertEquals(size.sp, input.style.fontSize)
            assertTrue(input.text.spanStyles.all { it.item.fontSize == TextUnit.Unspecified })
            val plain = measurer.measure(
                text = AnnotatedString(input.text.text), style = input.style, constraints = input.constraints,
                overflow = input.overflow, softWrap = input.softWrap, maxLines = input.maxLines,
                density = input.density, layoutDirection = input.layoutDirection,
            )
            assertEquals(plain.getLineEnd(0), layout.getLineEnd(0))
            assertEquals(plain.getLineBaseline(0), layout.getLineBaseline(0))
            for (offset in input.text.indices) assertEquals(plain.getBoundingBox(offset), layout.getBoundingBox(offset))
            assertSourceHits(chapter, listOf(page), "Fractional HHH")
        }
    }

    @Test
    fun `局部混合小数字号与嵌套相对字号形成不重叠最终Em跨度`() {
        val nested = EpubElement("b", mapOf("style" to "font-size:.5em"), listOf(EpubText("CC")))
        val local = EpubElement("span", mapOf("style" to "font-size:25.6px;color:red"),
            listOf(EpubText("BB"), nested, EpubText("DD")))
        val chapter = chapter(18.4f, EpubText("AA"), local, EpubText("EE"))
        val page = pages(chapter).single()
        val layout = page.lines.single().textLayout
        val input = layout.layoutInput
        val spans = input.text.spanStyles
        val sizes = listOf(18.4f, 25.6f, 12.8f, 25.6f, 18.4f)
        assertEquals(5, spans.size)
        assertEquals((0..8 step 2).toList(), spans.map { it.start })
        assertEquals((2..10 step 2).toList(), spans.map { it.end })
        for ((index, span) in spans.withIndex()) {
            if (index == 0 || index == 4) assertEquals(TextUnit.Unspecified, span.item.fontSize)
            else assertEquals(sizes[index] / 18.4f, span.item.fontSize.value)
            assertRunAdvance(layout, index, sizes[index])
        }
        assertEquals(FontWeight.Bold, spans[2].item.fontWeight)
        assertEquals(Color.Red, spans[2].item.color)
        assertEquals(input.text.length, input.text.getStringAnnotations(ReaderPaintAnnotation, 0, input.text.length)
            .sumOf { it.end - it.start })
        assertSourceHits(chapter, listOf(page), "AABBCCDDEE")
    }

    @Test
    fun `无绝对字号直接复用原文而混合重叠跨度只转换Sp`() {
        val plain = AnnotatedString("ABC")
        assertSame(plain, plain.relativeFontSizes(16f))
        val builder = AnnotatedString.Builder(plain)
        builder.addStringAnnotation("source", "原文", 0, 3)
        builder.addStyle(SpanStyle(color = Color.Red), 0, 3)
        builder.addStyle(SpanStyle(fontSize = 1.5.em), 1, 3)
        val original = builder.toAnnotatedString()
        assertSame(original, original.relativeFontSizes(16f))

        builder.addStyle(SpanStyle(fontSize = 8.sp), 0, 2)
        val mixed = builder.toAnnotatedString().relativeFontSizes(16f)
        assertEquals(original.spanStyles + AnnotatedString.Range(SpanStyle(fontSize = .5.em), 0, 2), mixed.spanStyles)
        assertEquals(original.getStringAnnotations(0, 3), mixed.getStringAnnotations(0, 3))
    }

    @Test
    fun `字号映射保留字符串链接和绘制来源全部注解`() {
        val builder = AnnotatedString.Builder("AB")
        val span = SpanStyle(fontSize = 18.4.sp, color = Color.Red, fontWeight = FontWeight.Bold)
        builder.addStyle(span, 0, 2)
        builder.addStringAnnotation("source", "unchanged", 0, 1)
        builder.addReaderPaint(ReaderPaintStyle(0xFFFF0000u, null, true), 0, 2)
        builder.addLink(LinkAnnotation.Url("https://example.com/chapter"), 0, 2)
        val original = builder.toAnnotatedString()
        val result = original.relativeFontSizes(18.4f)
        assertEquals(original.text, result.text)
        assertEquals(listOf(AnnotatedString.Range(span.copy(fontSize = TextUnit.Unspecified), 0, 2)), result.spanStyles)
        assertEquals(original.getStringAnnotations(0, 2), result.getStringAnnotations(0, 2))
        assertEquals(original.getLinkAnnotations(0, 2), result.getLinkAnnotations(0, 2))
    }

    @Test
    fun `零根字号的正局部字号保留有限Sp及完整来源`() {
        val local = EpubElement("span", mapOf("style" to "font-size:25.2px"), listOf(EpubText("BB")))
        val chapter = chapter(0f, EpubText("A"), local, EpubText("C"))
        val page = pages(chapter).single()
        val line = page.lines.single()
        val input = line.textLayout.layoutInput
        assertEquals(0.sp, input.style.fontSize)
        assertEquals(listOf(0.sp, 25.2.sp, 0.sp), input.text.spanStyles.map { it.item.fontSize })
        assertTrue(input.text.spanStyles.all { it.item.fontSize.value.isFinite() })
        assertTrue(line.rect.width > 0f)
        assertSourceHits(chapter, listOf(page), "ABBC")
    }

    @Test
    fun `小数字号跨页保持原文UTF16和CFI连续`() {
        val source = "Alpha 漢字 ".repeat(18).trimEnd()
        val chapter = chapter(18.4f, EpubText(source))
        val pages = pages(chapter, height = 65)
        assertTrue(pages.size > 1)
        assertSourceHits(chapter, pages, source)
        pages.zipWithNext().forEach { (first, next) -> assertEquals(first.endOffset, next.firstOffset) }
        for (page in pages) for (line in page.lines) {
            val row = line.textLayout.getLineForOffset(line.layoutStart)
            // 正式原点直接保存两条基线之差，不能假定 Float 的减后加能精确还原被减数。
            assertEquals(line.baseline - line.textLayout.getLineBaseline(row), line.layoutOrigin.y)
        }
    }

    private fun assertRunAdvance(layout: androidx.compose.ui.text.TextLayoutResult, index: Int, size: Float) {
        val input = layout.layoutInput
        val span = input.text.spanStyles[index]
        val reference = measurer.measure(
            text = input.text.text.substring(span.start, span.end),
            style = input.style.merge(span.item.copy(fontSize = size.sp)),
            softWrap = false, density = input.density, layoutDirection = input.layoutDirection,
        )
        val actual = layout.getBoundingBox(span.end - 1).right - layout.getBoundingBox(span.start).left
        assertEquals(reference.getBoundingBox(span.end - span.start - 1).right, actual, 0.0001f)
    }

    private fun assertSourceHits(chapter: EpubChapter, pages: List<ReaderPage>, source: String) {
        assertEquals(source, pages.joinToString("") { it.sourceText })
        val index = ChapterCfiIndex(chapter)
        for (page in pages) {
            assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(index.resolve(assertNotNull(page.endCfi)))
            for (offset in page.firstOffset until page.endOffset) {
                val bounds = page.boundsForRange(offset, offset + 1).singleOrNull() ?: continue
                val hit = assertNotNull(page.hitTest(bounds.center, index))
                assertEquals(offset, hit.offset)
                assertNotNull(index.resolve(assertNotNull(hit.cfi)))
            }
        }
    }

    private fun pages(chapter: EpubChapter, height: Int = 200) = paginateChapter(
        chapter, styleChapter(chapter, baseLineHeight = null), 320, height, measurer, trimTextEdges = false,
    )

    private fun chapter(size: Float, vararg content: EpubNode, paragraphClass: String? = null): EpubChapter {
        val path = "EPUB/fractional-font.xhtml"
        val attributes = paragraphClass?.let { mapOf("class" to it) }.orEmpty()
        val body = EpubElement("body", emptyMap(), listOf(EpubElement("p", attributes, content.toList())))
        return EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(body)), listOf(EpubStyleSheet(path,
            "html,body,p { margin:0;padding:0 } p { font-family:monospace;font-size:${size}px;line-height:normal } " +
                ".fractional { font-size:${size}px }")), "/6/2")
    }
}
