package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ColumnsCssTest {
    @Test
    fun `columns 简写展开列数与列宽`() {
        val two = styled(".cols { columns: 2; column-gap: 16px }").find("div").style
        assertEquals(2, two.columnCount)
        assertNull(two.columnWidth)
        assertEquals(16f, two.columnGap)
        assertEquals(false, two.columnGapNormal)
        val sized = styled(".cols { columns: 3 60px }").find("div").style
        assertEquals(3, sized.columnCount)
        assertEquals(60f, sized.columnWidth?.value)
        val widthOnly = styled(".cols { columns: 120px }").find("div").style
        assertNull(widthOnly.columnCount)
        assertEquals(120f, widthOnly.columnWidth?.value)
    }

    @Test
    fun `column-count 与 column-width 长属性独立解析`() {
        val style = styled(".cols { column-count: 4; column-width: 80px; column-gap: normal }").find("div").style
        assertEquals(4, style.columnCount)
        assertEquals(80f, style.columnWidth?.value)
        assertEquals(true, style.columnGapNormal)
        assertEquals(0f, style.columnGap)
    }

    @Test
    fun `column-rule 简写解析宽度线型与颜色`() {
        val style = styled(".cols { columns: 2; column-rule: 2px solid #cc0000 }").find("div").style
        assertEquals(2f, style.columnRule.effectiveWidth)
        assertEquals(CssBorderStyle.Solid, style.columnRule.style)
        assertEquals(0xFFCC0000u, style.columnRule.color)
        val none = styled(".cols { columns: 2; column-rule: none }").find("div").style
        assertEquals(CssBorderStyle.None, none.columnRule.style)
    }

    @Test
    fun `columns 与 column-rule 接受大写单位与颜色`() {
        val style = styled(".cols { COLUMNS: 2 60PX; COLUMN-RULE: 1PX SOLID #CCC }").find("div").style
        assertEquals(2, style.columnCount)
        assertEquals(60f, style.columnWidth?.value)
        assertEquals(1f, style.columnRule.effectiveWidth)
        assertEquals(CssBorderStyle.Solid, style.columnRule.style)
        assertEquals(0xFFCCCCCCu, style.columnRule.color)
    }

    @Test
    fun `多栏属性非继承且非法简写不覆盖已有值`() {
        val inherited = styled(".cols { column-count: 3; column-rule: 1px dotted #123456 } .item { column-count: inherit }")
        assertEquals(3, inherited.find("span").style.columnCount)
        val invalid = styled(".cols { column-count: 3; column-rule: 1px solid #123456; column-rule: 1px solid #fff #000 }")
        assertEquals(3, invalid.find("div").style.columnCount)
        assertEquals(CssBorderStyle.Solid, invalid.find("div").style.columnRule.style)
        assertEquals(0xFF123456u, invalid.find("div").style.columnRule.color)
    }

    private fun styled(css: String): StyledElement {
        val cols = EpubElement("div", mapOf("class" to "cols"), listOf(
            EpubElement("span", mapOf("class" to "item"), listOf(EpubText("项"))),
        ))
        val chapter = EpubChapter(
            0, "OPS/columns.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(cols)))),
            listOf(EpubStyleSheet("OPS/columns.css", css)),
        )
        return styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null)
    }

    private fun StyledElement.find(tag: String): StyledElement =
        if (this.tag == tag) this
        else children.filterIsInstance<StyledElement>().firstNotNullOf { it.find(tag) }
}
