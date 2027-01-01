package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssAlignItems
import dev.composeepub.demo.css.CssBoxAxis
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.grid
import dev.composeepub.demo.css.isPercentBased
import dev.composeepub.demo.css.resolveContentWidth

/** 先放置再测量。格位保留文档顺序，显式行列只改变视觉位置。 */
internal class GridLayout(private val style: CssStyle, private val box: FlowBox) {
    private val grid = checkNotNull(style.grid)
    private val columns = GridTracks(grid, grid.columns, box.width, grid.areas.columns)
    private val rows = GridTracks(grid, grid.rows, box.definiteHeight, grid.areas.rows)
    private val rtl = style.direction == CssDirection.Rtl
    private lateinit var slots: List<GridSlot>

    fun place(items: List<FlexItem>, checkCancellation: () -> Unit): Boolean {
        val placement = GridPlacement(columns.count, rows.count, grid.flow, grid.areas.names, checkCancellation)
        slots = placement.place(items.map { if (it.element.tag == "reader-anonymous") null else it.sourceStyle.grid })
            ?: return false
        val demands = items.mapIndexed { index, item ->
            val css = item.element.style
            val inset = item.inset.left + item.inset.right
            val preferred = css.resolveContentWidth(box.width, inset, item.maxWidth) + item.horizontalExtras
            GridDemand(slots[index].columns, preferred, css.minimumGridWidth())
        }
        columns.layout(demands, grid.justifyContent)
        return columns.extent <= box.width + .01f
    }

    // 比例列尚未定宽。百分比宽度和上限推迟到格内求值，内外边距只计固定部分。
    private fun CssStyle.minimumGridWidth(): Float {
        val inset = padding.left.resolve(0f) + padding.right.resolve(0f) + border.horizontal
        val axis = CssBoxAxis(0f, inset, boxSizing)
        val content = axis.resolve(width.takeUnless { it.isPercentBased() }, 0f, minWidth,
            maxWidth.takeUnless { it.isPercentBased() })
        return content + inset + margin.left.resolve(0f) + margin.right.resolve(0f)
    }

    fun fit(item: FlexItem, index: Int): FlexItem {
        val width = columns.size(slots[index].columns)
        return item.copy(inset = BoxInsets(item.element.style, width), container = box.copy(width = width)).also {
            // 先求轨道的自然高度，格内百分比在跨行范围确定后再解析。
            it.heightBasis = null
            it.needsPages = item.needsPages
        }
    }

    private fun FlexItem.justify() = sourceStyle.grid?.justifySelf ?: grid.justifyItems

    fun width(item: FlexItem): Float {
        val available = item.containerWidth - item.horizontalExtras
        val stretch = item.justify() == CssAlignItems.Stretch && item.autoSides == 0 && !item.element.isImage()
        val auto = if (stretch) available else minOf(available, item.maxWidth)
        return item.element.style.resolveContentWidth(item.containerWidth, item.inset.left + item.inset.right, auto)
    }

    fun left(item: FlexItem, index: Int, width: Float): Float {
        val lead = columns.start(slots[index].columns.first)
        val x = if (rtl) box.width - lead - item.containerWidth else lead
        val free = (item.containerWidth - item.horizontalExtras - width).coerceAtLeast(0f)
        val offset = when {
            item.autoLeft -> free / item.autoSides
            item.autoSides > 0 -> 0f
            item.justify() == CssAlignItems.Center -> free / 2f
            (item.justify() == CssAlignItems.FlexEnd) != rtl -> free
            else -> 0f
        }
        return x + offset + item.marginLeft
    }

    fun measureRows(heights: List<Float>) {
        rows.layout(heights.mapIndexed { index, height -> GridDemand(slots[index].rows, height) }, style.alignContent)
    }

    fun band(index: Int): MeasuredTableRow {
        val range = slots[index].rows
        return MeasuredTableRow(style, rows.start(range.first), rows.size(range))
    }

    /** 合并被跨行项或逆序放置穿过的分页边界，保证各页仍消费连续的原文。 */
    fun groups(): List<MeasuredTableRow> {
        val blocked = BooleanArray(rows.count)
        var last = 0
        for (slot in slots) {
            last = maxOf(last, slot.rows.last)
            blocked.fill(true, slot.rows.first + 1, last + 1)
        }
        val boundaries = blocked.indices.filterNot { blocked[it] } + rows.count
        return boundaries.zipWithNext { first, end ->
            val start = if (first == 0) 0f else rows.start(first)
            val bottom = rows.start(end - 1) + rows.size((end - 1)..(end - 1))
            MeasuredTableRow(style, start, bottom - start)
        }
    }
}
