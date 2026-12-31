package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssConicGradient
import dev.composeepub.demo.css.CssLinearGradient
import dev.composeepub.demo.css.CssRadialGradient
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

class GradientPaintTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 重复线性渐变保留首色标偏移与负值() {
        fun stripes(stops: String) = paint(pages(
            ".box{height:120px;background:repeating-linear-gradient(to right,$stops)}",
        ).single())
        val positive = stripes("red 10px 30px,blue 30px 50px")
        val negative = stripes("red -10px 10px,blue 10px 30px")
        for (x in 0 until 240) {
            val red = x % 40 in 10..29
            assertEquals(if (red) Color.Red else Color.Blue, Color(positive.getRGB(x, 80)), "正偏移 x=$x")
            assertEquals(if (red) Color.Blue else Color.Red, Color(negative.getRGB(x, 80)), "负偏移 x=$x")
        }
    }

    @Test
    fun 色标越界时保留插值并在零周期时沿用浏览器的末色() {
        fun row(gradient: String) = paint(pages(".box{height:120px;background:$gradient}").single())
        val extended = row("linear-gradient(to right,red -50%,blue 150%)")
        assertEquals(.75f, Color(extended.getRGB(0, 80)).red, .01f)
        assertEquals(.75f, Color(extended.getRGB(239, 80)).blue, .01f)
        val middle = row("linear-gradient(to right,red -60%,lime,blue 100%)")
        assertTrue(Color(middle.getRGB(48, 80)).green > .99f)
        val zero = row("repeating-linear-gradient(to right,red 30%,lime 10%,blue 5%)")
        assertEquals(Color.Blue, Color(zero.getRGB(80, 80)))
    }

    @Test
    fun 径向渐变按中心距离截取负色标与重复色带() {
        fun row(gradient: String) = paint(pages(".box{height:160px;background:$gradient}").single())
        val stripes = row("repeating-radial-gradient(circle,red 10px 30px,blue 30px 50px)")
        for (x in 0 until 120) {
            val expected = if (x % 40 in 10..29) Color.Red else Color.Blue
            assertEquals(expected, Color(stripes.getRGB(120 + x, 80)), "距离 $x")
        }
        val shifted = row("repeating-radial-gradient(circle,red -10px,blue 30px)")
        assertEquals(.75f, Color(shifted.getRGB(159, 80)).red, .02f)
        val extended = row("radial-gradient(circle,red -60px,blue 180px)")
        assertEquals(.75f, Color(extended.getRGB(120, 80)).red, .01f)
        val edge = row("repeating-radial-gradient(circle,red -10px 0px,blue 0px 10px)")
        assertEquals(Color.Blue, Color(edge.getRGB(120, 80)))
        assertEquals(Color.Red, Color(edge.getRGB(139, 80)))
        val before = row("radial-gradient(circle,red -20px,blue -5px)")
        assertEquals(Color.Blue, Color(before.getRGB(120, 80)))
    }

    @Test
    fun 径向尺寸分别以两轴边距和盒子尺寸计算() {
        fun sample(size: String, x: Int, y: Int) = Color(paint(pages(
            ".box{height:160px;background:radial-gradient($size at 60px 40px,red,blue)}",
        ).single()).getRGB(x, y)).blue
        assertEquals(.5f, sample("circle closest-side", 80, 40), .02f)
        assertEquals(.5f, sample("farthest-side circle", 150, 40), .02f)
        assertEquals(.5f, sample("circle closest-corner", 90, 60), .02f)
        assertEquals(.5f, sample("closest-corner", 90, 60), .02f)
        assertEquals(.5f, sample("ellipse farthest-side", 60, 100), .02f)
        assertEquals(.5f, sample("ellipse 50% 25%", 60, 60), .02f)
        assertEquals(.5f, sample("calc(60px + 20px) 30px", 100, 40), .02f)
        assertEquals(1f, sample("18px", 80, 40))
        assertEquals(1f, sample("0 30px", 60, 40))
    }

    @Test
    fun 退化的重复径向渐变按色带宽度合色() {
        val page = pages(".box{height:120px;background:repeating-radial-gradient(" +
            "closest-side at left center,red 0% 25%,blue 25% 100%)}").single()
        val image = paint(page)
        for (x in listOf(0, 120, 239)) assertEquals(Color(0xff4000bf), Color(image.getRGB(x, 80)))
    }

    @Test
    fun `块背景线性渐变进入页面并保留几何`() {
        val page = pages(
            ".box { height: 200px; background-image: linear-gradient(to right, #ff0000, #0000ff) }",
        ).single()
        val background = page.backgrounds.single()
        assertNotNull(background.gradient?.gradient as? CssLinearGradient)
        assertEquals(200f, background.rect.height, .01f)
        assertTrue(background.color == null)
        val image = paint(page)
        val left = Color(image.getRGB(8, 100))
        val right = Color(image.getRGB(232, 100))
        assertTrue(left.red > .9f && left.blue < .1f, "左端应接近红色：$left")
        assertTrue(right.blue > .9f && right.red < .1f, "右端应接近蓝色：$right")
        val middle = Color(image.getRGB(120, 100))
        assertTrue(abs(middle.red - middle.blue) < .15f, "中点应为红蓝混合：$middle")
    }

    @Test
    fun `径向渐变中心与边缘颜色不同`() {
        val page = pages(
            ".box { height: 240px; background-image: radial-gradient(circle at center, #ffffff, #000000) }",
        ).single()
        assertNotNull(page.backgrounds.single().gradient?.gradient as? CssRadialGradient)
        val image = paint(page)
        val center = Color(image.getRGB(120, 120))
        val corner = Color(image.getRGB(2, 2))
        assertTrue(center.red > .8f, "中心应接近白色：$center")
        assertTrue(corner.red < .3f, "角落应接近黑色：$corner")
    }

    @Test
    fun 圆锥渐变按指定中心顺时针旋转且跨越整圈的色标在接缝处插值() {
        fun background(value: String) = paint(pages(".box{height:160px;background:conic-gradient($value)}").single())
        val sectors = background("from 90deg at 25% 50%,red 0 90deg,lime 0 180deg,blue 0")
        assertEquals(Color.Red, Color(sectors.getRGB(90, 120)))
        assertEquals(Color.Green, Color(sectors.getRGB(30, 120)))
        assertEquals(Color.Blue, Color(sectors.getRGB(90, 40)))
        val extended = background("red -90deg,blue 125%")
        assertEquals(1f / 6f, Color(extended.getRGB(120, 30)).blue, .01f)
        assertEquals(5f / 6f, Color(extended.getRGB(119, 30)).blue, .01f)
        assertEquals(Color.Red, Color(background("red 110%,blue 120%").getRGB(120, 80)))
        assertEquals(Color.Blue, Color(background("red -100%,blue -20%").getRGB(120, 80)))
    }

    @Test
    fun 重复圆锥渐变保留首色标偏移并限制极短周期的展开() {
        fun background(stops: String) = paint(pages(".box{height:160px;background:repeating-conic-gradient($stops)}").single())
        val shifted = background("red -30deg,blue 60deg")
        for ((x, y) in listOf(120 to 30, 170 to 80, 119 to 130, 70 to 79)) {
            assertEquals(1f / 3f, Color(shifted.getRGB(x, y)).blue, .01f)
        }
        val zero = background("red 30deg,blue 20deg")
        val dense = background("red 0 .0001deg,blue .0001deg .0004deg")
        for (x in listOf(0, 120, 239)) {
            assertEquals(Color.Blue, Color(zero.getRGB(x, 80)))
            assertEquals(Color(0xff4000bf), Color(dense.getRGB(x, 80)))
        }
    }

    @Test
    fun `圆锥渐变从十二点起顺时针分布且不影响正文分页`() {
        val css = ".box { height: 200px; background-image: conic-gradient(red, lime, blue) }"
        val chapter = chapter(
            css,
            EpubElement("div", mapOf("class" to "box"), listOf(EpubText("圆锥渐变正文"))),
        )
        val page = paginateChapter(chapter, styleChapter(chapter), 240, 320, measurer, trimTextEdges = false).single()
        val plainChapter = chapter(
            ".box { height: 200px }",
            EpubElement("div", mapOf("class" to "box"), listOf(EpubText("圆锥渐变正文"))),
        )
        val plainPage = paginateChapter(
            plainChapter, styleChapter(plainChapter), 240, 320, measurer, trimTextEdges = false,
        ).single()
        val background = page.backgrounds.single()
        assertNotNull(background.gradient?.gradient as? CssConicGradient)
        assertEquals(240f, background.rect.width, .01f)
        assertEquals(200f, background.rect.height, .01f)
        assertEquals(plainPage.sourceText, page.sourceText)
        assertEquals(plainPage.firstOffset to plainPage.endOffset, page.firstOffset to page.endOffset)
        assertEquals(plainPage.firstCfi, page.firstCfi)
        assertEquals(plainPage.endCfi, page.endCfi)
        assertEquals(plainPage.lines.map { it.rect to it.baseline }, page.lines.map { it.rect to it.baseline })
        assertEquals(
            plainPage.lines.map { it.firstOffset to it.endOffset },
            page.lines.map { it.firstOffset to it.endOffset },
        )
        assertEquals(
            plainPage.lines.map { it.firstCfi to it.endCfi },
            page.lines.map { it.firstCfi to it.endCfi },
        )

        val image = paint(page)
        val top = Color(image.getRGB(120, 32))
        val right = Color(image.getRGB(196, 100))
        val bottom = Color(image.getRGB(120, 168))
        val left = Color(image.getRGB(44, 100))
        assertTrue(top.red > .9f && top.green < .1f, "12 点应为首色红：$top")
        assertTrue(
            right.red in .35f..0.65f && right.green in .35f..0.65f && right.blue < .15f,
            "顺时针 3 点应为红绿插值：$right",
        )
        assertTrue(bottom.green > .85f && bottom.red < .15f, "6 点应为第二色绿：$bottom")
        assertTrue(
            left.green in .35f..0.65f && left.blue in .35f..0.65f && left.red < .15f,
            "顺时针 9 点应为绿蓝插值：$left",
        )
    }

    @Test
    fun `body 渐变作为整页作者背景`() {
        val chapter = chapter(
            "body { margin: 0; background-image: linear-gradient(to bottom, #ff0000, #0000ff) }",
            EpubElement("p", emptyMap(), listOf(EpubText("正文"))),
        )
        val page = paginateChapter(chapter, styleChapter(chapter), 240, 320, measurer, trimTextEdges = false).single()
        assertNotNull(page.authorPageGradient?.gradient as? CssLinearGradient)
        val image = paint(page)
        val top = Color(image.getRGB(120, 4))
        val bottom = Color(image.getRGB(120, 316))
        assertTrue(top.red > .9f && top.blue < .1f, "顶部应接近红色：$top")
        assertTrue(bottom.blue > .9f && bottom.red < .1f, "底部应接近蓝色：$bottom")
    }

    @Test
    fun `渐变不改变原文与页 CFI`() {
        val chapter = chapter(
            ".box { background-image: linear-gradient(45deg, red 10%, blue 90%) }",
            EpubElement("div", mapOf("class" to "box"), listOf(EpubText("渐变中的正文"))),
        )
        val page = paginateChapter(chapter, styleChapter(chapter), 240, 320, measurer, trimTextEdges = false).single()
        assertEquals("渐变中的正文", page.sourceText)
        assertNotNull(page.firstCfi)
        assertNotNull(page.endCfi)
        assertNotNull(page.backgrounds.single().gradient)
    }

    @Test
    fun 对角关键字按实际宽高定位且保留固定角度() {
        fun paintAt(direction: String) = paint(pages(
            ".box{height:80px;background-image:linear-gradient($direction,red,blue)}",
        ).single())
        for ((direction, blue) in listOf(
            "to top right" to .25f, "to bottom right" to .625f,
            "to left bottom" to .75f, "to left top" to .375f,
            "45deg" to .3125f, "135deg" to .5f,
        )) {
            val image = paintAt(direction)
            assertEquals(blue, Color(image.getRGB(89, 69)).blue, .012f, direction)
        }
    }

    @Test
    fun 色标和中点按渐变线或单个瓦片的实际尺寸计算() {
        fun sample(value: String, x: Int) = Color(paint(pages(
            ".box{height:160px;color:red;background:$value}",
        ).single()).getRGB(x, 80))
        val edge = "calc(50% - 10px)"
        val split = "linear-gradient(90deg,currentColor 0 $edge,blue $edge)"
        for (width in listOf(80, 120, 240)) {
            val tiled = "$split 0 0 / ${width}px 100% repeat-x"
            assertEquals(Color.Red, sample(tiled, width / 2 - 11))
            assertEquals(Color.Blue, sample(tiled, width / 2 - 10))
        }
        val hint = "linear-gradient(90deg,red,min(30%, 60px),blue)"
        assertEquals(.5f, sample(hint, 60).red, .015f)
        val mixed = "linear-gradient(90deg,red 0 calc(25% - 10px),calc(50% + 5px),blue calc(75% + 10px) 100%)"
        assertEquals(Color.Red, sample(mixed, 49))
        assertEquals(.5f, sample(mixed, 125).red, .015f)
        assertEquals(Color.Blue, sample(mixed, 190))
        val ring = "radial-gradient(circle 100px at left center,red $edge,blue $edge)"
        assertEquals(Color.Red, sample(ring, 39))
        assertEquals(Color.Blue, sample(ring, 40))
        val dial = "conic-gradient(red 0 calc(100% / 4),blue calc(100% / 4))"
        assertEquals(Color.Blue, sample(dial, 180))
    }

    @Test
    fun 渐变空间和提示改变中间色且不改变两端() {
        fun sample(value: String, x: Int = 119) = Color(paint(pages(".box{height:160px;background:$value}").single()).getRGB(x, 80))
        fun near(expected: Color, actual: Color) {
            assertEquals(expected.red, actual.red, .012f)
            assertEquals(expected.green, actual.green, .012f)
            assertEquals(expected.blue, actual.blue, .012f)
        }
        near(Color(0xFF80007F), sample("linear-gradient(90deg,red,blue)"))
        near(Color(0xFF8D54A2), sample("linear-gradient(90deg in oklab,red,blue)"))
        near(Color(0xFF8D54A2), sample("linear-gradient(90deg,color(srgb 1 0 0),blue)"))
        near(Color(0xFFBC00BC), sample("linear-gradient(in srgb-linear 90deg,red,blue)"))
        near(Color(0xFFC20088), sample("linear-gradient(to right in lab,red,blue)"))
        near(Color(0xFF810A90), sample("linear-gradient(to right in display-p3,red,blue)"))
        near(Color(0xFF9B53A4), sample("linear-gradient(90deg,color(display-p3 1 0 0),color(display-p3 0 0 1))"))
        near(Color(0xFFAD71A4), sample("linear-gradient(90deg,oklch(.8 .3 45deg),blue)"))
        near(Color(0xFFE2899B), sample("linear-gradient(90deg in oklab,red,#0000ff40)"))
        near(Color(0xFF4B00B4), sample("linear-gradient(to right,red,25%,blue)"))
        near(Color(0xFFEB0014), sample("linear-gradient(to right,red,25%,blue)", 5))
        near(Color(0xFF4B00B4), sample("linear-gradient(to right,red,60px,blue)"))
        near(Color(0xFF8D54A2), sample("radial-gradient(circle 240px at left center in oklab,red,blue)"))
        near(Color(0xFFBC00BC), sample("conic-gradient(in srgb-linear from 90deg at right center,red,blue)"))
        near(Color(0xFF4B00B4), sample("conic-gradient(from 90deg at right center,red,90deg,blue)"))
    }

    @Test
    fun 极坐标渐变按色相方向绕行且透明度不改变色相进度() {
        fun check(value: String, expected: Color, x: Int = 119) {
            val sample = Color(paint(pages(".box{height:160px;background:$value}").single()).getRGB(x, 80))
            assertEquals(expected.red, sample.red, .018f, value)
            assertEquals(expected.green, sample.green, .018f, value)
            assertEquals(expected.blue, sample.blue, .018f, value)
        }
        check("linear-gradient(in hsl to right,red,blue)", Color.Magenta)
        check("linear-gradient(90deg in hwb increasing hue,red,blue)", Color.Green)
        check("linear-gradient(90deg in hsl longer hue,red 0 100%)", Color.Cyan)
        check("linear-gradient(90deg in hsl,rgba(255,0,0,.5),blue)", Color(0xFFFF40FF))
        check("linear-gradient(90deg in hsl,blue,gray,red)", Color(0xFF4040BF), 60)
        check("linear-gradient(90deg in lch,gray,blue)", Color(0xFF0065D0))
        check("radial-gradient(circle 240px at left center in lch,red,blue)", Color(0xFFF50086))
        check("conic-gradient(in oklch from 90deg at right center,red,blue)", Color(0xFFBA00C2))

        // 过渡提示两侧的每个新色标区间都需要重新选弧。取 Chrome 在 176px 宽度下的两个样点。
        val gradient = "linear-gradient(to right in hsl longer hue,rgb(255,0,170) 10%,25%,rgb(60,240,10) 80%)"
        val image = paint(pages(".box{width:176px;height:160px;background:$gradient}").single())
        assertTrue(Color(image.getRGB(44, 80)).blue > .95f)
        assertEquals(94f / 255, Color(image.getRGB(87, 80)).red, .012f)
    }

    @Test
    fun 当前色单色标按图像区域平铺并保留空隙中的背景色() {
        for (type in listOf("linear", "radial", "conic", "repeating-conic")) {
            val css = ".box{color:red;height:160px;background:blue $type-gradient(currentColor) center/80px 40px no-repeat}"
            val row = paint(pages(css).single())
            assertEquals(Color.Blue, Color(row.getRGB(79, 80)), type)
            assertEquals(Color.Red, Color(row.getRGB(80, 80)), type)
            assertEquals(Color.Red, Color(row.getRGB(159, 80)), type)
            assertEquals(Color.Blue, Color(row.getRGB(160, 80)), type)
        }
    }

    @Test
    fun `多层渐变前层遮挡与后层纵向平铺各自保留相位`() {
        val page = pages("""
            .box {
                width: 160px;
                height: 96px;
                color: transparent;
                background-image: linear-gradient(red, red), linear-gradient(to bottom, lime 0 50%, blue 50% 100%);
                background-size: 80px 96px, 160px 32px;
                background-repeat: no-repeat, repeat-y;
                background-position: left top, 0px 4px;
            }
        """.trimIndent()).single()
        val image = paint(page)
        // 每个 32px 的瓦片上绿下蓝，正偏移需要向上补一块瓦片。
        for ((y, color) in listOf(2 to Color.Blue, 10 to Color.Green, 28 to Color.Blue, 42 to Color.Green,
            60 to Color.Blue, 74 to Color.Green, 92 to Color.Blue)) {
            assertEquals(Color.Red.toArgb(), image.getRGB(40, y), "前层 y=$y")
            assertEquals(color.toArgb(), image.getRGB(120, y), "后层 y=$y")
        }
        assertEquals(Color.White.toArgb(), image.getRGB(161, 42))
        assertEquals(Color.White.toArgb(), image.getRGB(120, 96))
    }

    private fun pages(css: String): List<ReaderPage> {
        val chapter = chapter(css, EpubElement("div", mapOf("class" to "box"), listOf(EpubText("渐变块正文"))))
        return paginateChapter(chapter, styleChapter(chapter), 240, 320, measurer, trimTextEdges = false)
    }

    private fun chapter(css: String, vararg nodes: dev.composeepub.demo.epub.EpubNode): EpubChapter {
        val path = "EPUB/gradient.xhtml"
        return EpubChapter(
            0, path,
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), nodes.toList()))),
            listOf(EpubStyleSheet(path, "body { margin:0 } p { margin:0; font-size:18px; line-height:28px } $css")),
        )
    }

    private fun paint(page: ReaderPage): BufferedImage =
        Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
            CanvasDrawScope().draw(
                cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat()),
            ) {
                drawRect(Color.White)
                drawReaderPage(page, null)
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
            }
        }
}
