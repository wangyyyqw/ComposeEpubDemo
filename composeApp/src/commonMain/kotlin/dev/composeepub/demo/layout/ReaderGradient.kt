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
import dev.composeepub.demo.css.CssStyle
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

internal data class ReaderBackgroundImage(
    val bitmap: ImageBitmap,
    val repeat: CssBackgroundRepeat,
    val size: CssBackgroundSize,
    val position: CssBackgroundPosition,
    val resourcePath: String? = null,
)

internal data class ReaderBackgroundGradient(
    val gradient: CssGradient,
    val repeat: CssBackgroundRepeat,
    val size: CssBackgroundSize,
    val position: CssBackgroundPosition,
)

internal fun CssStyle.readerBackgroundGradient(): ReaderBackgroundGradient? = backgroundGradient?.let {
    ReaderBackgroundGradient(it, backgroundRepeat, backgroundSize, backgroundPosition)
}

internal const val DEFAULT_BACKGROUND_TILE_LIMIT = 4096

/** 瓦片降级诊断仅保存几何与预算，不保存图片、章节内容或瓦片列表。 */
internal data class BackgroundTileLimitDiagnostic(val columns: Float, val rows: Float, val maximumTiles: Int)

/** 只保留累计次数及最近一次降级；正式绘制入口在超预算时记录。 */
internal object BackgroundTileDiagnostics {
    var fallbackCount: Long = 0
        private set
    var lastFallback: BackgroundTileLimitDiagnostic? = null
        private set

    fun withinBudget(columns: Float, rows: Float): Boolean {
        // 先除再比较，保留浮点原计数，避免整数饱和及计数乘积溢出。
        if (columns <= DEFAULT_BACKGROUND_TILE_LIMIT / rows) return true
        fallbackCount++
        lastFallback = BackgroundTileLimitDiagnostic(columns, rows, DEFAULT_BACKGROUND_TILE_LIMIT)
        return false
    }
}

/** 用作者整页背景覆盖指定范围；默认覆盖当前画布，无作者背景时什么都不画。 */
internal fun DrawScope.drawAuthorPageBackground(
    color: Color?,
    gradient: ReaderBackgroundGradient?,
    image: ReaderBackgroundImage? = null,
    opacity: Float = 1f,
    bounds: Rect = Rect(Offset.Zero, size),
) {
    if (opacity <= 0f) return
    val full = bounds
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
    gradient: ReaderBackgroundGradient?,
    image: ReaderBackgroundImage?,
) {
    color?.let { drawRect(it, full.topLeft, full.size) }
    image?.let { drawReaderBackgroundImage(it, full) }
    gradient?.let { drawReaderBackgroundGradient(it, full) }
}

/** 绘制 CSS 背景图：按 size 计算瓦片尺寸，repeat 横向／纵向平铺，position 为剩余空间偏移。 */
internal fun DrawScope.drawReaderBackgroundImage(image: ReaderBackgroundImage, rect: Rect) {
    val tiles = backgroundTileGrid(rect, backgroundTileSize(image, rect), image.repeat, image.position) ?: return
    // 单张图恰好铺满定位框时只计算一次边缘覆盖，避免与同范围裁剪叠乘。
    if (tiles.count == IntSize(1, 1) && tiles.start == rect.topLeft && tiles.size == rect.size &&
        drawSampledImage(image.bitmap, rect)
    ) return
    clipRect(rect.left, rect.top, rect.right, rect.bottom) {
        drawBackgroundTiles(image.bitmap, tiles.size, tiles.start, tiles.count)
    }
}

private data class BackgroundTileGrid(val size: Size, val start: Offset, val count: IntSize)

