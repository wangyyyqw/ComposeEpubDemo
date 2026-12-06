package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.css.CssGradient
import dev.composeepub.demo.css.CssBackgroundPosition
import dev.composeepub.demo.css.CssBackgroundRepeat
import dev.composeepub.demo.css.CssBackgroundSize
import dev.composeepub.demo.css.CssConicGradient
import dev.composeepub.demo.css.CssGradientStop
import dev.composeepub.demo.css.CssLinearGradient
import dev.composeepub.demo.css.CssRadialGradient
import dev.composeepub.demo.css.CssRadialShape
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

internal data class ReaderBackgroundImage(
    val bitmap: ImageBitmap,
    val repeat: CssBackgroundRepeat,
    val size: CssBackgroundSize,
    val position: CssBackgroundPosition,
)

/** 用作者整页背景覆盖当前画布范围；无作者背景时什么都不画。 */
internal fun DrawScope.drawAuthorPageBackground(
    color: Color?,
    gradient: CssGradient?,
    image: ReaderBackgroundImage? = null,
    opacity: Float = 1f,
) {
    if (opacity <= 0f) return
    val full = Rect(0f, 0f, size.width, size.height)
    if (opacity >= 1f) {
        drawAuthorPageBackground(full, color, gradient, image)
        return
    }
    drawIntoCanvas { canvas -> canvas.saveLayer(full, Paint().apply { alpha = opacity }) }
    try {
        drawAuthorPageBackground(full, color, gradient, image)
    } finally {
        drawIntoCanvas { it.restore() }
    }
}

private fun DrawScope.drawAuthorPageBackground(
    full: Rect,
    color: Color?,
    gradient: CssGradient?,
    image: ReaderBackgroundImage?,
) {
    color?.let { drawRect(it, full.topLeft, full.size) }
    image?.let { drawReaderBackgroundImage(it, full) }
    gradient?.let { drawReaderGradient(it, full) }
}

/** 绘制 CSS 背景图：按 size 计算瓦片尺寸，repeat 横向／纵向平铺，position 为剩余空间偏移。 */
internal fun DrawScope.drawReaderBackgroundImage(image: ReaderBackgroundImage, rect: Rect) {
    if (rect.width <= 0f || rect.height <= 0f) return
    val bitmap = image.bitmap
    val tile = backgroundTileSize(image, rect)
    if (tile.width <= 0f || tile.height <= 0f) return
    val offsetX = image.position.x.resolve(rect.width - tile.width)
    val offsetY = image.position.y.resolve(rect.height - tile.height)
    val repeatX = image.repeat != CssBackgroundRepeat.NoRepeat && image.repeat != CssBackgroundRepeat.RepeatY
    val repeatY = image.repeat != CssBackgroundRepeat.NoRepeat && image.repeat != CssBackgroundRepeat.RepeatX
    // 对齐冻结基线的 repeat 相位：起点减偏移余数，让首瓦片覆盖左／上边。
    val startX = if (repeatX) rect.left - positiveModulo(offsetX, tile.width) else rect.left + offsetX
    val startY = if (repeatY) rect.top - positiveModulo(offsetY, tile.height) else rect.top + offsetY
    val columns = if (repeatX) ceil((rect.right - startX) / tile.width).toInt() else 1
    val rows = if (repeatY) ceil((rect.bottom - startY) / tile.height).toInt() else 1
    val dstWidth = tile.width.roundToInt().coerceAtLeast(1)
    val dstHeight = tile.height.roundToInt().coerceAtLeast(1)
    clipRect(rect.left, rect.top, rect.right, rect.bottom) {
        for (row in 0 until rows) {
            for (column in 0 until columns) {
                drawImage(
                    image = bitmap,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(bitmap.width, bitmap.height),
                    dstOffset = IntOffset(
                        (startX + column * tile.width).roundToInt(),
                        (startY + row * tile.height).roundToInt(),
                    ),
                    dstSize = IntSize(dstWidth, dstHeight),
                    filterQuality = FilterQuality.Medium,
                )
            }
        }
    }
}

private fun backgroundTileSize(image: ReaderBackgroundImage, rect: Rect): Size {
    val naturalWidth = image.bitmap.width.toFloat()
    val naturalHeight = image.bitmap.height.toFloat()
    if (naturalWidth <= 0f || naturalHeight <= 0f) return Size.Zero
    return when (val size = image.size) {
        CssBackgroundSize.Auto -> Size(naturalWidth, naturalHeight)
        CssBackgroundSize.Cover, CssBackgroundSize.Contain -> {
            val scaleX = rect.width / naturalWidth
            val scaleY = rect.height / naturalHeight
            val scale = if (size == CssBackgroundSize.Cover) max(scaleX, scaleY) else minOf(scaleX, scaleY)
            Size(naturalWidth * scale, naturalHeight * scale)
        }
        is CssBackgroundSize.Explicit -> {
            val width = size.width?.resolve(rect.width)
            val height = size.height?.resolve(rect.height)
            when {
                width != null && height != null -> Size(width, height)
                width != null -> Size(width, width * naturalHeight / naturalWidth)
                height != null -> Size(height * naturalWidth / naturalHeight, height)
                else -> Size(naturalWidth, naturalHeight)
            }
        }
    }
}

private fun positiveModulo(value: Float, modulus: Float): Float {
    if (modulus <= 0f) return 0f
    val result = value % modulus
    return if (result < 0f) result + modulus else result
}

internal fun DrawScope.drawReaderGradient(gradient: CssGradient, rect: Rect) {
    if (rect.width <= 0f || rect.height <= 0f) return
    when (gradient) {
        is CssLinearGradient -> drawLinearGradient(gradient, rect)
        is CssRadialGradient -> drawRadialGradient(gradient, rect)
        is CssConicGradient -> drawConicGradient(gradient, rect)
    }
}

private fun DrawScope.drawConicGradient(gradient: CssConicGradient, rect: Rect) {
    if (gradient.stops.size < 2) return
    val brush = Brush.sweepGradient(
        colorStops = gradient.stops.mapIndexed { index, stop ->
            index.toFloat() / (gradient.stops.size - 1) to Color(stop.color.toInt())
        }.toTypedArray(),
        center = rect.center,
    )
    // Compose 的 sweep 从三点开始；旋转画布并交换局部矩形宽高，令色标起点落在十二点。
    withTransform({ rotate(-90f, rect.center) }) {
        drawRect(
            brush = brush,
            topLeft = Offset(rect.center.x - rect.height / 2f, rect.center.y - rect.width / 2f),
            size = Size(rect.height, rect.width),
        )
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
