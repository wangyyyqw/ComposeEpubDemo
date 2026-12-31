package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssLengthUnit
import kotlin.math.max
import kotlin.math.min

/** 单元格只声明跨列跨行，具体列位置由 [tableSlots] 按 HTML 表格模型分配。 */
internal data class TableSlotInput(val colspan: Int = 1, val rowspan: Int = 1)

/** 单元格网格占位；测量完成后同时携带最终格宽、格高和表内矩形。 */
internal data class TableColumnSlot(
    val row: Int,
    val cellIndex: Int,
    val startColumn: Int,
    val colspan: Int,
    val rowspan: Int,
    val width: Float = 0f,
    val height: Float = 0f,
    val rect: Rect = Rect.Zero,
) {
    val endColumn: Int get() = startColumn + colspan
}

/** 把逐行单元格展开成网格占位，上一行 rowspan 覆盖的列会被跳过。 */
internal fun tableSlots(
    rowCount: Int,
    columnCount: Int,
    rows: List<List<TableSlotInput>>,
    checkCancellation: () -> Unit = {},
): List<List<TableColumnSlot>> {
    val safeRows = rowCount.coerceAtLeast(0)
    val safeColumns = columnCount.coerceAtLeast(0)
    val occupied = mutableMapOf<Int, MutableSet<Int>>()
    return buildList {
        for (row in 0 until safeRows) {
            checkCancellation()
            val cells = rows.getOrNull(row).orEmpty()
            val taken = occupied.getOrPut(row) { mutableSetOf() }
            val placed = mutableListOf<TableColumnSlot>()
            var column = 0
            for (index in cells.indices) {
                checkCancellation()
                val cell = cells[index]
                val colspan = cell.colspan.coerceAtLeast(1)
                // 起始列空闲时，跨列格的中间仍可能碰到上方的跨行格。
                while (taken.isNotEmpty()) {
                    checkCancellation()
                    val occupiedColumn = (column until column + colspan).firstOrNull { it in taken } ?: break
                    column = occupiedColumn + 1
                }
                val rowspan = cell.rowspan.coerceAtLeast(1).coerceAtMost(safeRows - row)
                val slot = TableColumnSlot(row, index, column, colspan, rowspan)
                for (offset in 1 until rowspan) {
                    val below = occupied.getOrPut(row + offset) { mutableSetOf() }
                    for (target in column until column + colspan) {
                        checkCancellation()
                        if (target < safeColumns) below += target
                    }
                }
                placed += slot
                column += colspan
            }
            add(placed)
        }
    }
}

internal data class TableMeasureResult(val columnWidths: List<Float>, val tableWidth: Float)

internal data class FixedTableColumnWidth(val value: Float, val percent: Boolean = false, val length: CssLength? = null)

internal data class FixedTableCellWidth(
    val colspan: Int,
    val specifiedWidth: FixedTableColumnWidth?,
    val horizontalInset: Float,
)

/** 按列声明、首行声明、等分余量的顺序分配固定列；内容宽不参与推导。 */
internal fun measureFixedTableColumns(
    columnCount: Int,
    columnSpecified: List<FixedTableColumnWidth?>,
    firstRow: List<FixedTableCellWidth>,
    tableWidthPx: Float? = null,
    tableWidthPercent: Float? = null,
    containerWidth: Float,
    borderSpacingX: Float = 0f,
    checkCancellation: () -> Unit = {},
): TableMeasureResult {
    if (columnCount <= 0) return TableMeasureResult(emptyList(), 0f)
    val targetWidth = when {
        tableWidthPercent != null -> max(0f, containerWidth) * tableWidthPercent.coerceIn(0f, 1f)
        tableWidthPx != null -> tableWidthPx
        else -> containerWidth
    }.coerceIn(0f, max(0f, containerWidth))
    val spacing = max(0f, borderSpacingX)
    val spacingTotal = spacing * (columnCount + 1)
    val available = max(0f, targetWidth - spacingTotal)
    val specified = MutableList<Float?>(columnCount) { index ->
        checkCancellation()
        columnSpecified.getOrNull(index)?.resolve(available, containerWidth)
    }
    applyFixedFirstRowWidths(specified, firstRow, available, containerWidth, spacing, checkCancellation)
    val widths = resolveFixedColumnWidths(specified, available, checkCancellation)
    checkCancellation()
    return TableMeasureResult(widths, widths.sum() + spacingTotal)
}

