package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class ParagraphLayoutCacheAnnotationTest {
    @Test
    fun 字体布局方向和约束变化时重新测量而同键复用() {
        val cache = ParagraphLayoutCache()
        val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
        val text = androidx.compose.ui.text.AnnotatedString("Cache key")
        var computations = 0
        fun measure(fontKey: String = "font-a", width: Int = 120, direction: LayoutDirection = LayoutDirection.Ltr) =
            cache.measure(measurer, fontKey, text, TextStyle.Default, true, Constraints(maxWidth = width),
                direction, cssDensity, emptyList()) {
                computations++
                measurer.measure(text, TextStyle.Default, constraints = Constraints(maxWidth = width),
                    layoutDirection = direction, skipCache = true)
            }

        val first = measure()
        assertSame(first, measure())
        measure(fontKey = "font-b")
        measure(width = 100)
        measure(direction = LayoutDirection.Rtl)
        assertEquals(4, computations)
        assertEquals(4L, cache.missCount)
        assertEquals(1L, cache.hitCount)
    }

    @Test
    fun 同值同区间的不同标注保留各自类型并可重复命中() {
        val cache = ParagraphLayoutCache()
        val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
        val constraints = Constraints(maxWidth = 120)
        val style = TextStyle.Default
        fun measure(tag: String) = buildAnnotatedString {
            append("ABC")
            addStringAnnotation(tag, "", 0, length)
        }.let { text ->
            cache.measure(measurer, "", text, style, true, constraints, LayoutDirection.Ltr, cssDensity, emptyList()) {
                measurer.measure(text, style, constraints = constraints, skipCache = true)
            }
        }

        val first = measure(ReaderPaintAnnotation)
        val second = measure("other")
        assertEquals(first.getBoundingBox(0), second.getBoundingBox(0))
        assertEquals(ReaderPaintAnnotation, first.layoutInput.text.getStringAnnotations(0, 3).single().tag)
        assertEquals("other", second.layoutInput.text.getStringAnnotations(0, 3).single().tag)
        assertSame(first, measure(ReaderPaintAnnotation))
        assertSame(second, measure("other"))
        assertEquals(2, cache.size)
        assertEquals(2L, cache.hitCount)
    }
}
