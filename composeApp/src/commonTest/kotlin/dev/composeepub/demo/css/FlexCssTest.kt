package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FlexCssTest {
    @Test
    fun `flex 方向换行对齐与 gap 按计算值进入样式`() {
        val root = styled(
            """
                .row { display: flex; flex-direction: row-reverse; flex-wrap: wrap;
                    justify-content: space-between; align-items: center;
                    align-content: space-evenly; gap: 10px 20px }
            """.trimIndent(),
        )
        val style = root.find("div").style
        assertEquals(CssDisplay.Flex, style.display)
        assertEquals(CssFlexDirection.RowReverse, style.flexDirection)
        assertEquals(CssFlexWrap.Wrap, style.flexWrap)
        assertEquals(CssJustifyContent.SpaceBetween, style.justifyContent)
        assertEquals(CssAlignItems.Center, style.alignItems)
        assertEquals(CssAlignContent.SpaceEvenly, style.alignContent)
        assertEquals(10f, style.rowGap)
        assertEquals(20f, style.columnGap)
    }

    @Test
    fun 弹性流简写重置省略项并整条忽略无效声明() {
        val base = ".row { flex-flow: column wrap; "
        val reset = styled(base + "flex-flow:row-reverse }").find("div").style
        assertEquals(CssFlexWrap.NoWrap, reset.flexWrap)
        val variable = styled(base + "--flow:wrap-reverse;flex-flow:var(--flow) }").find("div").style
        assertEquals(CssFlexDirection.Row, variable.flexDirection)
        assertEquals(CssFlexWrap.WrapReverse, variable.flexWrap)
        for (invalid in listOf("row invalid", "invalid nowrap", "row column", "nowrap wrap")) {
            val style = styled(base + "flex-flow:$invalid }").find("div").style
            assertEquals(CssFlexDirection.Column, style.flexDirection)
            assertEquals(CssFlexWrap.Wrap, style.flexWrap)
        }
    }

    @Test
    fun 嵌套弹性容器可以显式继承方向换行与对齐方式() {
        val root = styled(".row{display:flex;flex-flow:wrap column;align-items:center;align-content:space-around;" +
            "justify-content:flex-end}.item{display:flex;flex-flow:inherit;align-items:inherit;" +
            "align-content:inherit;justify-content:inherit}")
        val item = root.find("span").style
        assertEquals(CssFlexDirection.Column, item.flexDirection)
        assertEquals(CssFlexWrap.Wrap, item.flexWrap)
        assertEquals(CssAlignItems.Center, item.alignItems)
        assertEquals(CssAlignContent.SpaceAround, item.alignContent)
        assertEquals(CssJustifyContent.FlexEnd, item.justifyContent)
    }

    @Test
    fun `flex 简写展开因子和 basis`() {
        val root = styled(".item { flex: 1 2 30px }")
        val style = root.find("span").style
        assertEquals(1f, style.flexGrow)
        assertEquals(2f, style.flexShrink)
        assertEquals(30f, style.flexBasis?.value)
        val single = styled(".item { flex: 1 }").find("span").style
        assertEquals(0f, single.flexBasis?.value)
        assertEquals(CssLengthUnit.Percent, single.flexBasis?.unit)
        val pair = styled(".item { flex: 1 2 }").find("span").style
        assertEquals(0f, pair.flexBasis?.value)
        val sized = styled(".item { flex: 30px }").find("span").style
        assertEquals(1f, sized.flexGrow)
        assertEquals(30f, sized.flexBasis?.value)
        val auto = styled(".item { flex: auto }").find("span").style
        assertEquals(1f, auto.flexGrow)
        assertEquals(1f, auto.flexShrink)
        assertNull(auto.flexBasis)
        val none = styled(".item { flex: none }").find("span").style
        assertEquals(0f, none.flexGrow)
        assertEquals(0f, none.flexShrink)
    }

    @Test
    fun `flex 属性非继承且全局关键字回初始值`() {
        val root = styled(".row { display: flex; flex-grow: 2 } .item { flex-grow: inherit }")
        assertEquals(2f, root.find("div").style.flexGrow)
        assertEquals(2f, root.find("span").style.flexGrow)
        val reset = styled(".row { display: flex; flex-grow: 2 } .row .item { flex-grow: initial }")
        assertEquals(0f, reset.find("span").style.flexGrow)
    }

    @Test
    fun `flex-basis 支持百分比与 content`() {
        val percent = styled(".item { flex-basis: 25% }").find("span").style.flexBasis
        assertEquals(25f, percent?.value)
        assertEquals(CssLengthUnit.Percent, percent?.unit)
        assertEquals(true, styled(".item { flex-basis: content }").find("span").style.flexBasisContent)
    }

    private fun styled(css: String): StyledElement {
        val row = EpubElement("div", mapOf("class" to "row"), listOf(
            EpubElement("span", mapOf("class" to "item"), listOf(EpubText("项"))),
        ))
        val chapter = EpubChapter(
            0, "OPS/flex.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(row)))),
            listOf(EpubStyleSheet("OPS/flex.css", css)),
        )
        return styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null)
    }

    private fun StyledElement.find(tag: String): StyledElement =
        findOrNull(tag) ?: error("缺少 $tag")

    private fun StyledElement.findOrNull(tag: String): StyledElement? =
        if (this.tag == tag) this
        else children.filterIsInstance<StyledElement>().firstNotNullOfOrNull { it.findOrNull(tag) }
}