private fun FixedTableColumnWidth.resolve(available: Float, containerWidth: Float) = when {
    length != null -> length.resolveOrNull(available)
    percent && containerWidth > 0f -> value * available / containerWidth
    else -> value
}

private fun applyFixedFirstRowWidths(
    specified: MutableList<Float?>,
    firstRow: List<FixedTableCellWidth>,
    available: Float,
    containerWidth: Float,
    spacing: Float,
    checkCancellation: () -> Unit,
) {
    var column = 0
    for (cell in firstRow) {
        checkCancellation()
        if (column >= specified.size) break
        val span = cell.colspan.coerceIn(1, specified.size - column)
        val width = cell.specifiedWidth?.resolve(available, containerWidth)
        if (span == 1) {
            // col 声明的是整列宽，只有首行格自身的内容宽需要补入装饰。
            if (specified[column] == null) specified[column] = width?.plus(cell.horizontalInset)
        } else if (width != null) {
            // 百分比约束列净宽之和。定长内容盒补入一次内距，再扣除跨列间距。
            val net = if (cell.specifiedWidth.percent) width else width + cell.horizontalInset - spacing * (span - 1)
            val share = (net / span).coerceAtLeast(0f)
            for (target in column until column + span) {
                checkCancellation()
                if (specified[target] == null) specified[target] = share
            }
        }
        column += span
    }
}

private fun resolveFixedColumnWidths(
    specified: List<Float?>,
    available: Float,
    checkCancellation: () -> Unit,
): List<Float> {
    val columnCount = specified.size
    val widths = List(columnCount) { 0f }.toMutableList()
    var specifiedTotal = 0f
    var autoColumns = 0
    for (index in 0 until columnCount) {
        checkCancellation()
        val contentWidth = specified[index]
        if (contentWidth == null) {
            autoColumns++
        } else {
            widths[index] = contentWidth
            specifiedTotal += widths[index]
        }
    }
    if (autoColumns > 0) {
        val share = max(0f, available - specifiedTotal) / autoColumns
        for (index in 0 until columnCount) {
            checkCancellation()
            if (specified[index] == null) widths[index] = share
        }
    } else if (specifiedTotal > 0f && specifiedTotal != available) {
        val scale = available / specifiedTotal
        for (index in 0 until columnCount) {
            checkCancellation()
            widths[index] *= scale
        }
    }
    checkCancellation()
    return widths
}

/**
 * 两遍列宽测量：先汇总每列 max/min-content，再按声明表宽、列声明宽和
 * border-spacing 分配；auto 表宽不超过容器宽，声明表宽可容纳内容溢出。
 */
