package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClipPathCssTest {
    @Test
    fun `四种基本形状解析参照盒与圆角`() {
        val inset = style(".outer { clip-path: inset(10px 5% 20px round 4px / 8px) }").find("div").style.clipPath
        assertNotNull(inset)
        assertEquals(CssClipPathKind.Inset, inset.kind)
        assertEquals(10f, inset.insetTop.value)
        assertEquals(5f, inset.insetRight.value)
        assertEquals(4f, inset.insetRadiiX.single().value)
        assertEquals(8f, inset.insetRadiiY.single().value)
        assertEquals(CssGeometryBox.BorderBox, inset.geometryBox)

        val circle = style(".outer { clip-path: circle(40% at 25% 75%) padding-box }").find("div").style.clipPath
        assertNotNull(circle)
        assertEquals(CssClipPathKind.Circle, circle.kind)
        assertEquals(40f, assertNotNull(circle.circleRadius).value)
        assertEquals(25f, circle.centerX.value)
        assertEquals(75f, circle.centerY.value)
        assertEquals(CssGeometryBox.PaddingBox, circle.geometryBox)

        val ellipse = style(".outer { clip-path: ellipse(closest-side farthest-side at left top) content-box }").find("div").style.clipPath
        assertNotNull(ellipse)
        assertEquals(CssClipPathKind.Ellipse, ellipse.kind)
        assertEquals(CssClipRadiusExtent.ClosestSide, ellipse.ellipseExtentX)
        assertEquals(CssClipRadiusExtent.FarthestSide, ellipse.ellipseExtentY)
        assertEquals(0f, ellipse.centerX.value)
        assertEquals(0f, ellipse.centerY.value)
        assertEquals(CssGeometryBox.ContentBox, ellipse.geometryBox)
    }

    @Test
    fun `polygon 支持填充规则与百分比顶点`() {
        val polygon = style(".outer { clip-path: polygon(evenodd, 0px 0px, 100% 0%, 50% 100%) }").find("div").style.clipPath
        assertNotNull(polygon)
        assertEquals(CssClipPathKind.Polygon, polygon.kind)
        assertTrue(polygon.evenOdd)
        assertEquals(3, polygon.points.size)
        assertEquals(100f, polygon.points[1].x.value)
        assertEquals(50f, polygon.points[2].x.value)
        assertEquals(100f, polygon.points[2].y.value)
    }

    @Test
    fun `clip-path 不继承且 none 与 svg 引用无效`() {
        val outer = style(".outer { clip-path:circle(40%) }").find("div")
        assertNotNull(outer.style.clipPath)
        assertNull(outer.find("span").style.clipPath)
        assertNull(style(".outer { clip-path:none }").find("div").style.clipPath)
        assertNull(style(".outer { clip-path:url(#mask) }").find("div").style.clipPath)
        assertNull(style(".outer { clip-path:inset(10px 20px 30px 40px 50px) }").find("div").style.clipPath)
        assertFalse(style(".outer { clip-path:circle(-10px) }").find("div").style.clipPath != null)
    }

    private fun style(css: String): StyledElement {
        val box = EpubElement("div", mapOf("class" to "outer"), listOf(
            EpubElement("span", emptyMap(), listOf(EpubText("裁剪"))),
        ))
        val chapter = EpubChapter(
            0, "OPS/clip.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(box)))),
            listOf(EpubStyleSheet("OPS/style.css", css)),
        )
        return styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null)
    }

    private fun StyledElement.find(tag: String): StyledElement =
        if (this.tag == tag) this
        else children.filterIsInstance<StyledElement>().firstNotNullOf { it.find(tag) }
}
