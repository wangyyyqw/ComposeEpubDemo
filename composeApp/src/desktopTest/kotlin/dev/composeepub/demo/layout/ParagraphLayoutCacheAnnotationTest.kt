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
