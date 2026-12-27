package dev.composeepub.demo.layout

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame

class LeadingTextMetricsTest {
    private val style = TextStyle(fontSize = 20.sp, lineHeight = 34.sp)

    @Test
    fun `完整字体字号跨度和方向决定显式行高复用`() {
        val cache = ChapterTextMetrics()
        val resolver = createFontFamilyResolver()
        val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr, cacheSize = 0)
        val mixed = buildAnnotatedString {
            append("A\u0301")
            withStyle(SpanStyle(fontFamily = FontFamily.Serif, fontSize = 30.sp)) { append("甲！") }
        }
        var calls = 0
        fun check(text: AnnotatedString, style: TextStyle, direction: LayoutDirection) {
            val expected = measurer.measure(text, style, overflow = TextOverflow.Visible, softWrap = false,
                layoutDirection = direction)
            val actual = cache.leading(text, style, expected.layoutInput) { calls++; expected }
            val rect = expected.getCursorRect(0)
            assertEquals(FontExtents(expected.firstBaseline - rect.top, rect.bottom - expected.firstBaseline), actual)
        }
        repeat(2) { check(mixed, style, LayoutDirection.Ltr) }
        assertEquals(1, calls)
        check(mixed, style.copy(lineHeight = 38.sp), LayoutDirection.Ltr)
        check(mixed, style, LayoutDirection.Rtl)
        check(AnnotatedString(mixed.text), style, LayoutDirection.Ltr)
        assertEquals(4, calls)
    }

    @Test
    fun `裁边高度按完整注解样式方向和解析器复用且长输入绕过缓存`() {
        val cache = ChapterTextMetrics()
        val resolver = createFontFamilyResolver()
        val other = createFontFamilyResolver()
        assertNotSame(resolver, other)
        val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr, cacheSize = 0)
        val text = AnnotatedString("A甲")
        fun check(text: AnnotatedString, expectedCalls: Int = 1, sampleStyle: TextStyle = style,
                  direction: LayoutDirection = LayoutDirection.Ltr, fonts: FontFamily.Resolver = resolver) {
            val measured = measurer.measure(text, sampleStyle, overflow = TextOverflow.Visible, softWrap = false,
                layoutDirection = direction, fontFamilyResolver = fonts)
            var calls = 0
            repeat(2) {
                val height = cache.trimHeight(text, sampleStyle, measured.layoutInput) { calls++; measured }
                assertEquals(measured.multiParagraph.height, height)
            }
            assertEquals(expectedCalls, calls)
        }
        check(text)
        check(text, sampleStyle = style.copy(fontSize = 24.sp))
        check(text, direction = LayoutDirection.Rtl)
        check(buildAnnotatedString {
            append("A")
            withStyle(SpanStyle(fontSize = 30.sp)) { append("甲") }
        })
        check(text, fonts = other)
        check(AnnotatedString("甲".repeat(128)))
        check(AnnotatedString("甲".repeat(129)), expectedCalls = 2)
    }

    @Test
    fun `行高和裁边共享十六项上限且按最近命中顺序淘汰`() {
        val cache = ChapterTextMetrics()
        val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
        val lines = (0..16).map {
            measurer.measure(AnnotatedString("第${it}行"), style, overflow = TextOverflow.Visible, softWrap = false)
        }
        var calls = 0
        fun trim(index: Int) {
            val input = lines[index].layoutInput
            cache.trimHeight(input.text, style, input) { calls++; lines[index] }
        }
        for (index in 0..15) trim(index)
        trim(0)
        val last = lines.last()
        cache.leading(last.layoutInput.text, style, last.layoutInput) { last }
        trim(0)
        assertEquals(16, calls)
        trim(1)
        assertEquals(17, calls)
    }

    @Test
    fun `仅有总高时仍测量光标上下沿且之后可共享总高`() {
        val cache = ChapterTextMetrics()
        val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
        val text = AnnotatedString("甲A")
        val layout = measurer.measure(text, style, overflow = TextOverflow.Visible, softWrap = false)
        val input = layout.layoutInput
        cache.trimHeight(text, style, input) { layout }
        var calls = 0
        repeat(2) { cache.leading(text, style, input) { calls++; layout } }
        assertEquals(1, calls)
        assertEquals(layout.multiParagraph.height, cache.trimHeight(text, style, input) { error("不应重测") })
    }

    @Test
    fun `不同解析器各自重算相同显式行高输入`() {
        val resolver = createFontFamilyResolver()
        val otherResolver = createFontFamilyResolver()
        assertNotSame(resolver, otherResolver)
        val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr, cacheSize = 0)
        val text = AnnotatedString("A\u0301，甲")
        val cache = ChapterTextMetrics()
        val first = measurer.measure(text, style, overflow = TextOverflow.Visible, softWrap = false)
        cache.leading(text, style, first.layoutInput) { first }
        val other = measurer.measure(text, style, overflow = TextOverflow.Visible, softWrap = false,
            fontFamilyResolver = otherResolver)
        var calls = 0
        repeat(2) { cache.leading(text, style, other.layoutInput) { calls++; other } }
        assertEquals(1, calls)
    }
}