internal fun measureTableColumns(
    naturalWidths: List<List<Float>>,
    specifiedWidths: List<Float?>,
    tableWidthPx: Float? = null,
    tableWidthPercent: Float? = null,
    containerWidth: Float,
    borderSpacingX: Float = 0f,
    minWidths: List<Float>? = null,
    checkCancellation: () -> Unit = {},
): TableMeasureResult {
    val columnCount = specifiedWidths.size
    if (columnCount == 0) return TableMeasureResult(emptyList(), 0f)
    checkCancellation()
    val spacingTotal = max(0f, borderSpacingX) * (columnCount + 1)
    val natural = List(columnCount) { 0f }.toMutableList()
    for (row in naturalWidths) {
        checkCancellation()
        for (column in 0 until min(columnCount, row.size)) {
            natural[column] = max(natural[column], row[column])
        }
    }
    val tableWidth = resolvedTableWidth(tableWidthPx, tableWidthPercent, containerWidth, natural.sum() + spacingTotal)
    val available = max(0f, tableWidth - spacingTotal)

    val widths = List(columnCount) { 0f }.toMutableList()
    var specifiedTotal = 0f
    val autoColumns = mutableListOf<Int>()
    for (column in 0 until columnCount) {
        checkCancellation()
        val specified = specifiedWidths[column]
        if (specified != null) {
            widths[column] = specified
            specifiedTotal += specified
        } else {
            autoColumns += column
        }
    }
    if (specifiedTotal > available && specifiedTotal > 0f) {
        val scale = available / specifiedTotal
        for (column in 0 until columnCount) {
            if (specifiedWidths[column] != null) widths[column] *= scale
        }
        specifiedTotal = available
    }
    val remaining = max(0f, available - specifiedTotal)
    val mins = minWidths?.takeIf { it.size >= columnCount }
    if (autoColumns.isNotEmpty()) {
        val autoNaturalSum = autoColumns.sumOf { natural[it].toDouble() }.toFloat()
        val autoMinSum = if (mins != null) {
            autoColumns.sumOf { min(natural[it], max(0f, mins[it])).toDouble() }.toFloat()
        } else 0f
        when {
            autoNaturalSum <= 0f -> {
                val share = remaining / autoColumns.size
                for (column in autoColumns) widths[column] = share
            }
            mins != null && remaining < autoNaturalSum -> {
                val range = autoNaturalSum - autoMinSum
                val fraction = if (range > 0f) ((remaining - autoMinSum) / range).coerceIn(0f, 1f) else 1f
                for (column in autoColumns) {
                    checkCancellation()
                    val minimum = min(natural[column], max(0f, mins[column]))
                    widths[column] = minimum + (natural[column] - minimum) * fraction
                }
            }
            autoNaturalSum <= remaining -> {
                for (column in autoColumns) {
                    checkCancellation()
                    widths[column] = natural[column] +
                        (remaining - autoNaturalSum) * natural[column] / autoNaturalSum
                }
            }
            else -> {
                val scale = remaining / autoNaturalSum
                for (column in autoColumns) {
                    checkCancellation()
                    widths[column] = natural[column] * scale
                }
            }
        }
    }
    if (mins != null) {
        var minTotal = 0f
        for (column in 0 until columnCount) {
            checkCancellation()
            minTotal += max(0f, mins[column])
        }
        if (minTotal > available && minTotal > 0f) {
            val scale = available / minTotal
            for (column in 0 until columnCount) {
                checkCancellation()
                widths[column] = max(0f, mins[column]) * scale
            }
        } else {
            for (column in 0 until columnCount) {
                checkCancellation()
                widths[column] = max(widths[column], max(0f, mins[column]))
            }
            val overflow = widths.sum() - available
            if (overflow > 0f) {
                var slack = 0f
                for (column in 0 until columnCount) {
                    checkCancellation()
                    slack += max(0f, widths[column] - mins[column])
                }
                if (slack > 0f) {
                    val scale = max(0f, 1f - overflow / slack)
                    for (column in 0 until columnCount) {
                        checkCancellation()
                        val minimum = max(0f, mins[column])
                        widths[column] = minimum + (widths[column] - minimum) * scale
                    }
                }
            }
        }
    }
    checkCancellation()
    return TableMeasureResult(widths, widths.sum() + spacingTotal)
}

private fun resolvedTableWidth(px: Float?, percent: Float?, container: Float, natural: Float): Float {
    val limit = max(0f, container)
    return (percent?.let { limit * it } ?: px ?: natural).coerceIn(0f, limit)
}

internal data class TableCellInput(
    val naturalWidth: Float,
    val minWidth: Float? = null,
    val colspan: Int = 1,
    val rowspan: Int = 1,
    val preferredWidth: CssLength? = null,
    val measureHeight: (Float) -> Float,
) {
    // 绝对宽度参与自然表宽，百分比须待实际表宽确定后再解算。
    val maximum get() = max(naturalWidth, preferredWidth?.resolve(0f) ?: 0f)
}

internal data class TableGridResult(
    val columnWidths: List<Float>,
    val rowHeights: List<Float>,
    val tableWidth: Float,
    val slots: List<List<TableColumnSlot>>,
    val columnXs: List<Float>,
    val rowYs: List<Float>,
)

/**
 * 整表测量：先按单行格汇总列宽，再按最终格宽测高；跨行格最后按 span
 * 均摊补足高度。坐标包含首尾及行间 border-spacing。
 */
