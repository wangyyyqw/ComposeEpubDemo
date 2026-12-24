package dev.composeepub.demo.layout

internal data class MulticolCursor(val item: Int = 0, val line: Int = 0, val started: Boolean = false)
internal data class MulticolPiece(
    val item: Int,
    val start: Int,
    val end: Int,
    val column: Int,
    val top: Float,
    val leading: Float,
)
internal data class MulticolFill(
    val pieces: List<MulticolPiece>,
    val height: Float,
    val cursor: MulticolCursor,
    val done: Boolean,
)

/** 分栏试排不写入页面。平衡探测和正式落栏共用同一段落游标。 */
internal class MulticolPageFlow(
    private val measured: MeasuredMulticol,
    private val checkCancellation: () -> Unit,
) {
    fun balancedHeight(cursor: MulticolCursor, limit: Float): Float {
        var upper = remainingMulticolExtent(cursor).coerceAtMost(limit)
        if (upper <= 0f) return 0f
        var lower = 0f
        repeat(24) {
            if (upper - lower <= 0.01f) return upper
            val middle = (lower + upper) / 2f
            if (fill(cursor, middle, forceProgress = false).done) upper = middle else lower = middle
        }
        return upper
    }

    private fun remainingMulticolExtent(cursor: MulticolCursor): Float {
        var total = 0f
        for (index in cursor.item until measured.items.size) {
            val item = measured.items[index]
            val start = if (index == cursor.item) cursor.line else 0
            for (line in start until item.lineCount) total += item.extent(line)
            total += (if (start == 0) item.insetTop else 0f) + item.insetBottom
            total += maxOf(0f, item.marginTop) + maxOf(0f, item.marginBottom)
        }
        return total
    }

    fun fill(start: MulticolCursor, limit: Float, forceProgress: Boolean): MulticolFill {
        var cursor = start
        val pieces = mutableListOf<MulticolPiece>()
        var tallest = 0f
        for (column in 0 until measured.geometry.count) {
            if (cursor.item >= measured.items.size) break
            var top = 0f
            var previousBottom = 0f
            val firstPiece = pieces.size
            while (cursor.item < measured.items.size) {
                checkCancellation()
                val item = measured.items[cursor.item]
                val leading = when {
                    cursor.line != 0 -> 0f
                    pieces.size > firstPiece -> maxOf(previousBottom, item.marginTop) + item.insetTop
                    column == 0 && !cursor.started -> item.marginTop + item.insetTop
                    else -> minOf(0f, item.marginTop) + item.insetTop
                }
                val force = forceProgress && pieces.size == firstPiece
                val fit = item.fitLines(cursor.line, limit - top - leading, force) ?: break
                pieces += MulticolPiece(cursor.item, cursor.line, fit.end, column, top, leading)
                top += leading + fit.height
                if (fit.end < item.lineCount) {
                    cursor = MulticolCursor(cursor.item, fit.end, true)
                    break
                }
                top += item.insetBottom
                cursor = MulticolCursor(cursor.item + 1, 0, true)
                previousBottom = item.marginBottom
            }
            val bottom = if (pieces.size == firstPiece) top else minOf(limit, top + maxOf(0f, previousBottom))
            tallest = maxOf(tallest, bottom)
        }
        return MulticolFill(pieces, tallest, cursor, cursor.item >= measured.items.size)
    }

    private data class LineFit(val end: Int, val height: Float)

    private fun MulticolParagraphItem.fitLines(start: Int, room: Float, force: Boolean): LineFit? {
        var end = start
        var height = 0f
        while (end < lineCount) {
            val line = extent(end)
            val bottom = if (end == lineCount - 1) marginBottom + insetBottom else 0f
            if (height + line + bottom > room + .01f) break
            height += line
            end++
        }
        if (end > start) return LineFit(end, height)
        return if (force) LineFit(start + 1, extent(start)) else null
    }
}
