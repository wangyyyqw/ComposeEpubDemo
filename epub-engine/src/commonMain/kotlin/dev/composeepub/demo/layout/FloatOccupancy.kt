package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect

internal enum class FloatSide { Left, Right }

/** 页内浮动占用矩形；left/right 为正文内容区绝对坐标。 */
internal data class FloatBand(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val side: FloatSide,
    val singleGlyphSize: Float = 0f,
) {
    val rect: Rect get() = Rect(left, top, right, bottom)
}

internal data class FloatPlacement(val left: Float, val top: Float)

/**
 * 单页浮动占用。文字在 [top, bottom) 垂直区间内按左右剩余宽度绕排；
 * 同侧多个浮动按矩形并集取最远边，不假设浮动等高。
 */
internal class FloatOccupancy {
    private val bands = mutableListOf<FloatBand>()

    val isEmpty: Boolean get() = bands.isEmpty()

    fun clear() = bands.clear()

    fun snapshot(): List<FloatBand> = bands.toList()

    fun restore(value: List<FloatBand>) {
        bands.clear()
        bands.addAll(value)
    }

    fun add(band: FloatBand) {
        if (band.right > band.left && band.bottom > band.top) bands += band
    }

    fun leftWidthAt(top: Float, bottom: Float, regionLeft: Float): Float {
        var edge = regionLeft
        for (band in bands) {
            if (band.side == FloatSide.Left && band.bottom > top && band.top < bottom) {
                edge = maxOf(edge, band.right)
            }
        }
        return (edge - regionLeft).coerceAtLeast(0f)
    }

    fun rightWidthAt(top: Float, bottom: Float, regionRight: Float): Float {
        var edge = regionRight
        for (band in bands) {
            if (band.side == FloatSide.Right && band.bottom > top && band.top < bottom) {
                edge = minOf(edge, band.left)
            }
        }
        return (regionRight - edge).coerceAtLeast(0f)
    }

    fun maxBottom(side: FloatSide): Float =
        bands.filter { it.side == side }.maxOfOrNull(FloatBand::bottom) ?: 0f

    fun hasBandIn(top: Float, bottom: Float): Boolean =
        bands.any { it.bottom > top + 0.01f && it.top < bottom - 0.01f }

    fun hasLargeGlyphAt(top: Float, bottom: Float, fontSize: Float): Boolean =
        bands.any { it.singleGlyphSize > fontSize && it.top < bottom && it.bottom > top }

    fun nextTopAbove(top: Float): Float? =
        bands.mapNotNull { it.top.takeIf { candidate -> candidate > top + 0.01f } }.minOrNull()

    /** 正文被压窄时只等当前行实际相交浮动的最近底边，再重新查询两侧占用。 */
    fun firstCollisionBottom(top: Float, bottom: Float, regionLeft: Float, regionRight: Float): Float? =
        bands.filter { it.top < bottom && it.bottom > top + 0.01f && it.left < regionRight && it.right > regionLeft }
            .minOfOrNull(FloatBand::bottom)

    fun removeSatisfiedBelow(top: Float, side: FloatSide) {
        bands.removeAll { it.side == side && it.bottom <= top + 0.01f }
    }

    /**
     * 从 preferredTop 起寻找第一个能容纳 width×height 的纵向位置。
     * 候选只取当前顶、已有浮动的顶与底；返回内容区绝对坐标。
     */
    fun place(
        preferredTop: Float,
        width: Float,
        height: Float,
        side: FloatSide,
        regionLeft: Float,
        regionRight: Float,
    ): FloatPlacement {
        val regionWidth = (regionRight - regionLeft).coerceAtLeast(0f)
        if (width <= 0f || height <= 0f || width > regionWidth + 0.01f) {
            return FloatPlacement(
                if (side == FloatSide.Left) regionLeft else regionRight - width,
                maxOf(preferredTop, maxBottom(side)),
            )
        }
        val candidates = buildSet {
            add(preferredTop)
            for (band in bands) {
                if (band.bottom > preferredTop) add(band.bottom)
                if (band.top > preferredTop) add(band.top)
            }
        }.filter { it >= preferredTop - 0.01f }.sorted()
        for (top in candidates) {
            val bottom = top + height
            val left = leftWidthAt(top, bottom, regionLeft)
            val right = rightWidthAt(top, bottom, regionRight)
            if (left + right + width <= regionWidth + 0.01f) {
                val x = if (side == FloatSide.Left) regionLeft + left else regionRight - right - width
                return FloatPlacement(x, top)
            }
        }
        val bottom = maxOf(preferredTop, maxBottom(FloatSide.Left), maxBottom(FloatSide.Right))
        return FloatPlacement(if (side == FloatSide.Left) regionLeft else regionRight - width, bottom)
    }
}
