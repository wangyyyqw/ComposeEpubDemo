package dev.composeepub.demo.layout

import androidx.compose.ui.text.font.FontFamily
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssVerticalAlign
import kotlin.test.Test
import kotlin.test.assertEquals

class FontSizeAdjustTest {
    @Test
    fun `used字号使用注册度量并按零点五回退`() {
        assertEquals(27f, CssStyle(fontSize = 18f, fontSizeAdjust = .75f).usedFontSize())
        assertEquals(18f * 2f / .514f, CssStyle(fontSize = 18f, fontSizeAdjust = 2f).usedFontSize(.514f))
        assertEquals(18f, CssStyle(fontSize = 18f).usedFontSize(.514f))
        assertEquals(27f, CssStyle(fontSize = 18f, fontSizeAdjust = .75f).usedFontSize(0f))
    }

    @Test
    fun `冻结零值和非法比例保持原字号且零字号不放大`() {
        for (adjust in listOf(0f, -.5f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertEquals(18f, CssStyle(fontSize = 18f, fontSizeAdjust = adjust).usedFontSize(.514f))
        }
        assertEquals(0f, CssStyle(fontSize = 0f, fontSizeAdjust = .75f).usedFontSize(.514f))
    }

    @Test
    fun `上下标偏移沿用原CSS字号而不随字形调整放大`() {
        for ((align, expected) in listOf(CssVerticalAlign.Superscript to 7f, CssVerticalAlign.Subscript to -4.6f)) {
            val css = CssStyle(fontSize = 18f, fontSizeAdjust = .75f, verticalAlign = align)
            val used = css.usedFontSize()
            val span = css.toSpanStyle(null, FontFamily.Default, used)
            assertEquals(expected, span.baselineShift!!.multiplier * used, .0001f)
        }
    }
}
