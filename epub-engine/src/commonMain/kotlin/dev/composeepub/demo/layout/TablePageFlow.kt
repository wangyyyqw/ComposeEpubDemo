package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect

internal class TablePiece(
    val table: MeasuredTable,
    val startRow: Int,
    val endRow: Int,
    val headerOffset: Float,
    val source: String?,
) {
    val topCaption = table.caption?.takeUnless { it.bottom }?.flowHeight ?: 0f
    val bottomCaption = table.caption?.takeIf { it.bottom }?.flowHeight ?: 0f
    val height = topCaption + headerOffset + (table.rowYs[endRow] - table.rowYs[startRow]) + bottomCaption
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
        val line = table.element.style.lineHeight ?: table.element.style.fontSize
        count in 1 until last && table.headerHeight + minOf(line, rows[count + 1] - rows[count]) <= height
    } ?: 0
    private val topCaption = table.caption?.takeUnless { it.bottom }?.flowHeight ?: 0f
    private val bottomCaption = table.caption?.takeIf { it.bottom }?.flowHeight ?: 0f
    private val split = table.cells.none { it.nestedFlex != null } && table.cells.any {
        it.nested.isNotEmpty() || it.rowspan > 1 && it.lines.any { line -> line.line.sourceRuns.isNotEmpty() } ||
            it.lines.size > 1 && it.rect.height >= minOf(height, table.width) / 2
    }
    private val nested = mutableMapOf<Int, MeasuredTableCell>()
    private val nextLine = IntArray(if (split) table.cells.size else 0)
    private var sourceCell = 0
    private var sourceLine = 0
    private var atPageStart = false
    private var row = 0
    private var top = 0f
    private val headerOffset get() = if (headers > 0 && row >= headers) table.headerHeight else 0f
    val done get() = row == last

    fun take(available: Float, fresh: Boolean, tail: (Float) -> Float): TablePiece? {
        atPageStart = fresh
        val overhead = headerOffset + if (top == 0f) topCaption else 0f
        val first = maxOf(row, headers) + 1
        var end = row
        for (candidate in first..last) {
            checkCancellation()
            if (candidate > row + 1 && table.rows[candidate - 1].continuation) break
            val size = overhead + (rows[candidate] - top) + if (candidate == last) bottomCaption else 0f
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
        if (!force && (limit - start < lineHeight || extent < minOf(height, table.width) / 2 && top <= rows[row])) {
            return null
        }
        // 单个表头或末端装饰占满纸面时，至少消费一个行框，避免原地生成空片。
        return minOf(rows[end], maxOf(start + minOf(extent, lineHeight.coerceAtLeast(1f)), limit))
    }

    /** 能把跨行正文完整移至下一页时，优先在其起始行之前断开。 */
    private fun preferredEnd(first: Int, fitted: Int): Int {
        if (fitted <= first) return fitted
        var end = fitted
        for (cell in table.cells.asReversed()) {
            checkCancellation()
            if (cell.row !in first until end || cell.row + cell.rowspan <= end || cell.lines.isEmpty()) continue
            val needed = cell.lines.last().line.rect.bottom - cell.lines.first().line.rect.top + cell.verticalInset
            val rect = rect(cell)
            if (minOf(rows[end] - rect.top, rect.bottom - rows[end]) < needed) end = cell.row
        }
        return end
    }

    private fun piece(end: Int, bottom: Float): TablePiece {
        val finish = end == last && bottom >= rows[last]
        val caption = table.caption?.takeIf { if (it.bottom) finish else top == 0f }
        val data = if (split) fragment(end, bottom) else table
        val piece = TablePiece(data.copy(caption = caption, headerRowCount = headers), row, end, headerOffset,
            when {
                split -> source()
                table.rows[row].flexSource != null -> table.rows.subList(row, end).joinToString("") { it.flexSource.orEmpty() }
                else -> null
            })
        // 末行文字已全部排完时，页底放不下的表尾格距不能独占一张只含重复表头的空页。
        val trailingGap = split && end == last && bottomCaption == 0f && bottom < rows[end] &&
            bottom >= rows[end] - trailingSpacing && sourceCell == table.cells.size
        row = if (bottom < rows[end] && !trailingGap) end - 1 else end
        top = bottom
        return piece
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
                    val fitted = if (cell.nested.isEmpty()) cell else nested.getOrPut(index) {
                        val room = bottom - maxOf(top, rect(cell).top) - cell.verticalInset
                        val inset = cell.verticalInset + headerOffset + (cell.rect.top - table.rowYs[cell.row])
                        cell.paginateNested(room, (height - inset).coerceAtLeast(1f), checkCancellation)
                    }
                    add(takeCell(index, fitted, bottom, extra))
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

    private fun MeasuredTableCell.isSinglePicture() = nested.isEmpty() && lines.singleOrNull()?.let {
        it.images.isNotEmpty() && it.line.sourceRuns.isEmpty()
    } == true

    private fun takeCell(index: Int, cell: MeasuredTableCell, bottom: Float, extra: MutableMap<Int, Float>): MeasuredTableCell {
        val rect = rect(cell)
        val lines = cell.parts
        val start = nextLine[index]
        // 独立图片保留原始坐标，由各片裁剪；文字必须整行迁移，单行跨行格也不例外。
        if (cell.isSinglePicture() || start == 0 && rect.top >= top && rect.bottom <= bottom &&
            (cell.nested.isEmpty() || lines.last().rect.bottom <= cell.rect.bottom + .01f)
        ) {
            nextLine[index] = lines.size
            val shift = Offset(0f, rect.top - cell.rect.top)
            return if (shift.y == 0f) cell else cell.copy(rect = rect, lines = cell.lines.map { it.translated(shift) },
                nested = cell.nested.map { it.translated(shift) })
        }
        if (start == lines.size) return cell.copy(rect = rect, lines = emptyList(), nested = emptyList())
        val from = maxOf(top, rect.top)
        val until = minOf(bottom, rect.bottom)
        val firstY = lines[start].rect.top
        val room = until - from - cell.verticalInset
        var end = start
        while (end < lines.size && lines[end].rect.bottom - firstY <= room + .01f) {
            checkCancellation()
            end++
        }
        // 不可拆的超高行只在页首先消费一次，不能重复扩展同一行的剩余高度。
        if (end == start && atPageStart && from == top) end++
        nextLine[index] = end
        if (end < lines.size) {
            val remaining = lines.last().rect.bottom - lines[end].rect.top + cell.verticalInset
            val deficit = remaining - (rect.bottom - until)
            val boundary = cell.row + cell.rowspan
            if (deficit > .01f) extra[boundary] = maxOf(extra[boundary] ?: 0f, deficit)
        }
        val shift = Offset(0f, from + cell.contentTop - firstY)
        if (cell.nested.isEmpty()) {
            return cell.copy(rect = rect, lines = cell.lines.subList(start, end).map { it.translated(shift) })
        }
        val visible = lines.subList(start, end)
        return cell.copy(rect = rect, lines = visible.filterIsInstance<TableCellLine>().map { it.translated(shift) },
            nested = visible.filterIsInstance<NestedTablePart>().map { it.translated(shift) })
    }

    /** 并排长格的绘制次序并非 DOM 次序。只交付原文中已连续覆盖的前缀，行级 CFI 独立保留。 */
    private fun source() = buildString {
        if (top == 0f) table.caption?.lines?.forEach { append(it.sourceText) }
        while (sourceCell < table.cells.size) {
            checkCancellation()
            val lines = (nested[sourceCell] ?: table.cells[sourceCell]).parts
            while (sourceLine < nextLine[sourceCell]) append(lines[sourceLine++].sourceText)
            if (sourceLine < lines.size) break
            sourceCell++
            sourceLine = 0
        }
    }
}
