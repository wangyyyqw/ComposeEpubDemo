package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssAlignContent
import dev.composeepub.demo.css.CssGrid
import dev.composeepub.demo.css.CssGridAxis
import dev.composeepub.demo.css.CssGridTrack
import dev.composeepub.demo.css.CssMeasure
import dev.composeepub.demo.css.GRID_TRACK_LIMIT
import dev.composeepub.demo.css.isPercentBased
import kotlin.math.floor

internal data class GridDemand(val range: IntRange, val size: Float, val minimum: Float = 0f)

/** 同一套轨道算法处理行和列。自动高度的百分比先按内容求值。 */
internal class GridTracks(
    private val grid: CssGrid,
    private val axis: CssGridAxis,
    private val available: Float?,
    areaCount: Int,
) {
    private val gap = (axis.gap?.resolve(available ?: 0f) ?: 0f).coerceAtLeast(0f)
    private val tracks = axis.template.tracks.toMutableList()
    private var repeated = axis.template.repeat
    private val explicitCount: Int
    private val sizes = mutableListOf<Float>()
    private val starts = mutableListOf<Float>()
    private val collapsed = mutableSetOf<Int>()
    val count get() = tracks.size
    val extent get() = starts.last() + sizes.last()
    fun start(index: Int) = starts[index]
    fun size(range: IntRange) = starts[range.last] + sizes[range.last] - starts[range.first]

    private fun CssMeasure?.pixels(): Float? {
        val length = this?.length(grid.font, grid.root) ?: return null
        if (available == null && length.isPercentBased()) return null
        return length.resolve(available ?: 0f).coerceAtLeast(0f)
    }

    init {
        if (!repeated.isEmpty() && available != null) {
            val pattern = tracks.slice(repeated)
            val widths = tracks.map { maxOf(it.max.pixels() ?: 0f, it.min.pixels() ?: 0f, 1f) + gap }
            val room = available + gap - widths.sum()
            val extra = floor(room / widths.slice(repeated).sum()).toInt()
                .coerceIn(0, (GRID_TRACK_LIMIT - tracks.size) / pattern.size)
            repeat(extra) { tracks.addAll(repeated.first, pattern) }
            repeated = repeated.first..repeated.last + pattern.size * extra
        }
        explicitCount = count
        expand(areaCount)
    }

    private fun expand(needed: Int) {
        val implicit = axis.implicit
        while (count < needed) {
            val index = count - explicitCount
            tracks += if (implicit.isEmpty()) CssGridTrack() else implicit[index % implicit.size]
        }
    }

    fun layout(items: List<GridDemand>, align: CssAlignContent) {
        val needed = items.maxOfOrNull { it.range.last + 1 } ?: 0
        expand(needed)
        if (axis.template.fit) repeated.filterTo(collapsed) { i -> items.none { i in it.range } }
        for ((i, track) in tracks.withIndex()) sizes += if (i in collapsed) 0f else track.min.pixels() ?: 0f
        val active = tracks.indices.filterNot { it in collapsed }
        val flexible = active.filter { (tracks[it].fraction ?: 0f) > 0f }
        val auto = active.filter { tracks[it].fraction == null && tracks[it].max.pixels() == null }
        for (item in items.sortedBy { it.range.last - it.range.first }) grow(item)
        val budget = available?.minus(gap * (active.size - 1))
        if (budget != null) maximize(active, budget)
        distributeFractions(flexible, budget)
        val free = ((budget ?: sizes.sum()) - sizes.sum()).coerceAtLeast(0f)
        if (align == CssAlignContent.Stretch) for (i in auto) sizes[i] += free / auto.size
        position(align, active.size, free)
    }

    private fun grow(item: GridDemand) {
        val first = item.range.first
        if (first == item.range.last && tracks[first].fraction != null && tracks[first].min == null) {
            sizes[first] = maxOf(sizes[first], item.minimum)
        }
        var needed = item.size - gap * (item.range.last - first)
        for (i in item.range) needed -= sizes[i]
        if (needed <= 0f) return
        val flex = item.range.filter { (tracks[it].fraction ?: 0f) > 0f }
        if (flex.isNotEmpty() && available != null) return
        val targets = flex.ifEmpty { item.range.filter { tracks[it].max.pixels() == null } }
        val weight = targets.sumOf { (tracks[it].fraction ?: 1f).toDouble() }.toFloat()
        if (weight > 0f) for (i in targets) sizes[i] += needed * (tracks[i].fraction ?: 1f) / weight
    }

    private fun maximize(active: List<Int>, budget: Float) {
        var free = budget - sizes.sum()
        val bounded = active.filter { (tracks[it].max.pixels() ?: 0f) > sizes[it] }
            .sortedBy { checkNotNull(tracks[it].max.pixels()) - sizes[it] }
        for ((index, i) in bounded.withIndex()) {
            if (free <= 0f) break
            val growth = minOf(free / (bounded.size - index), checkNotNull(tracks[i].max.pixels()) - sizes[i])
            sizes[i] += growth
            free -= growth
        }
    }

    // 先冻结超过比例份额的最小轨道，再用余量计算 1fr。
    private fun distributeFractions(flex: List<Int>, budget: Float?) {
        if (flex.isEmpty()) return
        fun weight(i: Int) = checkNotNull(tracks[i].fraction)
        if (budget == null) {
            val unit = flex.maxOf { sizes[it] / weight(it).coerceAtLeast(1f) }
            for (i in flex) sizes[i] = maxOf(sizes[i], unit * weight(i))
            return
        }
        var room = budget - sizes.sum()
        var total = 0f
        for (i in flex) {
            room += sizes[i]
            total += weight(i)
        }
        for (i in flex.sortedByDescending { sizes[it] / weight(it) }) {
            val share = room / total.coerceAtLeast(1f) * weight(i)
            if (share >= sizes[i]) sizes[i] = share else {
                room -= sizes[i]
                total -= weight(i)
            }
        }
    }

    private fun position(align: CssAlignContent, active: Int, free: Float) {
        val extra = when (align) {
            CssAlignContent.SpaceBetween -> if (active > 1) free / (active - 1) else 0f
            CssAlignContent.SpaceAround -> free / active.coerceAtLeast(1)
            CssAlignContent.SpaceEvenly -> free / (active + 1)
            else -> 0f
        }
        var cursor = when (align) {
            CssAlignContent.FlexEnd -> free
            CssAlignContent.Center -> free / 2
            CssAlignContent.SpaceAround -> extra / 2
            CssAlignContent.SpaceEvenly -> extra
            else -> 0f
        }
        var nextGap = 0f
        for (i in tracks.indices) {
            if (i !in collapsed) cursor += nextGap
            starts += cursor
            cursor += sizes[i]
            if (i !in collapsed) nextGap = gap + extra
        }
    }
}
