package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FilterCssTest {
    @Test
    fun 相同投影声明按元素颜色解析且保留滤镜次序() {
        val root = style(".outer,span { filter:drop-shadow(1px 2px) blur(3px) drop-shadow(3px 4px currentColor) } " +
            ".outer {color:lime} span {color:blue}")
        val outer = root.find("div").style.filters
        val inner = root.find("span").style.filters
        assertEquals(listOf(0xFF00FF00u, null, 0xFF00FF00u), outer.map { it.shadow?.color })
        assertEquals(listOf(0xFF0000FFu, null, 0xFF0000FFu), inner.map { it.shadow?.color })
        assertEquals(3f, inner[1].amount)
    }

    @Test
    fun 投影前后都能读取完整颜色函数() {
        val filters = style(".outer {filter:drop-shadow(hwb(120 0% 0%) 2px 3px 4px) " +
            "drop-shadow(1px 2px color(srgb 1 0 0))}").find("div").style.filters
        assertEquals(listOf(0xFF00FF00u, 0xFFFF0000u), filters.map { it.shadow?.color })
        assertEquals(4f, assertNotNull(filters.first().shadow).blur)
    }

    @Test
    fun `颜色滤镜按声明顺序解析百分比与角度`() {
        val filters = style(
            ".outer { filter: blur(4px) grayscale(50%) sepia(1) brightness(1.2) " +
                "contrast(.8) saturate(200%) hue-rotate(90deg) invert(.3) opacity(40%) }",
        ).find("div").style.filters
        assertEquals(
            listOf(
                CssFilterKind.Blur, CssFilterKind.Grayscale, CssFilterKind.Sepia,
                CssFilterKind.Brightness, CssFilterKind.Contrast, CssFilterKind.Saturate,
                CssFilterKind.HueRotate, CssFilterKind.Invert, CssFilterKind.Opacity,
            ),
            filters.map { it.kind },
        )
        assertEquals(4f, filters[0].amount)
        assertEquals(.5f, filters[1].amount)
        assertEquals(1.2f, filters[3].amount)
        assertEquals(.8f, filters[4].amount)
        assertEquals(2f, filters[5].amount)
        assertEquals(90f, filters[6].amount)
        assertEquals(.3f, filters[7].amount)
        assertEquals(.4f, filters[8].amount)
    }

    @Test
    fun `drop-shadow 解析偏移模糊与颜色并支持 webkit 前缀`() {
        val filter = style(".outer { -webkit-filter: drop-shadow(2px 3px 4px rgba(10,20,30,.5)) }")
            .find("div").style.filters.single()
        assertEquals(CssFilterKind.DropShadow, filter.kind)
        val shadow = assertNotNull(filter.shadow)
        assertEquals(2f, shadow.offsetX)
        assertEquals(3f, shadow.offsetY)
        assertEquals(4f, shadow.blur)
        assertEquals(0x800A141Eu, shadow.color)
    }

    @Test
    fun `none 未知函数与缺省参数按冻结语义处理`() {
        val outer = style(".outer { filter: url(#blur) grayscale() blur() hue-rotate() brightness(abc) }")
            .find("div")
        assertEquals(
            listOf(CssFilterKind.Grayscale, CssFilterKind.Blur, CssFilterKind.HueRotate, CssFilterKind.Brightness),
            outer.style.filters.map { it.kind },
        )
        assertEquals(1f, outer.style.filters[0].amount)
        assertEquals(0f, outer.style.filters[1].amount)
        assertEquals(0f, outer.style.filters[2].amount)
        assertEquals(1f, outer.style.filters[3].amount)
        assertTrue(outer.find("span").style.filters.isEmpty())
        assertTrue(style(".outer { filter:none }").find("div").style.filters.isEmpty())
    }

    @Test
    fun `drop-shadow 至少两个长度且缺省色为黑色`() {
        val filter = style(".outer { filter:drop-shadow(1px 2px) }").find("div").style.filters.single()
        val shadow = assertNotNull(filter.shadow)
        assertEquals(0f, shadow.blur)
        assertEquals(0xFF000000u, shadow.color)
        assertTrue(style(".outer { filter:drop-shadow(1px red) }").find("div").style.filters.isEmpty())
    }

    @Test
    fun `drop-shadow 消费现代 hsl 颜色`() {
        val filter = style(".outer { filter:drop-shadow(1px 2px hsl(180 100% 50% / 50%)) }")
            .find("div").style.filters.single()
        assertEquals(0x8000FFFFu, assertNotNull(filter.shadow).color)
    }

    @Test
    fun `滤镜相对长度使用元素与根字号并解析 calc`() {
        val filters = style(
            "html { font-size:24px } .outer { font-size:32px; " +
                "filter:blur(1em) blur(1rem) drop-shadow(1em 1rem) blur(calc(1em + 2px)) }",
        ).find("div").style.filters

        assertEquals(
            listOf(CssFilterKind.Blur, CssFilterKind.Blur, CssFilterKind.DropShadow, CssFilterKind.Blur),
            filters.map { it.kind },
        )
        assertEquals(32f, filters[0].amount)
        assertEquals(24f, filters[1].amount)
        val shadow = assertNotNull(filters[2].shadow)
        assertEquals(32f, shadow.offsetX)
        assertEquals(24f, shadow.offsetY)
        assertEquals(34f, filters[3].amount)
    }

    private fun style(css: String): StyledElement {
        val box = EpubElement("div", mapOf("class" to "outer"), listOf(
            EpubElement("span", emptyMap(), listOf(EpubText("滤镜"))),
        ))
        val chapter = EpubChapter(
            0, "OPS/filter.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(box)))),
            listOf(EpubStyleSheet("OPS/style.css", css)),
        )
        return styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null)
    }

    private fun StyledElement.find(tag: String): StyledElement =
        if (this.tag == tag) this
        else children.filterIsInstance<StyledElement>().firstNotNullOf { it.find(tag) }
}
