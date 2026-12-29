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
    fun 颜色通道计算保留百分比和括号内除号() {
        assertEquals(0x1FDBAFAFu, cssColor("rgba(calc(220 - 1),175,175,calc(12 * 1%))"))
        assertEquals(0x808000FFu, cssColor("rgb(calc(100% / 2) 0 calc(5 * 51) / calc(1 / 2))"))
        assertEquals(0xFFFF0000u, cssColor("rgb(calc(200 + calc(110 / 2)) 0 0)"))
        assertNull(cssColor("rgba(1, 2, 3, calc(1 / 0))"))
        assertNull(cssColor("rgb(calc(8px + 1%) 0 0)"))
        assertNull(cssColor("rgb(calc(1% * 2%) 0 0)"))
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

    @Test
    fun 感知色与极坐标按各自的百分比基准映射到画布() {
        assertEquals(0xFFA371A9u, cssColor("oklab(62% .08 -.06)"))
        assertEquals(0x80A371A9u, cssColor("OKLCH(.62 25% -36.86989765deg / 50%)"))
        assertEquals(0xFFAC81BDu, cssColor("lab(60 20% -20%)"))
        assertEquals(0xFF6D93D3u, cssColor("lch(60% 25% .75turn)"))
        assertEquals(0xFF6D93D3u, cssColor("lch(60 37.5 300grad)"))
        assertEquals(0xFF636363u, cssColor("oklch(50% -.2 1rad)"))
        assertEquals(0x00636363u, cssColor("oklab(.5 none none / none)"))
        assertEquals(0xFF777777u, cssColor("lab(50 0 0)"))
        assertEquals(0xFF1B1B1Bu, cssColor("lab(1e1 0 0)"))
        assertEquals(0xFF239382u, cssColor("oklch(60% 25% 540)"))
        assertEquals(0x80FF0000u, cssColor("rgb( 255\t000  0/50% )"))
        assertEquals(0x80FF0000u, cssColor("rgba( 255 ,0, 0 , .5 )"))
    }

    @Test
    fun 预定义色彩空间在转换到线性光后才裁剪通道() {
        assertEquals(0xFFBF6123u, cssColor("color(display-p3 70% 40% 20%)"))
        assertEquals(0xFFE3A774u, cssColor("color(display-p3-linear .7 .4 .2)"))
        assertEquals(0xFFC9662Bu, cssColor("color(a98-rgb .7 .4 .2)"))
        assertEquals(0xFFF56031u, cssColor("color(prophoto-rgb .7 .4 .2)"))
        // 红通道为 219.505，引擎按最近整数取 220，Chrome 159 输出 219。
        assertEquals(0xFFDC6735u, cssColor("color(rec2020 .7 .4 .2)"))
        assertEquals(0xFF8B8B8Bu, cssColor("color(rec2020 .5 .5 .5)"))
        assertEquals(0xFFBA7875u, cssColor("color(xyz .3 .25 .2)"))
        assertEquals(0xFFBA7875u, cssColor("color(xyz-d65 .3 .25 .2)"))
        assertEquals(0x80B17988u, cssColor("color(xyz-d50 .3 .25 .2 / .5)"))
    }

    @Test
    fun 无效数字或通道位置不能通过平台数值解析() {
        for (invalid in listOf(
            "rgb(12f 0 0)", "hsl(0 10d 50%)", "color(srgb 0x1p-1 0 0)", "lab(50. 0 0)",
            "oklch(.6 .2 25%)", "oklab(1,0,0)", "lab(50 0 0 / 10f)", "lch(30 10 90 1)",
            "rgb(0 1 2/3/4)", "rgb(0, 1, 2,)", "rgb(0, 1 2, 3)", "oklab(1/2 3)", "hsl(520% 10% 50%)",
            "color(lab 0 0 0)", "color(rgb 0 0 0)", "color(hwb 0 0 0)", "color(display-p3 .5 .4 .3 /)",
        )) assertNull(cssColor(invalid), invalid)
    }
}