internal fun measureTableGrid(
    rows: List<List<TableCellInput>>,
    columnSpecified: List<Float?>,
    tableWidthPx: Float? = null,
    tableWidthPercent: Float? = null,
    containerWidth: Float,
    borderSpacingX: Float = 0f,
    borderSpacingY: Float = 0f,
    fixedColumns: TableMeasureResult? = null,
    adjustRowHeights: ((MutableList<Float>) -> Unit)? = null,
    checkCancellation: () -> Unit = {},
): TableGridResult {
    val columnCount = columnSpecified.size
    val spacingX = max(0f, borderSpacingX)
    val inputs = rows.map { row ->
        row.map { TableSlotInput(it.colspan, it.rowspan) }
    }
    val placements = tableSlots(rows.size, columnCount, inputs, checkCancellation)
    val columnMax = List(columnCount) { 0f }.toMutableList()
    val columnMin = List(columnCount) { 0f }.toMutableList()
    for (slots in placements) {
        for (slot in slots) {
            checkCancellation()
            if (slot.colspan == 1 && slot.startColumn < columnCount) {
                val cell = rows[slot.row][slot.cellIndex]
                columnMax[slot.startColumn] = max(columnMax[slot.startColumn], cell.maximum)
                columnMin[slot.startColumn] = max(
                    columnMin[slot.startColumn],
                    cell.minWidth ?: cell.naturalWidth,
                )
            }
        }
    }
    for (slots in placements) {
        for (slot in slots) {
            checkCancellation()
            if (slot.colspan > 1) {
                val cell = rows[slot.row][slot.cellIndex]
                // 合并格已覆盖跨列的内部间距，只有其余宽度才需要由列占用。
                val internalSpacing = spacingX * max(0, min(slot.endColumn, columnCount) - slot.startColumn - 1)
                spreadDeficit(columnMax, slot, cell.maximum - internalSpacing, checkCancellation)
                spreadDeficit(columnMin, slot, (cell.minWidth ?: cell.naturalWidth) - internalSpacing, checkCancellation)
            }
        }
    }
    val spacingY = max(0f, borderSpacingY)
    val gutters = spacingX * (columnCount + 1)
    val tableWidth = resolvedTableWidth(tableWidthPx, tableWidthPercent, containerWidth, columnMax.sum() + gutters)
    val columns = fixedColumns ?: measureTableColumns(
        naturalWidths = listOf(columnMax),
        specifiedWidths = preferredWidths(
            rows, placements, columnSpecified,
            max(0f, tableWidth - gutters),
            checkCancellation,
        ),
        tableWidthPx = tableWidthPx,
        tableWidthPercent = tableWidthPercent,
        containerWidth = containerWidth,
        borderSpacingX = spacingX,
        minWidths = columnMin,
        checkCancellation = checkCancellation,
    )
    val rowHeights = List(rows.size) { 0f }.toMutableList()

    fun cellWidth(slot: TableColumnSlot): Float {
        val end = min(slot.endColumn, columnCount)
        var width = 0f
        for (column in slot.startColumn until end) {
            checkCancellation()
            width += columns.columnWidths[column]
        }
        width += spacingX * max(0, end - slot.startColumn - 1)
        return if (fixedColumns != null || width > 0f) width else rows[slot.row][slot.cellIndex].naturalWidth
    }

    for (slots in placements) {
        for (slot in slots) {
            checkCancellation()
            if (slot.rowspan == 1) {
                val height = rows[slot.row][slot.cellIndex].measureHeight(cellWidth(slot))
                rowHeights[slot.row] = max(rowHeights[slot.row], height)
            }
        }
    }
    for (slots in placements) {
        for (slot in slots) {
            checkCancellation()
            if (slot.rowspan == 1) continue
            val span = min(slot.rowspan, rows.size - slot.row)
            var current = spacingY * (span - 1)
            for (offset in 0 until span) {
                checkCancellation()
                current += rowHeights[slot.row + offset]
            }
            val height = rows[slot.row][slot.cellIndex].measureHeight(cellWidth(slot))
            if (height <= current) continue
            val extra = (height - current) / span
            for (offset in 0 until span) {
                checkCancellation()
                rowHeights[slot.row + offset] += extra
            }
        }
    }

    adjustRowHeights?.invoke(rowHeights)
    val columnXs = axisEdges(columns.columnWidths, spacingX, checkCancellation)
    val rowYs = axisEdges(rowHeights, spacingY, checkCancellation)
    val measured = placements.map { slots ->
        slots.map { slot ->
            checkCancellation()
            val endColumn = min(slot.endColumn, columnCount)
            val endRow = min(slot.row + slot.rowspan, rows.size)
            var width = spacingX * max(0, endColumn - slot.startColumn - 1)
            for (column in slot.startColumn until endColumn) width += columns.columnWidths[column]
            var height = spacingY * max(0, endRow - slot.row - 1)
            for (row in slot.row until endRow) height += rowHeights[row]
            slot.copy(
                width = width,
                height = height,
                rect = Rect(
                    left = columnXs[slot.startColumn] + spacingX,
                    top = rowYs[slot.row] + spacingY,
                    right = columnXs[slot.startColumn] + spacingX + width,
                    bottom = rowYs[slot.row] + spacingY + height,
                ),
            )
        }
    }
    return TableGridResult(columns.columnWidths, rowHeights, columns.tableWidth, measured, columnXs, rowYs)
}

