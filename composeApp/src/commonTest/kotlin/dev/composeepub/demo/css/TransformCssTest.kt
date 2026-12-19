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

class TransformCssTest {
    @Test
    fun `translate scale rotate 按声明顺序解析`() {
        val style = style(".outer { transform: translate(20px, 10%) scale(.5) rotate(90deg) }").find("div").style
        assertEquals(3, style.transforms.size)
        val translate = style.transforms[0]
        assertEquals(CssTransformKind.Translate, translate.kind)
        assertEquals(20f, translate.x?.value)
        assertEquals(CssLengthUnit.Px, translate.x?.unit)
        assertEquals(10f, translate.y?.value)
        assertEquals(CssLengthUnit.Percent, translate.y?.unit)
        val scale = style.transforms[1]
        assertEquals(CssTransformKind.Scale, scale.kind)
        assertEquals(.5f, scale.sx)
        assertNull(scale.sy)
        val rotate = style.transforms[2]
        assertEquals(CssTransformKind.Rotate, rotate.kind)
        assertEquals(90f, rotate.angleDeg)
    }

    @Test
    fun `角度单位 skew matrix 与 transform-origin`() {
        val style = style(
            ".outer { transform: skew(10deg, 20deg) matrix(1, 0, 0, 1, 5, 6); " +
                "transform-origin: right bottom }",
        ).find("div").style
        assertEquals(2, style.transforms.size)
        assertEquals(10f, style.transforms[0].axDeg)
        assertEquals(20f, style.transforms[0].ayDeg)
        assertEquals(listOf(1f, 0f, 0f, 1f, 5f, 6f), style.transforms[1].values)
        assertEquals(100f, style.transformOriginX.value)
        assertEquals(100f, style.transformOriginY.value)
        assertEquals(CssLengthUnit.Percent, style.transformOriginX.unit)

        val turn = style(".outer { transform: rotate(.25turn) }").find("div").style
        assertEquals(90f, turn.transforms.single().angleDeg)
        val radians = style(".outer { transform: rotate(3.1415927rad) }").find("div").style
        assertTrue(kotlin.math.abs(radians.transforms.single().angleDeg!! - 180f) < 0.01f)
    }

    @Test
    fun `transform 不继承且 none 与非法函数忽略`() {
        val outer = style(".outer { transform: translateX(5px) }").find("div")
        assertNotNull(outer.style.transforms.singleOrNull())
        assertTrue(outer.find("span").style.transforms.isEmpty())
        assertTrue(style(".outer { transform:none }").find("div").style.transforms.isEmpty())
        for (invalid in listOf("translate(20px) scale(abc)", "translate()", "matrix(1,2)", "rotate(45deg) bad(1)")) {
            val fallback = style(".outer { transform:translateX(7px); transform:$invalid }").find("div").style
            assertEquals(7f, fallback.transforms.single().x?.value)
        }
    }

    @Test
    fun 变换原点关键字按物理方向匹配且非法组合保留旧值() {
        for (value in listOf("top right", "left left", "bottom 10px")) {
            val css = style(".outer { transform-origin:right top; transform-origin:$value }").find("div").style
            assertEquals(200f, css.transformOriginX.resolve(200f))
            assertEquals(0f, css.transformOriginY.resolve(80f))
        }
        val css = style(".outer { transform-origin:center right }").find("div").style
        assertEquals(100f, css.transformOriginX.value)
        assertEquals(50f, css.transformOriginY.value)
    }

    private fun style(css: String): StyledElement {
        val box = EpubElement("div", mapOf("class" to "outer"), listOf(
            EpubElement("span", emptyMap(), listOf(EpubText("变换"))),
        ))
        val chapter = EpubChapter(
            0, "OPS/transform.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(box)))),
            listOf(EpubStyleSheet("OPS/style.css", css)),
        )
        return styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null)
    }

    private fun StyledElement.find(tag: String): StyledElement =
        if (this.tag == tag) this
        else children.filterIsInstance<StyledElement>().firstNotNullOf { it.find(tag) }
}
