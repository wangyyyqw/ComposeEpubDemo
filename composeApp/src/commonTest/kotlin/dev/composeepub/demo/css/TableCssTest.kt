package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals

class TableCssTest {
    @Test
    fun 表格边框属性区分外框与单元格的宽度且允许作者覆盖() {
        val root = styled("th {color:#ff002d} td {border-left:none}", border = "3")
        val frame = root.find("table").style.border
        assertEquals(3f, frame.left.effectiveWidth)
        assertEquals(CssBorderStyle.Outset, frame.top.style)
        assertEquals(CssBorderSide(1f, CssBorderStyle.Inset, 0xffff002du), root.find("th").style.border.top)
        assertEquals(0f, root.find("td").style.border.left.effectiveWidth)
        assertEquals(1f, root.find("td").style.border.right.effectiveWidth)
        val replaced = styled("table {border:2px dashed blue} th,td {border:0}", border = "1")
        assertEquals(CssBorderSide(2f, CssBorderStyle.Dashed, 0xff0000ffu), replaced.find("table").style.border.bottom)
        assertEquals(0f, replaced.find("td").style.border.vertical)
    }

    @Test
    fun 省略或关闭表框时不产生格线() {
        for (value in listOf(null, "0")) {
            val root = styled(border = value)
            for (tag in listOf("table", "th", "td")) {
                val border = root.find(tag).style.border
                assertEquals(0f, border.horizontal + border.vertical)
            }
        }
    }

    @Test
    fun `正式 UA 将表格结构映射为独立显示角色`() {
        val root = styled()
        val table = root.find("table")
        assertEquals(CssDisplay.Table, table.style.display)
        assertEquals(CssDisplay.TableCaption, root.find("caption").style.display)
        assertEquals(CssDisplay.TableHeaderGroup, root.find("thead").style.display)
        assertEquals(CssDisplay.TableRowGroup, root.find("tbody").style.display)
        assertEquals(CssDisplay.TableFooterGroup, root.find("tfoot").style.display)
        assertEquals(CssDisplay.TableRow, root.find("tr").style.display)
        assertEquals(CssDisplay.TableCell, root.find("th").style.display)
        assertEquals(CssDisplay.TableCell, root.find("td").style.display)
        assertSpacing(table.style.borderSpacing, 2f, 2f)
        assertEquals(CssBorderCollapse.Separate, table.style.borderCollapse)
        assertEquals(CssTableLayout.Auto, table.style.tableLayout)
        assertEquals(CssCaptionSide.Top, table.style.captionSide)
        assertEquals(CssEmptyCells.Show, table.style.emptyCells)
        assertEquals(CssLength(1f), root.find("td").style.padding.top)
        assertEquals(CssVerticalAlign.Middle, root.find("td").style.verticalAlign)
        assertEquals(700, root.find("th").style.fontWeight)
    }

    @Test
    fun `作者覆盖表格属性且 table layout 不向行格继承`() {
        val root = styled(
            """
                table { border-collapse: collapse; border-spacing: 3px 5px; table-layout: fixed;
                    caption-side: bottom; empty-cells: hide }
            """.trimIndent(),
        )
        val table = root.find("table")
        val row = root.find("tr")
        val cell = root.find("td")
        assertEquals(CssBorderCollapse.Collapse, table.style.borderCollapse)
        assertSpacing(table.style.borderSpacing, 3f, 5f)
        assertEquals(CssTableLayout.Fixed, table.style.tableLayout)
        assertEquals(CssCaptionSide.Bottom, table.style.captionSide)
        assertEquals(CssEmptyCells.Hide, table.style.emptyCells)
        assertEquals(CssBorderCollapse.Collapse, row.style.borderCollapse)
        assertEquals(CssBorderCollapse.Collapse, cell.style.borderCollapse)
        assertSpacing(row.style.borderSpacing, 3f, 5f)
        assertSpacing(cell.style.borderSpacing, 3f, 5f)
        assertEquals(CssCaptionSide.Bottom, cell.style.captionSide)
        assertEquals(CssEmptyCells.Hide, cell.style.emptyCells)
        assertEquals(CssTableLayout.Auto, row.style.tableLayout)
        assertEquals(CssTableLayout.Auto, cell.style.tableLayout)
    }

    @Test
    fun `border spacing 的 em 和 rem 按当前字号与根字号解析`() {
        val table = styled(
            """
                html { font-size: 20px }
                table { font-size: 10px; border-spacing: 1.5em .25rem }
            """.trimIndent(),
        ).find("table")
        assertSpacing(table.style.borderSpacing, 15f, 5f)
    }

