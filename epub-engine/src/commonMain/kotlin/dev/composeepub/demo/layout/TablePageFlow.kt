package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFlexDirection
import dev.composeepub.demo.css.CssFlexWrap

// 网格行距只属于同页相邻行。分页点使用前一组的底，续页原点使用下一组的顶。
private fun MeasuredTable.groupBottom(end: Int): Float =
    if (element.style.display == CssDisplay.Grid && end < rows.size) rows[end - 1].let { it.top + it.height }
    else rowYs[end]

internal class TablePiece(
    val table: MeasuredTable,
    val startRow: Int,
    val endRow: Int,
    val headerOffset: Float,
    val source: String?,
) {
    val topCaption = table.caption?.takeUnless { it.bottom }?.flowHeight ?: 0f
    val bottomCaption = table.caption?.takeIf { it.bottom }?.flowHeight ?: 0f
    val height = topCaption + headerOffset + (table.groupBottom(endRow) - table.rowYs[startRow]) + bottomCaption
}

/** 行界用于选择格子，表内纵坐标允许停在行内。所有游标只属于本次试排。 */
internal class TablePageFlow(
    private val table: MeasuredTable,
    private val height: Float,
    private val checkCancellation: () -> Unit,
) {
    private val rows = table.rowYs.toMutableList()
    private val last = rows.lastIndex
    private val trailingSpacing = table.rows.lastOrNull()?.let { rows.last() - (it.top + it.height) } ?: 0f
    // 以能否留出一行正文判断重复表头。多行表头即使超过半页也可保留原文锚点。
    private val headers = table.headerRowCount.takeIf { count ->
        if (count !in 1 until last) return@takeIf false
        val line = table.element.style.lineHeight ?: table.element.style.fontSize
        val inset = table.cells.filter { it.row == count }.maxOfOrNull { it.verticalInset } ?: 0f
        val minimum = line + inset + (table.rows[count].top - rows[count])
        table.headerHeight + minOf(minimum, rows[count + 1] - rows[count]) <= height
    } ?: 0
    private val topCaption = table.caption?.takeUnless { it.bottom }?.flowHeight ?: 0f
    private val bottomCaption = table.caption?.takeIf { it.bottom }?.flowHeight ?: 0f
    private val keepRows = table.element.style.run {
        display == CssDisplay.Grid || display == CssDisplay.Flex && table.rows.size == 1 &&
            table.height <= this@TablePageFlow.height && (flexDirection == CssFlexDirection.ColumnReverse ||
                flexWrap == CssFlexWrap.WrapReverse)
    }
    private val split = !keepRows && table.cells.none { it.nestedFlex != null } && table.cells.any {
        it.nested.isNotEmpty() || it.rowspan > 1 && it.lines.any { line -> line.line.sourceRuns.isNotEmpty() } ||
            it.lines.size > 1 && it.rect.height >= minOf(height, table.width) / 2
    }
    private val nested = mutableMapOf<Int, NestedCellFlow>()
    private val nextLine = IntArray(if (split) table.cells.size else 0)
    private var sourceCell = 0
    private var sourceLine = 0
    private var atPageStart = false
    private var pageBottom = 0f
    private var row = 0
    private var top = 0f
    private val headerOffset get() = if (headers > 0 && row >= headers) table.headerHeight else 0f
    val done get() = row == last
    val remainingHeight get() = rows[last] - top + headerOffset + bottomCaption

    fun take(available: Float, fresh: Boolean, tail: (Float) -> Float): TablePiece? {
        atPageStart = fresh
        val overhead = headerOffset + if (top == 0f) topCaption else 0f
        pageBottom = top + available - overhead
        val first = maxOf(row, headers) + 1
        var end = row
        for (candidate in first..last) {
            checkCancellation()
            if (candidate > row + 1 && (candidate - 1 in table.gridBreaks || table.rows[candidate - 1].continuation)) break
            val bottom = if (table.element.style.display == CssDisplay.Grid) table.groupBottom(candidate) else rows[candidate]
            val size = overhead + (bottom - top) + if (candidate == last) bottomCaption else 0f
            if (size + (if (candidate == last) tail(size) else 0f) > available) break
            end = candidate
        }
        if (split && end < last) {
            val next = maxOf(first, end + 1)
            val cut = partialEnd(next, available - overhead, fresh && end == row)
            if (cut != null) return piece(next, cut)
            end = preferredEnd(first, end)
        }
        if (end == row && !fresh) return null
        end = maxOf(first, end)
        return piece(end, rows[end])
    }

    private fun partialEnd(end: Int, room: Float, force: Boolean): Float? {
        val start = maxOf(top, rows[end - 1])
        val extent = rows[end] - rows[end - 1]
        val lineHeight = table.element.style.lineHeight ?: table.element.style.fontSize
        val limit = if (top + room >= rows[end]) rows[end] - minOf(lineHeight, extent / 2) else top + room
        // 页首续排的是前一行时，后面尚未开始的短行仍须整体换页，避免只留下底色。
        val shortNewRow = top <= rows[end - 1] && extent < minOf(height, table.width) / 2
        if (!force && (limit - start < lineHeight || shortNewRow)) return null
        // 未开始的图文行能在下一页完整排下时，图片与说明一起换页。跨行格和超高行仍按片续绘。
        if (!force && top <= rows[end - 1] && extent + headerOffset <= height &&
            table.cells.any { it.row == end - 1 && it.rowspan == 1 && it.lines.any { line -> line.images.isNotEmpty() } }
        ) return null
        // 单个表头或末端装饰占满纸面时，至少消费一个行框，避免原地生成空片。
        return minOf(rows[end], maxOf(start + minOf(extent, lineHeight.coerceAtLeast(1f)), limit))
    }

    /** 能把跨行正文完整移至下一页时，优先在其起始行之前断开。 */
    private fun preferredEnd(first: Int, fitted: Int): Int {
        if (fitted <= first) return fitted
        var end = fitted
        for (cell in table.cells.asReversed()) {
            checkCancellation()
            if (cell.row !in first until end || cell.row + cell.rowspan <= end || cell.parts.isEmpty()) continue
            val needed = cell.parts.last().rect.bottom - cell.parts.first().rect.top + cell.verticalInset
            if (cell.nested.isNotEmpty() && needed + table.headerHeight > height) continue
            val rect = rect(cell)
            if (minOf(rows[end] - rect.top, rect.bottom - rows[end]) < needed) end = cell.row
        }
        return end
    }

    private fun piece(end: Int, bottom: Float): TablePiece {
        val finish = end == last && bottom >= rows[last]
        val caption = table.caption?.takeIf { if (it.bottom) finish else top == 0f }
        val data = if (split) fragment(end, bottom) else table
        val text = when {
            split -> source()
            table.rows[row].flexSource != null -> table.rows.subList(row, end).joinToString("") { it.flexSource.orEmpty() }
            else -> null
        }
        // 末行已经排完时，不让表尾格距或被压缩的外格内边距单独占一页。
        val trailingGap = split && end == last && bottomCaption == 0f && bottom < rows[end] &&
            sourceCell == table.cells.size && canTrimEnd(data, bottom)
        val cells = if (!trailingGap) data.cells else data.cells.map {
            if (it.rect.bottom <= bottom) it else it.copy(rect = it.rect.copy(bottom = bottom))
        }
        val piece = TablePiece(data.copy(cells = cells, caption = caption, headerRowCount = headers),
            row, end, headerOffset, text)
        row = if (bottom < rows[end] && !trailingGap) end - 1 else end
        top = bottom
        return piece
    }

    private fun canTrimEnd(data: MeasuredTable, bottom: Float): Boolean {
        val gap = rows[last] - bottom - trailingSpacing
        if (gap <= .01f) return true
        return data.cells.any { it.nested.isNotEmpty() && it.rect.bottom > bottom && gap <= it.verticalInset } &&
            data.cells.none { it.rect.bottom > bottom && (it.style.height != null || it.style.minHeight != null) }
    }

    private fun rect(cell: MeasuredTableCell): Rect {
        val end = cell.row + cell.rowspan
        return cell.rect.copy(top = cell.rect.top + (rows[cell.row] - table.rowYs[cell.row]),
            bottom = cell.rect.bottom + (rows[end] - table.rowYs[end]))
    }

    private fun fragment(end: Int, bottom: Float): MeasuredTable {
        val extra = mutableMapOf<Int, Float>()
        val cells = buildList {
            for ((index, cell) in table.cells.withIndex()) {
                checkCancellation()
                if (cell.row >= end) break
                if (cell.row < headers && row >= headers) add(cell)
                else if (cell.row + cell.rowspan > row) {
                    add(takeCell(index, cell, bottom, extra))
                }
            }
        }
        val boundaries = rows.toMutableList().also { it[row] = top; it[end] = bottom }
        val measured = table.rows.mapIndexed { i, r ->
            r.copy(top = r.top + (rows[i] - table.rowYs[i]),
                height = r.height + ((rows[i + 1] - rows[i]) - (table.rowYs[i + 1] - table.rowYs[i])))
        }
        // 整行下移和续片内边距会增加余高。同一行取各格的最大缺口，后续边界一起平移。
        if (extra.isNotEmpty()) {
            var delta = 0f
            for (i in extra.keys.min()..last) {
                delta += extra[i] ?: 0f
                rows[i] += delta
            }
        }
        return table.copy(cells = cells, rowYs = boundaries, rows = measured)
    }

    private fun takeCell(index: Int, cell: MeasuredTableCell, bottom: Float, extra: MutableMap<Int, Float>): MeasuredTableCell {
        val rect = rect(cell)
        val from = maxOf(top, rect.top)
        val until = minOf(bottom, rect.bottom)
        if (cell.nested.isEmpty()) return takeLines(index, cell, rect, until, extra)
        val room = until - from - cell.verticalInset
        val flow = nested.getOrPut(index) {
            // 首次落页时还没有重复表头，续页容量仍要扣除它。
            val repeated = if (headers > 0 && cell.row >= headers) table.headerHeight else 0f
            val inset = cell.verticalInset + repeated + (cell.rect.top - table.rowYs[cell.row])
            NestedCellFlow(cell, (height - inset).coerceAtLeast(1f), checkCancellation)
        }
        // 重复外框可能让每一页都小于预估净高。实际占满整页时仍须推进不可拆行。
        val fullPage = atPageStart && cell.row <= row && until >= pageBottom - .01f
        val visible = flow.take(rect, from, room, fullPage)
        if (!flow.done) extend(cell, flow.remainingHeight, rect.bottom - until, extra)
        return visible
    }

    private fun extend(cell: MeasuredTableCell, content: Float, available: Float, extra: MutableMap<Int, Float>) {
        val deficit = content + cell.verticalInset - available
        val boundary = cell.row + cell.rowspan
        if (deficit > .01f) extra[boundary] = maxOf(extra[boundary] ?: 0f, deficit)
    }

    private fun takeLines(
        index: Int, cell: MeasuredTableCell, rect: Rect, until: Float, extra: MutableMap<Int, Float>,
    ): MeasuredTableCell {
        val lines = cell.lines
        val start = nextLine[index]
        val from = maxOf(top, rect.top)
        val room = until - from - cell.verticalInset
        // 独立图片保留原始坐标，由各片裁剪；文字必须整行迁移，单行跨行格也不例外。
        val picture = lines.singleOrNull()?.let { it.images.isNotEmpty() && it.line.sourceRuns.isEmpty() } == true
        if (picture || start == 0 && rect.top >= top && rect.bottom <= until) {
            nextLine[index] = lines.size
            val shift = Offset(0f, rect.top - cell.rect.top)
            return if (shift.y == 0f) cell else cell.copy(rect = rect, lines = lines.map { it.translated(shift) })
        }
        if (start == lines.size) return cell.copy(rect = rect, lines = emptyList())
        val firstY = lines[start].rect.top
        var end = start
        while (end < lines.size && lines[end].rect.bottom - firstY <= room + .01f) {
            checkCancellation()
            end++
        }
        // 不可拆的超高行只在页首先消费一次，不能重复扩展同一行的剩余高度。
        if (end == start && atPageStart && from == top) end++
        nextLine[index] = end
        if (end < lines.size) {
            val remaining = lines.last().rect.bottom - lines[end].rect.top
            extend(cell, remaining, rect.bottom - until, extra)
        }
        // 完整落在本片的短格按可见格高对齐，跨页长文从内容顶端接排。
        val align = if (start == 0 && end == lines.size) {
            cell.style.cellAlignment(room - (lines.last().rect.bottom - firstY))
        } else 0f
        val shift = Offset(0f, from + cell.contentTop + align - firstY)
        return cell.copy(rect = rect, lines = lines.subList(start, end).map { it.translated(shift) })
    }

    /** 并排长格的绘制次序并非 DOM 次序。只交付原文中已连续覆盖的前缀，行级 CFI 独立保留。 */
    private fun source() = buildString {
        if (top == 0f) table.caption?.lines?.forEach { append(it.sourceText) }
        while (sourceCell < table.cells.size) {
            checkCancellation()
            val flow = nested[sourceCell]
            if (flow == null) {
                val parts = table.cells[sourceCell].parts
                while (sourceLine < nextLine[sourceCell]) append(parts[sourceLine++].sourceText)
                if (sourceLine < parts.size) break
            } else {
                append(flow.pending)
                flow.pending.clear()
                if (!flow.done) break
            }
            sourceCell++
            sourceLine = 0
        }
    }
}
