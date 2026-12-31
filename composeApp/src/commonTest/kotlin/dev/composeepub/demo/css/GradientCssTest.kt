package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GradientCssTest {
    @Test
    fun 对角方向与固定角度在样式比较和复制时保持区别() {
        fun gradient(direction: String) = assertNotNull(styled(
            ".box{background-image:linear-gradient($direction,red,blue)}",
        ).find("div").style.backgroundGradient as? CssLinearGradient)
        val corner = gradient("TO TOP RIGHT")
        val angle = gradient("45deg")
        assertEquals(45f, corner.angleDegrees)
        assertEquals(corner, gradient("to right top"))
        assertEquals(2, setOf(corner, angle).size)
        assertEquals(corner, corner.copy())
        assertEquals(gradient("135deg"), corner.copy(angleDegrees = 135f))
        assertEquals(angle, CssLinearGradient(45f, angle.stops))
    }

    @Test
    fun 混合长度色标在复制和比较时保留原计算式() {
        fun gradient(stop: String) = assertNotNull(styled(
            ".box{background-image:linear-gradient(red $stop,blue)}",
        ).find("div").style.backgroundGradient as? CssLinearGradient)
        val first = gradient("calc(50% - 10px)")
        assertEquals(first, first.copy(stops = first.stops.toList()))
        assertEquals(first, gradient("calc(50% - 10px)"))
        assertEquals(3, setOf(first, gradient("calc(50% - 20px)"), gradient("0px")).size)
        val explicit = first.stops.toMutableList()
        explicit[0] = explicit[0].copy(position = .25f)
        assertEquals(gradient("25%"), first.copy(stops = explicit))
    }

    @Test
    fun 渐变识别颜色函数边界且无效色标不覆盖已有声明() {
        val css = ".box {background-image: linear-gradient(rgb(1,2,3)40%,yellow);"
        for (bad in listOf("red,wrong,blue", "10% red,blue", "red 0 20% 80%,blue", "red 10% blue,teal", "red,blue 20 30")) {
            val style = styled(css + "background-image:linear-gradient($bad)}").find("div").style
            val stops = assertNotNull(style.backgroundGradient, bad).stops
            assertEquals(listOf(0xFF010203u, 0xFFFFFF00u), stops.map { it.color }, bad)
            assertEquals(.4f, stops.first().position)
        }
    }

    @Test
    fun `背景简写解析纯色与线性渐变`() {
        val style = styled(".box { background: #eeeeee linear-gradient(to right, #ff0000, #0000ff) }").find("div").style
        assertEquals(0xFFEEEEEEu, style.backgroundColor)
        val gradient = assertNotNull(style.backgroundGradient as? CssLinearGradient)
        assertEquals(90f, gradient.angleDegrees)
        assertEquals(listOf(0xFFFF0000u, 0xFF0000FFu), gradient.stops.map { it.color })
        assertTrue(gradient.stops.all { it.position == null && it.positionPx == null })
    }

    @Test
    fun `线性渐变角度单位与百分比色标`() {
        val style = styled(".box { background-image: linear-gradient(0.5turn, red 10%, blue 90%) }").find("div").style
        val gradient = assertNotNull(style.backgroundGradient as? CssLinearGradient)
        assertEquals(180f, gradient.angleDegrees)
        assertEquals(.1f, gradient.stops[0].position)
        assertEquals(.9f, gradient.stops[1].position)
        assertEquals(0xFFFF0000u, gradient.stops[0].color)
    }

    @Test
    fun `径向渐变形状与中心位置`() {
        val circle = styled(".box { background-image: radial-gradient(circle at left top, #fff, #000) }").find("div").style
        val c = assertNotNull(circle.backgroundGradient as? CssRadialGradient)
        assertEquals(CssRadialShape.Circle, c.shape)
        assertEquals(0f, c.centerX.value)
        assertEquals(0f, c.centerY.value)
        val ellipse = styled(".box { background-image: radial-gradient(ellipse at 30% 70%, red, blue 50%) }").find("div").style
        val e = assertNotNull(ellipse.backgroundGradient as? CssRadialGradient)
        assertEquals(CssRadialShape.Ellipse, e.shape)
        assertEquals(30f, e.centerX.value)
        assertEquals(70f, e.centerY.value)
        assertEquals(.5f, e.stops[1].position)
    }

    @Test
    fun 径向中心按轴解析关键词与四值边距且非法位置不覆盖旧声明() {
        fun radial(position: String) = assertNotNull(styled(
            ".box{background:radial-gradient(circle at top right,red,blue);" +
                "background-image:radial-gradient(at $position,blue,red)}",
        ).find("div").style.backgroundGradient as? CssRadialGradient)
        fun center(position: String) = radial(position).let { it.centerX.resolve(240f) to it.centerY.resolve(40f) }
        assertEquals(240f to 0f, center("top right"))
        assertEquals(0f to 40f, center("bottom left"))
        assertEquals(120f to 40f, center("bottom center"))
        assertEquals(204f to 12f, center("right 36px top 12px"))
        assertEquals(60f to 35f, center("bottom 5px left 25%"))
        for (invalid in listOf("", "top bottom", "right 5px top", "top 10px", "left 5px right 10px")) {
            assertEquals(CssRadialShape.Circle, radial(invalid).shape, invalid)
        }
    }

    @Test
    fun 径向尺寸参与样式比较并随复制保留且省略形状时按半径个数推断() {
        fun radial(size: String) = assertNotNull(styled(
            ".box{font-size:24px;background:radial-gradient($size,red,blue)}",
        ).find("div").style.backgroundGradient as? CssRadialGradient)
        val circle = radial("2em")
        assertEquals(CssRadialShape.Circle, circle.shape)
        assertEquals(circle, radial("circle 48px"))
        assertEquals(circle, radial("calc(1em * 2)"))
        assertEquals(radial("circle 0"), radial("circle calc(10px - 20px)"))
        assertEquals(radial("30% 25px"), radial("calc(10% * 3) 25px"))
        assertEquals(circle, radial("48px circle").copy())
        assertTrue(circle != radial("circle 47px"))
        val ellipse = radial("25% 36px")
        assertEquals(CssRadialShape.Ellipse, ellipse.shape)
        assertEquals(ellipse, radial("ellipse 25% 36px").copy(stops = ellipse.stops))
        assertEquals(radial("circle"), ellipse.copy(shape = CssRadialShape.Circle))
        assertEquals(radial("ellipse"), radial("farthest-corner"))
        val extents = listOf("closest-side", "closest-corner", "farthest-side", "farthest-corner")
        assertEquals(4, extents.map { radial(it).copy(repeating = true) }.toSet().size)
    }

    @Test
    fun 非法径向尺寸不覆盖已有背景() {
        val invalid = listOf(
            "circle 10%", "25%", "ellipse 20px", "circle 10px 12px", "-4px", "10% -20%",
            "ellipse circle", "circle circle", "unknown", "closest-side farthest-corner", "20px ellipse 5px",
            "closest-side 20px", "circle calc(10% + 2px)", "10px 20px 30px", "calc(10% + 2px) 40px",
        )
        for (size in invalid) {
            val css = ".box{background:lime;background:radial-gradient($size,red,blue)}"
            val style = styled(css).find("div").style
            assertNull(style.backgroundGradient, size)
            assertEquals(0xff00ff00u, style.backgroundColor, size)
        }
    }

    @Test
    fun `基础圆锥渐变纯色按序保留`() {
        val style = styled(".box { background-image: conic-gradient(red, #00ff00, rgb(0, 0, 255)) }")
            .find("div").style
        val gradient = assertNotNull(style.backgroundGradient as? CssConicGradient)
        assertEquals(listOf(0xFFFF0000u, 0xFF00FF00u, 0xFF0000FFu), gradient.stops.map { it.color })
        assertTrue(gradient.stops.all { it.position == null && it.positionPx == null })
        assertEquals(false, gradient.repeating)
    }

    @Test
    fun 圆锥渐变保留角度双位置色标与重复方式() {
        fun gradient(prefix: String, kind: String = "repeating-conic") = assertNotNull(styled(
            ".box{background-image:$kind-gradient($prefix,red -25% 0,lime 100grad,blue .5turn 270deg)}",
        ).find("div").style.backgroundGradient as? CssConicGradient)
        val rotated = gradient("from -90deg at right 24px top 30%")
        assertTrue(rotated.repeating)
        assertEquals(listOf(-.25f, 0f, .25f, .5f, .75f), rotated.stops.map { it.position })
        assertEquals(rotated, rotated.copy())
        assertEquals(rotated, gradient("FROM -.25turn AT TOP 30% RIGHT 24px"))
        assertEquals(4, setOf(rotated, gradient("at right 24px top 30%"), gradient("from -90deg"),
            gradient("from -90deg at right 24px top 30%", "conic")).size)
        val (stops) = rotated
        assertEquals(CssConicGradient(stops), gradient("from 0 at center", "conic"))
    }

    @Test
    fun 非法圆锥渐变不覆盖旧声明() {
        val unsupported = listOf(
            "repeating-conic-gradient(from 12, red, blue)",
            "conic-gradient(from 45%, red, blue)",
            "conic-gradient(at top left from 10deg,red,lime)",
            "conic-gradient(at right 20px top,red,lime)",
            "conic-gradient(at left right,red,lime)",
            "conic-gradient(red 4px, lime)",
            "conic-gradient(red 10, lime)",
            "conic-gradient(red 0 10deg 20%, lime)",
            "conic-gradient(red, lime,)",
            "conic-gradient(red, blue, linear-gradient(white, black))",
        )
        unsupported.forEach { value ->
            val style = styled(
                ".box { background-image: conic-gradient(red, blue); background-image: $value }",
            ).find("div").style
            assertEquals(listOf(0xFFFF0000u, 0xFF0000FFu), style.backgroundGradient?.stops?.map { it.color }, value)
        }
    }

    @Test
    fun `重复渐变标记与无位置色标均分`() {
        val style = styled(".box { background-image: repeating-linear-gradient(45deg, red, blue 20px) }").find("div").style
        val gradient = assertNotNull(style.backgroundGradient as? CssLinearGradient)
        assertTrue(gradient.repeating)
        assertEquals(20f, gradient.stops[1].positionPx)
    }

    @Test
    fun `background-image none 与 url 清除旧渐变`() {
        val declared = styled(".box { background-image: linear-gradient(red, blue); background-image: none }").find("div").style
        assertNull(declared.backgroundGradient)
        val url = styled(".box { background-image: linear-gradient(red, blue); background-image: url(a.png) }").find("div").style
        assertNull(url.backgroundGradient)
    }

    @Test
    fun `合法多层渐变逐层保存且非法声明不覆盖已有背景`() {
        val multi = styled(
            ".box { background-image: linear-gradient(red, blue); " +
                "background-image: linear-gradient(red, blue), linear-gradient(blue, red) }",
        ).find("div").style
        val kept = assertNotNull(multi.backgroundGradient as? CssLinearGradient)
        assertEquals(2, kept.stops.size)
        assertEquals(listOf(0xFFFF0000u, 0xFF0000FFu), multi.backgroundLayers.map { it.gradient?.stops?.first()?.color })
        val invalid = styled(".box { background-image: linear-gradient(red, blue); background-image: linear-gradient(red,) }")
            .find("div").style
        assertEquals(2, assertNotNull(invalid.backgroundGradient).stops.size)
    }

    @Test
    fun 单个色标可以带方向和位置但不能只含方向或空色标() {
        for (value in listOf("linear-gradient(red)", "radial-gradient(circle,red 25%)",
            "conic-gradient(in oklab,red 30deg)", "repeating-linear-gradient(to right,red)")) {
            val style = styled(".box{background:$value}").find("div").style
            assertEquals(0xffff0000u, assertNotNull(style.backgroundGradient, value).stops.single().color)
        }
        for (bad in listOf("", "to right", "red,", ",red", "25%", "90deg", "red,25%")) {
            val style = styled(".box{background:lime;background:linear-gradient($bad)}").find("div").style
            assertEquals(0xff00ff00u, style.backgroundColor, bad)
        }
    }

    @Test
    fun `背景渐变不继承但支持 inherit`() {
        val inherited = styled(".box { background-image: linear-gradient(red, blue) } .item { background-image: inherit }")
        assertNotNull(inherited.find("span").style.backgroundGradient)
        val plain = styled(".box { background-image: linear-gradient(red, blue) } .item { }")
        assertNull(plain.find("span").style.backgroundGradient)
    }

    @Test
    fun 渐变插值空间保留原色标并参与样式比较() {
        fun gradient(value: String) = assertNotNull(styled(
            ".box{background:linear-gradient($value)}",
        ).find("div").style.backgroundGradient as? CssLinearGradient)
        val perceptual = gradient("to right in oklab,red,blue")
        assertEquals(listOf(0xffff0000u, 0xff0000ffu), perceptual.stops.map { it.color })
        assertEquals(perceptual, gradient("IN OKLAB TO RIGHT,red,blue"))
        assertEquals(perceptual, gradient("to right,color(srgb 1 0 0),blue"))
        assertEquals(perceptual, perceptual.copy())
        assertEquals(perceptual, perceptual.copy(stops = perceptual.stops.toList()))
        val p3 = gradient("to right,color(display-p3 1 0 0),blue")
        assertEquals(perceptual.stops, p3.stops)
        assertTrue(perceptual != p3)
        assertEquals(p3, p3.copy(stops = p3.stops.toList()))
        val ordinary = gradient("to right,red,blue")
        assertEquals(ordinary, gradient("to right in srgb,color(srgb 1 0 0),blue"))
        assertEquals(4, setOf(ordinary, perceptual, gradient("to right in lab,red,blue"),
            gradient("in srgb-linear to right,red,blue")).size)
        for (bad in listOf("to in oklab right", "in", "in unknown", "in lab in srgb", "in srgb longer hue")) {
            val style = styled(".box{background:lime;background:linear-gradient($bad,red,blue)}").find("div").style
            assertEquals(0xff00ff00u, style.backgroundColor, bad)
        }
    }

    @Test
    fun 渐变色相路径参与复制和级联且不能打断方向或形状() {
        fun gradient(prefix: String) = assertNotNull(styled(
            ".box{color:red;background:linear-gradient($prefix,currentColor,blue)}",
        ).find("div").style.backgroundGradient as? CssLinearGradient)
        val short = gradient("90deg in hsl")
        assertEquals(short, gradient("IN HSL SHORTER HUE TO RIGHT"))
        val long = gradient("in hsl longer hue 90deg")
        assertEquals(long, long.copy(stops = long.stops.toList()))
        assertEquals(0xffff0000u, long.stops.first().color)
        assertEquals(6, setOf(short, long, gradient("90deg in hwb"), gradient("90deg in lch"),
            gradient("90deg in oklch increasing hue"), gradient("90deg in oklch decreasing hue")).size)
        for (bad in listOf("in hsl shorter", "in hwb hue", "in lab longer hue", "in lch nearer hue",
            "to in oklch longer hue right", "in hsl in hwb", "in hsl longer hue shorter hue")) {
            val style = styled(".box{background:lime;background:linear-gradient($bad,red,blue)}").find("div").style
            assertEquals(0xff00ff00u, style.backgroundColor, bad)
        }
    }

    @Test
    fun 过渡提示保留独立位置并拒绝连续提示和错误单位() {
        fun gradient(value: String) = styled(".box{background:$value}").find("div").style.backgroundGradient
        val hint = assertNotNull(gradient("linear-gradient(red,25%,blue)"))
        assertEquals(2, hint.stops.size)
        assertTrue(hint != gradient("linear-gradient(red,blue)"))
        assertNotNull(gradient("conic-gradient(red,90deg,blue)"))
        assertNull(gradient("conic-gradient(red,20px,blue)"))
        assertNull(gradient("radial-gradient(red,10%,20%,blue)"))
        assertNull(gradient("linear-gradient(red,40%)"))
    }

    @Test
    fun 当前颜色在级联后按元素解析且显式继承保留色标引用() {
        val css = """
            .box{background:linear-gradient(90deg,currentColor 20% 40%,blue),
                radial-gradient(red,var(--ink)),conic-gradient(blue,CurrentColor);--ink:currentColor;color:red}
            .item{background-image:inherit;color:lime!important;color:yellow}
        """
        val root = styled(css)
        val parent = root.find("div").style.backgroundLayers
        val child = root.find("span").style.backgroundLayers
        assertEquals(3, child.size)
        for ((layers, color) in listOf(parent to 0xFFFF0000u, child to 0xFF00FF00u)) {
            val stops = assertNotNull(layers.first().gradient).stops
            assertEquals(listOf(color, color, 0xFF0000FFu), stops.map { it.color })
            assertEquals(listOf(.2f, .4f, null), stops.map { it.position })
            for (layer in layers.drop(1)) assertEquals(color, assertNotNull(layer.gradient).stops.last().color)
        }
        val single = styled(".box{color:red;background:linear-gradient(currentColor,blue)}.item{color:lime;background:inherit}")
        assertEquals(0xFF00FF00u, single.find("span").style.backgroundGradient?.stops?.first()?.color)
        val inherited = styled(".box{color:red;background:currentColor}.item{color:blue;background-color:inherit}")
        assertEquals(0xFF0000FFu, inherited.find("span").style.backgroundColor)
    }

    @Test
    fun 当前颜色区分现代色彩空间与普通色且不覆盖有效回退() {
        fun gradient(css: String) = assertNotNull(styled(".box{$css}").find("div").style.backgroundGradient)
        val fill = "background:linear-gradient(currentColor,blue)"
        val ordinary = gradient("color:red;$fill")
        assertEquals(gradient("background:linear-gradient(red,blue)"), ordinary)
        assertEquals(ordinary, gradient("color:red;$fill;background:linear-gradient(currentColor 20% bad,blue)"))
        assertEquals(ordinary, gradient("color:red;$fill;background:linear-gradient(currentColorful,blue)"))
        val p3 = gradient("color:color(display-p3 1 0 0);$fill")
        assertEquals(gradient("background:linear-gradient(color(display-p3 1 0 0),blue)"), p3)
        assertTrue(ordinary != p3)
        assertEquals(ordinary, gradient("color:color(srgb 1 0 0);background:linear-gradient(in srgb,currentColor,blue)"))
    }

    private fun styled(css: String): StyledElement {
        val box = EpubElement("div", mapOf("class" to "box"), listOf(
            EpubElement("span", mapOf("class" to "item"), listOf(EpubText("项"))),
        ))
        val chapter = EpubChapter(
            0, "OPS/gradient.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(box)))),
            listOf(EpubStyleSheet("OPS/gradient.css", css)),
        )
        return styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null)
    }

    private fun StyledElement.find(tag: String): StyledElement =
        if (this.tag == tag) this
        else children.filterIsInstance<StyledElement>().firstNotNullOf { it.find(tag) }
}
