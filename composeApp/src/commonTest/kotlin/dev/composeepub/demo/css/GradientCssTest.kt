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
    fun `非法或多层渐变不覆盖已有背景`() {
        val multi = styled(
            ".box { background-image: linear-gradient(red, blue); " +
                "background-image: linear-gradient(red, blue), linear-gradient(blue, red) }",
        ).find("div").style
        val kept = assertNotNull(multi.backgroundGradient as? CssLinearGradient)
        assertEquals(2, kept.stops.size)
        val invalid = styled(".box { background-image: linear-gradient(red, blue); background-image: linear-gradient(red) }")
            .find("div").style
        assertNotNull(invalid.backgroundGradient)
    }

    @Test
    fun `背景渐变不继承但支持 inherit`() {
        val inherited = styled(".box { background-image: linear-gradient(red, blue) } .item { background-image: inherit }")
        assertNotNull(inherited.find("span").style.backgroundGradient)
        val plain = styled(".box { background-image: linear-gradient(red, blue) } .item { }")
        assertNull(plain.find("span").style.backgroundGradient)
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