/** 先处理单列约束，跨列百分比只分配给尚未定宽的列。 */
private fun preferredWidths(
    rows: List<List<TableCellInput>>,
    placements: List<List<TableColumnSlot>>,
    declared: List<Float?>,
    width: Float,
    checkCancellation: () -> Unit,
): List<Float?> {
    val preferred = declared.toMutableList()
    for (row in placements) for (slot in row) {
        checkCancellation()
        val column = slot.startColumn
        if (slot.colspan != 1 || column >= declared.size || declared[column] != null) continue
        val wanted = rows[slot.row][slot.cellIndex].preferredWidth?.resolve(width) ?: continue
        if (wanted > 0f) preferred[column] = max(wanted, preferred[column] ?: 0f)
    }
    for (row in placements) for (slot in row) {
        if (slot.colspan <= 1) continue
        checkCancellation()
        val cell = rows[slot.row][slot.cellIndex].preferredWidth ?: continue
        if (cell.unit != CssLengthUnit.Percent) continue
        val span = slot.startColumn until min(slot.endColumn, preferred.size)
        val free = span.filter { preferred[it] == null }
        if (free.isEmpty()) continue
        val remaining = cell.resolve(width) - span.sumOf { preferred[it]?.toDouble() ?: 0.0 }.toFloat()
        if (remaining > 0f) for (column in free) preferred[column] = remaining / free.size
    }
    return preferred
}

private fun spreadDeficit(
    values: MutableList<Float>,
    slot: TableColumnSlot,
    required: Float,
    checkCancellation: () -> Unit,
) {
    val end = min(slot.endColumn, values.size)
    if (end <= slot.startColumn) return
    var current = 0f
    for (column in slot.startColumn until end) {
        checkCancellation()
        current += values[column]
    }
    if (required <= current) return
    val deficit = required - current
    for (column in slot.startColumn until end) {
        checkCancellation()
        values[column] += if (current <= 0f) deficit / (end - slot.startColumn)
        else deficit * values[column] / current
    }
}

private fun axisEdges(sizes: List<Float>, spacing: Float, checkCancellation: () -> Unit): List<Float> = buildList {
    var position = 0f
    for (size in sizes) {
        checkCancellation()
        add(position)
        position += spacing + size
    }
    add(position + spacing)
}

internal data class TablePageSlice(
    val firstRow: Int,
    val lastRow: Int,
    val drawnHeight: Float,
    val clippedRowHeight: Float,
)

/**
 * 按整行切页；续片重复表头但至少保留一行正文。单行高于可用页高时独占
 * 一页，drawnHeight 记页面占用，clippedRowHeight 记可见正文高度。
 */
internal fun paginateTableRows(
    rowHeights: List<Float>,
    pageHeight: Float,
    headerRowCount: Int = 0,
    headerHeight: Float = 0f,
    checkCancellation: () -> Unit = {},
): List<TablePageSlice> {
    if (rowHeights.isEmpty() || pageHeight <= 0f) return emptyList()
    val headers = headerRowCount.coerceIn(0, rowHeights.size)
    val repeatedHeader = if (headers > 0) {
        if (headerHeight > 0f) headerHeight else rowHeights.take(headers).sum()
    } else 0f
    val result = mutableListOf<TablePageSlice>()
    var firstRow = 0
    while (firstRow < rowHeights.size) {
        checkCancellation()
        val repeatsHeader = firstRow >= headers && headers > 0
        val overhead = if (repeatsHeader) repeatedHeader else 0f
        val capacity = (pageHeight - overhead).coerceAtLeast(0.01f)
        var next = firstRow
        var used = 0f
        while (next < rowHeights.size) {
            checkCancellation()
            val height = rowHeights[next]
            if (next == firstRow) {
                if (height > capacity) {
                    result += TablePageSlice(firstRow, firstRow + 1, overhead + capacity, capacity)
                    next++
                    used = capacity
                    break
                }
                used = height
                next++
                continue
            }
            if (used + height > capacity) break
            used += height
            next++
        }
        if (next == firstRow) {
            // 数值异常或容量为零时也必须推进，避免分页死循环。
            result += TablePageSlice(firstRow, firstRow + 1, overhead, 0f)
            next = firstRow + 1
        } else if (result.lastOrNull()?.firstRow != firstRow) {
            result += TablePageSlice(firstRow, next, overhead + used, 0f)
        }
        firstRow = next
    }
    return result
}
