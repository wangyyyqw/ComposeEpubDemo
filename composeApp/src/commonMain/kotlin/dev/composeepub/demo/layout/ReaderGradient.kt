package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import dev.composeepub.demo.css.CssGradient
import dev.composeepub.demo.css.CssGradientStop
import dev.composeepub.demo.css.CssLinearGradient
import dev.composeepub.demo.css.CssRadialGradient
import dev.composeepub.demo.css.CssRadialShape
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** 用作者整页背景覆盖当前画布范围；无作者背景时什么都不画。 */
internal fun DrawScope.drawAuthorPageBackground(color: Color?, gradient: CssGradient?) {
    val full = Rect(0f, 0f, size.width, size.height)
    color?.let { drawRect(it, full.topLeft, full.size) }
    gradient?.let { drawReaderGradient(it, full) }
}

internal fun DrawScope.drawReaderGradient(gradient: CssGradient, rect: Rect) {
    if (rect.width <= 0f || rect.height <= 0f) return
    when (gradient) {
        is CssLinearGradient -> drawLinearGradient(gradient, rect)
        is CssRadialGradient -> drawRadialGradient(gradient, rect)
    }
}

private fun DrawScope.drawLinearGradient(gradient: CssLinearGradient, rect: Rect) {
    val radians = gradient.angleDegrees * kotlin.math.PI.toFloat() / 180f
    val dx = sin(radians)
    val dy = -cos(radians)
    val length = abs(dx) * rect.width + abs(dy) * rect.height
    if (length <= 0f) return
    val resolved = resolveGradientStops(gradient.stops, length, gradient.repeating) ?: return
    val half = Offset(dx * length / 2f, dy * length / 2f)
    val begin = rect.center - half
    val end = if (gradient.repeating) {
        begin + Offset(dx, dy) * max(1e-6f, resolved.periodFraction * length)
    } else {
        rect.center + half
    }
    drawRect(
        brush = Brush.linearGradient(
            *resolved.stops.map { it.position to Color(it.color.toInt()) }.toTypedArray(),
            start = begin,
            end = end,
            tileMode = if (gradient.repeating) TileMode.Repeated else TileMode.Clamp,
        ),
        topLeft = rect.topLeft,
        size = rect.size,
    )
}

private fun DrawScope.drawRadialGradient(gradient: CssRadialGradient, rect: Rect) {
    val cx = rect.left + gradient.centerX.resolve(rect.width)
    val cy = rect.top + gradient.centerY.resolve(rect.height)
    val dx = max(cx - rect.left, rect.right - cx)
    val dy = max(cy - rect.top, rect.bottom - cy)
    if (dx <= 0f || dy <= 0f) return
    val radius = if (gradient.shape == CssRadialShape.Circle) sqrt(dx * dx + dy * dy) else dx * sqrt(2f)
    val resolved = resolveGradientStops(gradient.stops, radius, gradient.repeating) ?: return
    val brushRadius = if (gradient.repeating) max(1e-6f, resolved.periodFraction * radius) else radius
    val brush = Brush.radialGradient(
        *resolved.stops.map { it.position to Color(it.color.toInt()) }.toTypedArray(),
        center = Offset(cx, cy),
        radius = brushRadius,
        tileMode = if (gradient.repeating) TileMode.Repeated else TileMode.Clamp,
    )
    if (gradient.shape == CssRadialShape.Circle) {
        drawRect(brush, rect.topLeft, rect.size)
        return
    }
    // Compose 只有圆形径向画刷：在中心处压缩 y，使圆形画刷呈现椭圆。
    val ry = dy * sqrt(2f)
    val scaleY = ry / radius
    if (scaleY <= 0f) return
    clipRect(rect.left, rect.top, rect.right, rect.bottom) {
        withTransform({ scale(1f, scaleY, pivot = Offset(cx, cy)) }) {
            val top = cy + (rect.top - cy) / scaleY
            drawRect(brush, Offset(rect.left, top), Size(rect.width, rect.height / scaleY))
        }
    }
}

internal data class ResolvedGradientStop(val color: UInt, val position: Float)
internal data class ResolvedGradient(val stops: List<ResolvedGradientStop>, val periodFraction: Float)

/** 百分比直接取比例，像素按渐变线长／半径换算；未定位色标在相邻定位点间均分。 */
internal fun resolveGradientStops(
    stops: List<CssGradientStop>,
    extent: Float,
    repeating: Boolean,
): ResolvedGradient? {
    if (stops.size < 2 || extent <= 0f) return null
    val positions = arrayOfNulls<Float>(stops.size)
    stops.forEachIndexed { index, stop ->
        positions[index] = stop.position ?: stop.positionPx?.takeIf { extent > 0f }?.div(extent)
    }
    positions[0] = positions[0] ?: 0f
    positions[positions.lastIndex] = positions[positions.lastIndex] ?: 1f
    var previous = 0f
    for (index in positions.indices) {
        val value = positions[index] ?: continue
        val clamped = max(value, previous)
        positions[index] = clamped
        previous = clamped
    }
    var cursor = 0
    while (cursor < positions.size) {
        if (positions[cursor] != null) {
            cursor++
            continue
        }
        val start = cursor - 1
        var end = cursor
        while (end < positions.size && positions[end] == null) end++
        val from = requireNotNull(positions[start])
        val to = requireNotNull(positions[end])
        val step = (to - from) / (end - start)
        for (index in cursor until end) positions[index] = from + step * (index - start)
        cursor = end
    }
    val first = requireNotNull(positions.first())
    val period = requireNotNull(positions.last()) - first
    if (repeating && period <= 0f) return null
    val resolved = stops.mapIndexed { index, stop ->
        val position = requireNotNull(positions[index])
        ResolvedGradientStop(stop.color, if (repeating) (position - first) / period else position)
    }
    return ResolvedGradient(resolved, if (repeating) period else 1f)
}
