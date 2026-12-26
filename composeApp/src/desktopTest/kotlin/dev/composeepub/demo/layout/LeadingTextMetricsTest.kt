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
