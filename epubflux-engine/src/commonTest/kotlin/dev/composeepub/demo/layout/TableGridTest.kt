package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TableGridTest {
    @Test
    fun `跨列跨行按 HTML 网格占位并跳过被占列`() {
        val slots = tableSlots(
            3,
            3,
            listOf(
                listOf(TableSlotInput(colspan = 2), TableSlotInput()),
                listOf(TableSlotInput(rowspan = 2), TableSlotInput()),
                listOf(TableSlotInput()),
            ),
        )
        assertEquals(listOf(0, 2), slots[0].map { it.startColumn })
        assertEquals(listOf(0, 1), slots[1].map { it.startColumn })
        assertEquals(listOf(1), slots[2].map { it.startColumn })
        assertEquals(2, slots[1][0].rowspan)
    }

    @Test
    fun 跨列格跳过中间被上方跨行格占用的列() {
        val slots = tableSlots(3, 4, listOf(
            listOf(TableSlotInput(), TableSlotInput(rowspan = 2)),
            listOf(TableSlotInput(colspan = 2, rowspan = 2)),
            listOf(TableSlotInput(), TableSlotInput()),
        ))
        assertEquals(2, slots[1].single().startColumn)
        assertEquals(listOf(0, 1), slots[2].map { it.startColumn })
    }

    @Test
    fun `rowspan 不超出剩余行数`() {
        val slots = tableSlots(2, 2, listOf(listOf(TableSlotInput(rowspan = 99))))
        assertEquals(2, slots.first().single().rowspan)
        assertTrue(slots[1].isEmpty())
    }

    @Test
    fun `两遍列宽在声明表宽内按自然宽扩展`() {
        val result = measureTableColumns(
            naturalWidths = listOf(listOf(50f, 100f)),
            specifiedWidths = listOf(null, null),
            tableWidthPx = 400f,
            containerWidth = 400f,
        )
        assertEquals(400f, result.tableWidth, .01f)
        assertClose(133.333f, result.columnWidths[0])
        assertClose(266.667f, result.columnWidths[1])
    }

    @Test
    fun `border spacing 计入表宽和列带`() {
        val result = measureTableColumns(
            naturalWidths = listOf(listOf(50f, 50f)),
            specifiedWidths = listOf(null, null),
            tableWidthPx = 200f,
            containerWidth = 400f,
            borderSpacingX = 4f,
        )
        assertEquals(200f, result.tableWidth, .01f)
        assertClose(94f, result.columnWidths[0])
        assertClose(94f, result.columnWidths[1])
    }

    @Test
    fun `声明列超表宽时等比压缩且 auto 列不铺满`() {
        val compressed = measureTableColumns(
            naturalWidths = listOf(listOf(10f, 10f)),
            specifiedWidths = listOf(200f, 200f),
            tableWidthPx = 300f,
            containerWidth = 400f,
        )
        assertEquals(listOf(150f, 150f), compressed.columnWidths)

        val notFilled = measureTableColumns(
            naturalWidths = listOf(listOf(10f, 10f)),
            specifiedWidths = listOf(100f, 100f),
            tableWidthPx = 300f,
            containerWidth = 400f,
        )
        assertEquals(listOf(100f, 100f), notFilled.columnWidths)
        assertEquals(200f, notFilled.tableWidth, .01f)
    }

    @Test
    fun `auto 列在 min content 与 max content 之间插值`() {
        val result = measureTableColumns(
            naturalWidths = listOf(listOf(100f, 200f)),
            specifiedWidths = listOf(null, null),
            tableWidthPx = 150f,
            containerWidth = 400f,
            minWidths = listOf(20f, 50f),
        )
        assertClose(47.826f, result.columnWidths[0])
        assertClose(102.174f, result.columnWidths[1])
    }

    @Test
    fun `fixed 显式列优先且跨列声明只为未定宽列提供份额`() {
        val result = measureFixedTableColumns(
            columnCount = 3,
            columnSpecified = listOf(FixedTableColumnWidth(60f), null, null),
            firstRow = listOf(
                FixedTableCellWidth(2, FixedTableColumnWidth(120f), horizontalInset = 8f),
                FixedTableCellWidth(1, null, horizontalInset = 4f),
            ),
            tableWidthPx = 300f,
            containerWidth = 400f,
            borderSpacingX = 5f,
        )
        assertEquals(listOf(60f, 61.5f, 158.5f), result.columnWidths)
        assertEquals(300f, result.tableWidth, .01f)
    }

    @Test
    fun `fixed 首行跨列宽含一次内边距和内部列间距`() {
        val result = measureFixedTableColumns(
            columnCount = 3,
            columnSpecified = listOf(null, null, null),
            firstRow = listOf(
                FixedTableCellWidth(2, FixedTableColumnWidth(80f), horizontalInset = 8f),
                FixedTableCellWidth(1, null, horizontalInset = 4f),
            ),
            tableWidthPx = 300f,
            containerWidth = 400f,
            borderSpacingX = 5f,
        )
        assertEquals(listOf(41.5f, 41.5f, 197f), result.columnWidths)
        assertEquals(300f, result.tableWidth, .01f)
    }

    @Test
    fun `fixed 首行合并格覆盖全部列时仍占满声明表宽`() {
        val result = measureFixedTableColumns(
            columnCount = 2,
            columnSpecified = listOf(null, null),
            firstRow = listOf(FixedTableCellWidth(2, FixedTableColumnWidth(120f), horizontalInset = 0f)),
            tableWidthPx = 300f,
            containerWidth = 300f,
        )
        assertEquals(listOf(150f, 150f), result.columnWidths)
        assertEquals(300f, result.tableWidth, .01f)
    }

    @Test
    fun `fixed 百分比表宽先扣除边距再按列百分比等分`() {
        val result = measureFixedTableColumns(
            columnCount = 2,
            columnSpecified = listOf(FixedTableColumnWidth(160f, percent = true), null),
            firstRow = emptyList(),
            tableWidthPercent = .625f,
            containerWidth = 320f,
            borderSpacingX = 4f,
        )
        assertEquals(listOf(94f, 94f), result.columnWidths)
        assertEquals(200f, result.tableWidth, .01f)
    }

    @Test
    fun `fixed 无 auto 列且声明宽超表宽时按比例压缩`() {
        val result = measureFixedTableColumns(
            columnCount = 2,
            columnSpecified = listOf(FixedTableColumnWidth(200f), FixedTableColumnWidth(200f)),
            firstRow = emptyList(),
            tableWidthPx = 300f,
            containerWidth = 400f,
        )
        assertEquals(listOf(150f, 150f), result.columnWidths)
        assertEquals(300f, result.tableWidth, .01f)
    }

    @Test
    fun `fixed 网格忽略后续行自然宽但按固定格宽增加行高`() {
        val measuredWidths = mutableListOf<Float>()
        val columns = TableMeasureResult(listOf(40f, 60f), 106f)
        val grid = measureTableGrid(
            rows = listOf(
                listOf(
                    TableCellInput(naturalWidth = 900f) { width ->
                        measuredWidths += width
                        20f
                    },
                    TableCellInput(naturalWidth = 900f) { width ->
                        measuredWidths += width
                        20f
                    },
                ),
                listOf(
                    TableCellInput(naturalWidth = 4_000f, colspan = 2) { width ->
                        measuredWidths += width
                        80f
                    },
                ),
            ),
            columnSpecified = listOf(null, null),
            containerWidth = 300f,
            borderSpacingX = 2f,
            borderSpacingY = 3f,
            fixedColumns = columns,
        )
        assertEquals(listOf(40f, 60f), grid.columnWidths)
        assertEquals(listOf(20f, 80f), grid.rowHeights)
        assertEquals(listOf(40f, 60f, 102f), measuredWidths)
        assertEquals(listOf(0f, 42f, 106f), grid.columnXs)
        assertEquals(106f, grid.tableWidth, .01f)
        assertEquals(102f, grid.slots[1].single().width, .01f)
    }

    @Test
    fun `rowspan 高度按 span 均摊补足`() {
        val grid = measureTableGrid(
            rows = listOf(
                listOf(
                    TableCellInput(naturalWidth = 50f, rowspan = 2) { 100f },
                    TableCellInput(naturalWidth = 50f) { 20f },
                ),
                listOf(TableCellInput(naturalWidth = 50f) { 20f }),
            ),
            columnSpecified = listOf(null, null),
            containerWidth = 200f,
        )
        assertEquals(listOf(50f, 50f), grid.rowHeights)
        assertClose(100f, grid.slots[0][0].height)
        assertClose(50f, grid.slots[1][0].height)
    }

    @Test
    fun `跨列格宽度覆盖列宽和中间间距`() {
        val grid = measureTableGrid(
            rows = listOf(
                listOf(
                    TableCellInput(naturalWidth = 80f, colspan = 2) { 20f },
                    TableCellInput(naturalWidth = 20f) { 20f },
                ),
                listOf(
                    TableCellInput(naturalWidth = 40f) { 20f },
                    TableCellInput(naturalWidth = 40f) { 20f },
                    TableCellInput(naturalWidth = 20f) { 20f },
                ),
            ),
            columnSpecified = listOf(null, null, null),
            containerWidth = 300f,
            borderSpacingX = 5f,
            borderSpacingY = 5f,
        )
        val first = grid.slots[0][0]
        assertClose(first.width, grid.columnWidths[0] + grid.columnWidths[1] + 5f)
        assertEquals(5f, first.rect.left, .01f)
        assertEquals(5f, first.rect.top, .01f)
        assertClose(first.width, first.rect.width)
    }

    @Test
    fun `表头在续片重复且正文至少一行`() {
        val slices = paginateTableRows(
            rowHeights = listOf(20f, 20f, 30f, 30f, 30f),
            pageHeight = 70f,
            headerRowCount = 1,
            headerHeight = 20f,
        )
        assertEquals(listOf(0 to 3, 3 to 4, 4 to 5), slices.map { it.firstRow to it.lastRow })
        assertEquals(70f, slices[0].drawnHeight, .01f)
        assertEquals(50f, slices[1].drawnHeight, .01f)
        assertTrue(slices[1].lastRow > slices[1].firstRow)
    }

    @Test
    fun `单行高于整页时独占一页并记录裁剪高度`() {
        val slices = paginateTableRows(listOf(10f, 100f, 10f), 50f)
        assertEquals(listOf(0 to 1, 1 to 2, 2 to 3), slices.map { it.firstRow to it.lastRow })
        assertEquals(50f, slices[1].drawnHeight, .01f)
        assertEquals(50f, slices[1].clippedRowHeight, .01f)
    }

    @Test
    fun `空输入返回空结果且不构造列`() {
        assertEquals(emptyList(), paginateTableRows(emptyList(), 100f))
        assertEquals(TableMeasureResult(emptyList(), 0f), measureTableColumns(emptyList(), emptyList(), containerWidth = 100f))
        assertEquals(0, measureTableGrid(emptyList(), emptyList(), containerWidth = 100f).slots.size)
    }

    @Test
    fun `网格计算协作检查取消`() {
        var checks = 0
        assertFailsWith<IllegalStateException> {
            tableSlots(2, 2, listOf(listOf(TableSlotInput()), listOf(TableSlotInput()))) {
                if (++checks == 2) error("cancelled")
            }
        }
    }

    private fun assertClose(expected: Float, actual: Float) {
        assertEquals(expected, actual, .01f)
    }
}
