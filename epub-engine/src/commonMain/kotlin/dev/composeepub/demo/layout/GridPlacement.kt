package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssGrid
import dev.composeepub.demo.css.CssGridArea
import dev.composeepub.demo.css.CssGridAxis
import dev.composeepub.demo.css.CssGridFlow
import dev.composeepub.demo.css.GRID_TRACK_LIMIT

internal data class GridSlot(val columns: IntRange, val rows: IntRange)

private data class GridPosition(val at: Int?, val span: Int) {
    val limit get() = (at ?: 0) + span
}

private fun CssGridAxis?.position(count: Int, area: (String) -> IntRange?): GridPosition {
    if (this == null) return GridPosition(null, 1)
    fun line(number: Int): Int? = when {
        number > 0 -> number - 1
        number < 0 -> count + number + 1
        else -> null
    }
    val from = if (start.span) null else start.name?.let(area)?.first ?: line(start.number)
    val until = if (end.span) null else end.name?.let(area)?.last?.plus(1) ?: line(end.number)
    val span = when {
        start.span -> start.number
        end.span -> end.number
        else -> 1
    }
    return when {
        from == null -> GridPosition(until?.minus(span), span)
        until == null -> GridPosition(from, span)
        else -> GridPosition(minOf(from, until), maxOf(1, kotlin.math.abs(until - from)))
    }
}

/** 纵向自动放置转置两轴，最后按原文顺序交回格位。 */
internal class GridPlacement(
    private val columns: Int,
    private val rows: Int,
    private val flow: CssGridFlow,
    private val names: Map<String, CssGridArea>,
    private val checkCancellation: () -> Unit,
) {
    private class Request(val x: GridPosition, val y: GridPosition) {
        var slot: GridSlot? = null
    }

    private val occupied = mutableListOf<BooleanArray>()
    private var width = if (flow.column) rows else columns
    private var left = 0
    private var top = 0

    fun place(items: List<CssGrid?>): List<GridSlot>? {
        val requests = items.map { grid ->
            val x = grid?.columns.position(columns) { names[it]?.columns }
            val y = grid?.rows.position(rows) { names[it]?.rows }
            if ((x.at ?: 0) < 0 || (y.at ?: 0) < 0 || maxOf(x.limit, y.limit) > GRID_TRACK_LIMIT) return null
            if (flow.column) Request(y, x) else Request(x, y)
        }
        width = maxOf(width, requests.maxOfOrNull { it.x.limit } ?: 1)
        for (item in requests) {
            val x = item.x.at ?: continue
            val y = item.y.at ?: continue
            occupy(item, x, y)
        }
        // 先排指定行，再处理自动行。稀疏模式下，同一行的后续项目不能回填前面的空洞。
        val next = mutableMapOf<Int, Int>()
        for (item in requests) {
            val y = item.y.at ?: continue
            if (item.slot != null) continue
            var x = next[y] ?: 0
            while (x + item.x.span <= GRID_TRACK_LIMIT && !free(item, x, y)) x++
            if (x + item.x.span > GRID_TRACK_LIMIT) return null
            width = maxOf(width, x + item.x.span)
            occupy(item, x, y)
            if (!flow.dense) next[y] = x + item.x.span
        }
        return requests.map { it.slot ?: auto(it) ?: return null }
    }

    private fun auto(item: Request): GridSlot? {
        if (flow.dense) {
            top = 0
            left = 0
        }
        val fixed = item.x.at
        if (fixed != null && fixed < left) top++
        while (top + item.y.span <= GRID_TRACK_LIMIT) {
            checkCancellation()
            val last = fixed ?: (width - item.x.span)
            for (x in (fixed ?: left)..last) {
                if (!free(item, x, top)) continue
                left = x
                return occupy(item, x, top)
            }
            top++
            left = 0
        }
        return null
    }

    private fun free(item: Request, x: Int, y: Int): Boolean {
        for (row in y until minOf(occupied.size, y + item.y.span)) {
            val cells = occupied[row]
            for (col in x until minOf(cells.size, x + item.x.span)) if (cells[col]) return false
        }
        return true
    }

    private fun occupy(item: Request, x: Int, y: Int): GridSlot {
        val across = x until x + item.x.span
        val down = y until y + item.y.span
        while (occupied.size <= down.last) occupied.add(BooleanArray(width))
        for (row in down) {
            checkCancellation()
            if (occupied[row].size < width) occupied[row] = occupied[row].copyOf(width)
            occupied[row].fill(true, x, across.last + 1)
        }
        val slot = if (flow.column) GridSlot(down, across) else GridSlot(across, down)
        item.slot = slot
        return slot
    }
}