    @Test
    fun `非法表格声明不覆盖先前有效值`() {
        val valid = """
            table { border-collapse: collapse; border-spacing: 3px 5px; table-layout: fixed;
                caption-side: bottom; empty-cells: hide }
        """.trimIndent()
        for (invalid in listOf("-1px", "25%", "1px 2px 3px", "auto", "1px -2px", "1px 2em 3px")) {
            val table = styled("$valid\ntable { border-spacing: $invalid !important }").find("table")
            assertSpacing(table.style.borderSpacing, 3f, 5f)
        }
        for ((property, invalid) in listOf(
            "border-collapse" to "collapse separate",
            "table-layout" to "auto fixed",
            "caption-side" to "left",
            "empty-cells" to "shown",
        )) {
            val table = styled("$valid\ntable { $property: $invalid !important }").find("table")
            assertEquals(CssBorderCollapse.Collapse, table.style.borderCollapse)
            assertEquals(CssTableLayout.Fixed, table.style.tableLayout)
            assertEquals(CssCaptionSide.Bottom, table.style.captionSide)
            assertEquals(CssEmptyCells.Hide, table.style.emptyCells)
        }
    }

    @Test
    fun `全局关键字按属性是否继承重置或显式继承`() {
        val root = styled(
            """
                table { border-collapse: collapse; border-spacing: 4px 6px; table-layout: fixed;
                    caption-side: bottom; empty-cells: hide }
                tbody { border-collapse: unset; border-spacing: unset; table-layout: inherit;
                    caption-side: unset; empty-cells: unset }
                td { border-collapse: initial; border-spacing: initial; table-layout: initial;
                    caption-side: initial; empty-cells: initial }
            """.trimIndent(),
        )
        val bodyRow = root.find("tbody")
        assertEquals(CssBorderCollapse.Collapse, bodyRow.style.borderCollapse)
        assertSpacing(bodyRow.style.borderSpacing, 4f, 6f)
        assertEquals(CssTableLayout.Fixed, bodyRow.style.tableLayout)
        assertEquals(CssCaptionSide.Bottom, bodyRow.style.captionSide)
        assertEquals(CssEmptyCells.Hide, bodyRow.style.emptyCells)
        val cell = root.find("td")
        assertEquals(CssBorderCollapse.Separate, cell.style.borderCollapse)
        assertSpacing(cell.style.borderSpacing, 0f, 0f)
        assertEquals(CssTableLayout.Auto, cell.style.tableLayout)
        assertEquals(CssCaptionSide.Top, cell.style.captionSide)
        assertEquals(CssEmptyCells.Show, cell.style.emptyCells)
    }

    @Test
    fun `零值单值间距同时作用于两轴而默认计算样式保持初值`() {
        val table = styled("table { border-spacing: 0 }").find("table")
        assertSpacing(table.style.borderSpacing, 0f, 0f)
        val defaults = CssStyle()
        assertEquals(CssBorderCollapse.Separate, defaults.borderCollapse)
        assertSpacing(defaults.borderSpacing, 0f, 0f)
        assertEquals(CssTableLayout.Auto, defaults.tableLayout)
        assertEquals(CssCaptionSide.Top, defaults.captionSide)
        assertEquals(CssEmptyCells.Show, defaults.emptyCells)
    }

    private fun assertSpacing(spacing: CssBorderSpacing, horizontal: Float, vertical: Float) {
        assertEquals(horizontal, spacing.horizontal.value, .001f)
        assertEquals(vertical, spacing.vertical.value, .001f)
        assertEquals(CssLengthUnit.Px, spacing.horizontal.unit)
        assertEquals(CssLengthUnit.Px, spacing.vertical.unit)
    }

    private fun styled(css: String = "", border: String? = null): StyledElement {
        val table = EpubElement(
            "table",
            if (border == null) emptyMap() else mapOf("border" to border),
            listOf(
                EpubElement("caption", emptyMap(), listOf(EpubText("题"))),
                EpubElement("thead", emptyMap(), listOf(row("th", "头"))),
                EpubElement("tbody", emptyMap(), listOf(row("td", "体"))),
                EpubElement("tfoot", emptyMap(), listOf(row("td", "脚"))),
            ),
        )
        val chapter = EpubChapter(
            0,
            "OPS/table.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(table)))),
            listOf(EpubStyleSheet("OPS/table.css", css)),
        )
        return styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null)
    }

    private fun row(cellTag: String, text: String): EpubElement = EpubElement(
        "tr",
        emptyMap(),
        listOf(EpubElement(cellTag, emptyMap(), listOf(EpubText(text)))),
    )

    private fun StyledElement.find(tag: String): StyledElement =
        findOrNull(tag) ?: error("缺少 $tag")

    private fun StyledElement.findOrNull(tag: String): StyledElement? =
        if (this.tag == tag) this else children.filterIsInstance<StyledElement>().firstNotNullOfOrNull { it.findOrNull(tag) }
}
