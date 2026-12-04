package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BackgroundImageCssTest {
    @Test
    fun `background-image 解析 url 并保留大小写`() {
        val style = styled(".box { background-image: url('../Images/BackGround.PNG') }").find("div").style
        assertEquals("../Images/BackGround.PNG", style.backgroundImageUrl)
        assertNull(style.backgroundGradient)
    }

    @Test
    fun `body 背景图长属性进入计算样式`() {
        val style = styled("body { background-image: url(tile.png) }").find("body").style
        assertEquals("tile.png", style.backgroundImageUrl)
    }

    @Test
    fun `background 简写解析颜色 url 重复与尺寸位置`() {
        val style = styled(
            ".box { background: #eeeeee url(bg.png) no-repeat right bottom / cover }",
        ).find("div").style
        assertEquals(0xFFEEEEEEu, style.backgroundColor)
        assertEquals("bg.png", style.backgroundImageUrl)
        assertEquals(CssBackgroundRepeat.NoRepeat, style.backgroundRepeat)
        assertEquals(CssBackgroundSize.Cover, style.backgroundSize)
        assertEquals(100f, style.backgroundPosition.x.value)
        assertEquals(100f, style.backgroundPosition.y.value)
    }

    @Test
    fun `background 简写允许尺寸后跟重复关键字`() {
        val style = styled(
            ".box { background: #ffffff url(bg.png) center / cover no-repeat }",
        ).find("div").style
        assertEquals("bg.png", style.backgroundImageUrl)
        assertEquals(CssBackgroundRepeat.NoRepeat, style.backgroundRepeat)
        assertEquals(CssBackgroundSize.Cover, style.backgroundSize)
        assertEquals(50f, style.backgroundPosition.x.value)
        assertEquals(50f, style.backgroundPosition.y.value)
    }

    @Test
    fun `background-repeat 与 background-size 长属性`() {
        val style = styled(
            ".box { background-image: url(a.png); background-repeat: repeat-x; " +
                "background-size: 50% 20px; background-position: 10px 25% }",
        ).find("div").style
        assertEquals(CssBackgroundRepeat.RepeatX, style.backgroundRepeat)
        val size = style.backgroundSize as CssBackgroundSize.Explicit
        assertEquals(50f, size.width?.value)
        assertEquals(CssLengthUnit.Percent, size.width?.unit)
        assertEquals(20f, size.height?.value)
        assertEquals(10f, style.backgroundPosition.x.value)
        assertEquals(25f, style.backgroundPosition.y.value)
        assertEquals(CssLengthUnit.Percent, style.backgroundPosition.y.unit)
    }

    @Test
    fun `background-position 单值 center 与边缘坐标`() {
        val center = styled(".box { background-position: center }").find("div").style
        assertEquals(50f, center.backgroundPosition.x.value)
        assertEquals(50f, center.backgroundPosition.y.value)
        val edge = styled(".box { background-position: right bottom }").find("div").style
        assertEquals(100f, edge.backgroundPosition.x.value)
        assertEquals(100f, edge.backgroundPosition.y.value)
        val axis = styled(".box { background-position-x: 25%; background-position-y: 5px }").find("div").style
        assertEquals(25f, axis.backgroundPosition.x.value)
        assertEquals(5f, axis.backgroundPosition.y.value)
    }

    @Test
    fun `background 简写重置重复尺寸与位置`() {
        val style = styled(
            ".box { background-image: url(a.png); background-repeat: no-repeat; " +
                "background-size: cover; background-position: center; background: red }",
        ).find("div").style
        assertEquals(0xFFFF0000u, style.backgroundColor)
        assertNull(style.backgroundImageUrl)
        assertEquals(CssBackgroundRepeat.Repeat, style.backgroundRepeat)
        assertEquals(CssBackgroundSize.Auto, style.backgroundSize)
        assertEquals(0f, style.backgroundPosition.x.value)
        assertEquals(0f, style.backgroundPosition.y.value)
    }

    @Test
    fun `多层背景与非法尺寸不覆盖已有值`() {
        val multi = styled(
            ".box { background-image: url(a.png); background-image: url(a.png), url(b.png) }",
        ).find("div").style
        assertEquals("a.png", multi.backgroundImageUrl)
        val invalid = styled(
            ".box { background-image: url(a.png); background-size: 10px 20px 30px }",
        ).find("div").style
        assertEquals(CssBackgroundSize.Auto, invalid.backgroundSize)
        assertEquals("a.png", invalid.backgroundImageUrl)
    }

    private fun styled(css: String): StyledElement {
        val box = EpubElement("div", mapOf("class" to "box"), listOf(EpubText("背景")))
        val chapter = EpubChapter(
            0, "OPS/background.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(box)))),
            listOf(EpubStyleSheet("OPS/background.css", css)),
        )
        return styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null)
    }

    private fun StyledElement.find(tag: String): StyledElement =
        if (this.tag == tag) this
        else children.filterIsInstance<StyledElement>().firstNotNullOf { it.find(tag) }
}
