package dev.composeepub.demo.css

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CssColorTest {
    @Test
    fun 文字叠色在各透明度下与画布合成一致() {
        for (background in listOf(0xFF09B5F7u, 0x730AB2F0u, 0x00112233u)) {
            for (alpha in 0u..255u) {
                val foreground = (alpha shl 24) or 0x00FE7702u
                val expected = Color(foreground.toInt()).compositeOver(Color(background.toInt())).toArgb()
                assertEquals(expected.toUInt(), foreground.overColor(background))
            }
        }
    }

    @Test
    fun 短色值逐位展开且透明度移到首位() {
        assertEquals(0xFFAABBCCu, cssColor("#ABC"))
        assertEquals(0xDDAABBCCu, cssColor("#abcd"))
        assertEquals(0xFF12AB34u, cssColor("#12AB34"))
        assertEquals(0x5612AB34u, cssColor("#12ab3456"))
    }

    @Test
    fun 现代颜色按画布的八位通道转换() {
        assertEquals(0x80FF4000u, cssColor("color(srgb 1 .25 0 / 50%)"))
        assertEquals(0xFFBC00FFu, cssColor("color(srgb-linear 50% 0 1)"))
        assertEquals(0xFF00FF00u, cssColor("color(SRGB none 100% 0)"))
        assertEquals(0x0000FF00u, cssColor("color(srgb 0 1 0 / none)"))
        assertEquals(0xFFFF0000u, cssColor("color(srgb 2 -.4 0)"))
        assertEquals(0xFFFF0000u, cssColor("rgb(255 none 0)"))
        assertEquals(0xFFFF0000u, cssColor("hsl(none 100% 50%)"))
        assertEquals(0x8000BF00u, cssColor("hwb(120 none 25% / 50%)"))
        assertEquals(0xFFDBDBDBu, cssColor("hwb(0 180% 30%)"))
    }

    @Test
    fun 非法颜色通道与旧式逗号语法不能混用() {
        for (invalid in listOf(
            "color(srgb 0 .2)", "color(srgb 0 0 1 0)", "color(srgb 0,1,0)", "color(srgb 0 1 0 / 1 / .2)",
            "color(unknown 0 1 0)", "rgb(none,0,0)", "rgba(1,2,3,none)", "hsla(none,0%,50%,1)",
            "#ab", "#12233", "#aag", "#012345g0",
        )) assertNull(cssColor(invalid), invalid)
    }

    @Test
    fun `hsl supports comma modern slash and hue units`() {
        assertEquals(0xFFFF0000u, cssColor("hsl(0, 100%, 50%)"))
        assertEquals(0x8000FF00u, cssColor("hsl(120 100% 50% / 50%)"))
        assertEquals(0x4000FFFFu, cssColor("hsla(0.5turn,100%,50%,25%)"))
        assertEquals(0xFF80FF00u, cssColor("hsl(100grad 100% 50%)"))
    }

    @Test
    fun `hsl clamps channels and normalizes negative hue`() {
        assertEquals(0xFF00FF00u, cssColor("hsl(-240deg, 120%, 50%)"))
        assertEquals(0xFF808080u, cssColor("hsl(1rad 0% 50%)"))
    }

    @Test
    fun `hsl rejects missing percent channels and malformed alpha`() {
        assertNull(cssColor("hsl(120, 1, 50%)"))
        assertNull(cssColor("hsl(120 100% 50% / nope)"))
        assertNull(cssColor("hsl(120 100% 50% / 50% / 20%)"))
    }

    @Test
    fun `现代颜色支持数值通道和白度黑度归一化`() {
        assertEquals(0xFFFF0000u, cssColor("hsl(0 100 50)"))
        assertEquals(0xFFFF0000u, cssColor("rgb(100% 0 0)"))
        assertEquals(0x8033B333u, cssColor("hwb(120 20% 30% / 50%)"))
        assertEquals(0xFF808080u, cssColor("hwb(0 80 80)"))
    }

    @Test
    fun `无效颜色不能覆盖前面的有效声明`() {
        assertNull(cssColor("hsl(0 100% 50% 0.4)"))
        assertNull(cssColor("hsl(0,,100%,50%)"))
        assertNull(cssColor("hsl(0,100%,50%,)"))
        assertNull(cssColor("hsl(0 100% 50% / )"))
        assertNull(cssColor("rgb(100%,0,0)"))
        assertNull(cssColor("hwb(120,20%,30%)"))
    }
}
