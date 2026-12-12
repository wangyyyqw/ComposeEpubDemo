package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BackdropFilterCssTest {
    @Test
    fun `backdrop-filter 按声明顺序解析且不继承`() {
        val outer = style(
            ".outer { backdrop-filter: blur(4px) grayscale(50%) invert(.2) }",
        ).find("div")
        assertEquals(
            listOf(CssFilterKind.Blur, CssFilterKind.Grayscale, CssFilterKind.Invert),
            outer.style.backdropFilters.map { it.kind },
        )
        assertEquals(4f, outer.style.backdropFilters[0].amount)
        assertEquals(.5f, outer.style.backdropFilters[1].amount)
        assertEquals(.2f, outer.style.backdropFilters[2].amount)
        assertTrue(outer.style.filters.isEmpty())
        assertTrue(outer.find("span").style.backdropFilters.isEmpty())
    }

    @Test
    fun `标准 backdrop-filter 优先于 webkit 前缀`() {
        val both = style(
            ".outer { backdrop-filter: grayscale(1); -webkit-backdrop-filter: invert(1) }",
        ).find("div").style.backdropFilters
        assertEquals(listOf(CssFilterKind.Grayscale), both.map { it.kind })

        val prefixed = style(".outer { -webkit-backdrop-filter: blur(2px) }")
            .find("div").style.backdropFilters
        assertEquals(listOf(CssFilterKind.Blur), prefixed.map { it.kind })
        assertTrue(style(".outer { backdrop-filter: none }").find("div").style.backdropFilters.isEmpty())
    }

    @Test
    fun `显式 inherit 继承父级 backdrop-filter`() {
        val child = style(
            ".outer { backdrop-filter: sepia(1) } .outer span { backdrop-filter: inherit }",
        ).find("span").style.backdropFilters
        assertEquals(listOf(CssFilterKind.Sepia), child.map { it.kind })
    }

    @Test
    fun `backdrop滤镜相对长度使用元素与根字号且支持 calc`() {
        val em = style("html { font-size:24px } .outer { font-size:32px; backdrop-filter:blur(1em) }")
            .find("div").style.backdropFilters.single()
        val rem = style("html { font-size:24px } .outer { font-size:32px; -webkit-backdrop-filter:blur(1rem) }")
            .find("div").style.backdropFilters.single()
        val calc = style("html { font-size:24px } .outer { font-size:32px; backdrop-filter:blur(calc(1rem + 2px)) }")
            .find("div").style.backdropFilters.single()

        assertEquals(32f, em.amount)
        assertEquals(24f, rem.amount)
        assertEquals(26f, calc.amount)
    }

    private fun style(css: String): StyledElement {
        val box = EpubElement("div", mapOf("class" to "outer"), listOf(
            EpubElement("span", emptyMap(), listOf(EpubText("背景滤镜"))),
        ))
        val chapter = EpubChapter(
            0, "OPS/backdrop-filter.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(box)))),
            listOf(EpubStyleSheet("OPS/style.css", css)),
        )
        return styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null)
    }

    private fun StyledElement.find(tag: String): StyledElement =
        if (this.tag == tag) this
        else children.filterIsInstance<StyledElement>().firstNotNullOf { it.find(tag) }
}