/** 图片与渐变共用相位、可见计数和预算；超限时只返回覆盖定位区的一张瓦片。 */
private fun backgroundTileGrid(
    rect: Rect, tile: Size, repeat: CssBackgroundRepeat, position: CssBackgroundPosition,
): BackgroundTileGrid? {
    if (!rect.isFinite || !validBackgroundSize(rect.size)) return null
    if (!validBackgroundSize(tile)) return null
    val offsetX = position.x.resolve(rect.width - tile.width)
    val offsetY = position.y.resolve(rect.height - tile.height)
    if (!offsetX.isFinite() || !offsetY.isFinite()) return null
    val repeatX = repeat != CssBackgroundRepeat.NoRepeat && repeat != CssBackgroundRepeat.RepeatY
    val repeatY = repeat != CssBackgroundRepeat.NoRepeat && repeat != CssBackgroundRepeat.RepeatX
    // 对齐冻结基线的 repeat 相位：起点减偏移余数，让首瓦片覆盖左／上边。
    val startX = if (repeatX) rect.left - positiveModulo(offsetX, tile.width) else rect.left + offsetX
    val startY = if (repeatY) rect.top - positiveModulo(offsetY, tile.height) else rect.top + offsetY
    if (!startX.isFinite() || !startY.isFinite()) return null
    if (!repeatX && (startX >= rect.right || startX + tile.width <= rect.left)) return null
    if (!repeatY && (startY >= rect.bottom || startY + tile.height <= rect.top)) return null
    val columns = if (repeatX) ceil((rect.right - startX) / tile.width) else 1f
    val rows = if (repeatY) ceil((rect.bottom - startY) / tile.height) else 1f
    if (columns == 0f || rows == 0f) return null
    if (!BackgroundTileDiagnostics.withinBudget(columns, rows)) {
        return BackgroundTileGrid(rect.size, rect.topLeft, IntSize(1, 1))
    }
    return BackgroundTileGrid(tile, Offset(startX, startY), IntSize(columns.toInt(), rows.toInt()))
}

private fun validBackgroundSize(size: Size): Boolean =
    size.width.isFinite() && size.height.isFinite() && size.width > 0f && size.height > 0f

private fun DrawScope.drawBackgroundTiles(bitmap: ImageBitmap, tile: Size, start: Offset, count: IntSize) {
    for (row in 0 until count.height) {
        for (column in 0 until count.width) {
            withTransform({
                translate(start.x + column * tile.width, start.y + row * tile.height)
                scale(tile.width / bitmap.width, tile.height / bitmap.height, pivot = Offset.Zero)
            }) { drawImage(bitmap, filterQuality = FilterQuality.Medium) }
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

/** 整页单图复用 CSS 背景的 fit 和 position，保留小数坐标，避免高密度纸边按 CSS 像素取整留缝。 */
internal fun readerBackgroundImageTileRect(image: ReaderBackgroundImage, rect: Rect): Rect {
    val tile = backgroundTileSize(image, rect)
    return Rect(
        Offset(
            rect.left + image.position.x.resolve(rect.width - tile.width),
            rect.top + image.position.y.resolve(rect.height - tile.height),
        ),
        tile,
    )
}

private fun positiveModulo(value: Float, modulus: Float): Float {
    if (modulus <= 0f) return 0f
    val result = value % modulus
    return if (result < 0f) result + modulus else result
}

/** 渐变没有固有比例；单轴 auto 保留定位区对应尺寸，不能沿用图片的比例补全。 */
private fun gradientTileSize(size: CssBackgroundSize, rect: Rect): Size = when (size) {
    is CssBackgroundSize.Explicit -> Size(
        size.width?.resolve(rect.width) ?: rect.width,
        size.height?.resolve(rect.height) ?: rect.height,
    )
    else -> rect.size
}

internal fun DrawScope.drawReaderBackgroundGradient(background: ReaderBackgroundGradient, rect: Rect) {
    val tiles = backgroundTileGrid(rect, gradientTileSize(background.size, rect), background.repeat, background.position) ?: return
    clipRect(rect.left, rect.top, rect.right, rect.bottom) {
        for (row in 0 until tiles.count.height) {
            for (column in 0 until tiles.count.width) {
                withTransform({ translate(tiles.start.x + column * tiles.size.width, tiles.start.y + row * tiles.size.height) }) {
                    drawReaderGradient(background.gradient, Rect(Offset.Zero, tiles.size))
                }
            }
        }
    }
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
