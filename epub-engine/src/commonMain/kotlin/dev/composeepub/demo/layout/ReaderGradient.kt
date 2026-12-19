package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.css.CssGradient
import dev.composeepub.demo.css.CssGradientScope
import dev.composeepub.demo.css.CssBackgroundClip
import dev.composeepub.demo.css.CssBackgroundLayer
import dev.composeepub.demo.css.CssBackgroundOrigin
import dev.composeepub.demo.css.CssBackgroundPosition
import dev.composeepub.demo.css.CssBackgroundRepeatMode
import dev.composeepub.demo.css.CssBorders
import dev.composeepub.demo.css.CssBoxDecoration
import dev.composeepub.demo.css.CssClipPath
import dev.composeepub.demo.css.CssInsets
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
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

internal sealed interface ReaderBackgroundLayer {
    val spec: CssBackgroundLayer?
}

internal data class ReaderBackgroundImage(
    val bitmap: ImageBitmap,
    val repeat: CssBackgroundRepeat,
    val size: CssBackgroundSize,
    val position: CssBackgroundPosition,
    val resourcePath: String? = null,
    override val spec: CssBackgroundLayer? = null,
    /** 混合背景按作者顺序存放所有可绘制层，单层沿用原记录。 */
    val layers: List<ReaderBackgroundLayer> = emptyList(),
) : ReaderBackgroundLayer {
    inline fun forEachBitmap(visit: (ImageBitmap) -> Unit) {
        if (layers.isEmpty()) visit(bitmap)
        else for (layer in layers) if (layer is ReaderBackgroundImage) visit(layer.bitmap)
    }
}

internal data class ReaderBackgroundGradient(
    val gradient: CssGradient,
    val repeat: CssBackgroundRepeat,
    val size: CssBackgroundSize,
    val position: CssBackgroundPosition,
    override val spec: CssBackgroundLayer? = null,
    val layers: List<ReaderBackgroundGradient> = emptyList(),
) : ReaderBackgroundLayer

internal fun CssBackgroundLayer.readerGradient(): ReaderBackgroundGradient? =
    gradient?.let { ReaderBackgroundGradient(it, repeat, size, position, this) }

internal fun CssStyle.readerBackgroundGradient(): ReaderBackgroundGradient? {
    val layers = backgroundLayers
    if (layers.size < 2) return layers.firstOrNull()?.readerGradient()
    val gradients = layers.mapNotNull { it.readerGradient() }
    return if (gradients.size > 1) gradients.first().copy(layers = gradients) else gradients.firstOrNull()
}

internal data class ReaderBackgroundBox(
    val border: CssBorders, val padding: CssInsets, val colorClip: CssBackgroundClip, val radius: CssClipPath?,
    val starts: Boolean = true, val ends: Boolean = true,
    val decoration: CssBoxDecoration? = null,
) {
    fun slice(first: Boolean, last: Boolean): ReaderBackgroundBox =
        if (radius == null && decoration == null || first && last) this else copy(starts = first, ends = last)

    fun outline(rect: Rect) = radius?.let { clipPathFor(it, rect, starts, ends) }

    fun paddingBox(rect: Rect) = Rect(
        rect.left + border.left.effectiveWidth, rect.top + border.top.effectiveWidth,
        rect.right - border.right.effectiveWidth, rect.bottom - border.bottom.effectiveWidth,
    )

    private fun contentBox(rect: Rect): Rect {
        val inner = paddingBox(rect)
        return Rect(
            inner.left + padding.left.resolve(rect.width), inner.top + padding.top.resolve(rect.width),
            inner.right - padding.right.resolve(rect.width), inner.bottom - padding.bottom.resolve(rect.width),
        )
    }

    fun clip(rect: Rect, mode: CssBackgroundClip = colorClip): Rect = when (mode) {
        CssBackgroundClip.BorderBox -> rect
        CssBackgroundClip.ContentBox -> contentBox(rect)
        CssBackgroundClip.Text, CssBackgroundClip.PaddingBox -> paddingBox(rect)
    }

    fun origin(rect: Rect, mode: CssBackgroundOrigin): Rect = when (mode) {
        CssBackgroundOrigin.BorderBox -> rect
        CssBackgroundOrigin.ContentBox -> contentBox(rect)
        CssBackgroundOrigin.PaddingBox -> paddingBox(rect)
    }
}

internal fun CssStyle.readerBackgroundBox(): ReaderBackgroundBox? {
    val layers = backgroundLayers
    val colorClip = layers.lastOrNull()?.clip ?: backgroundClip
    val decoration = backgroundPosition.area.decoration?.takeIf { it.visible }
    if (decoration == null && !hasBorderRadius && colorClip == CssBackgroundClip.BorderBox && layers.isEmpty()) return null
    return ReaderBackgroundBox(border, padding, colorClip, borderRadiusClip, decoration = decoration)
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
    drawBackgroundLayers(full, image, gradient)
}

/** 首项在最上层。图片全部缺失时仍可绘制独立的渐变层。 */
internal fun DrawScope.drawBackgroundLayers(
    rect: Rect, image: ReaderBackgroundImage?, gradient: ReaderBackgroundGradient?, box: ReaderBackgroundBox? = null,
    rowClip: Rect? = null,
) {
    val layers = image?.layers ?: gradient?.layers ?: return
    if (layers.isEmpty()) {
        image?.let { drawBackgroundLayer(it, rect, box, rowClip) }
        gradient?.let { drawBackgroundLayer(it, rect, box, rowClip) }
    } else {
        for (i in layers.indices.reversed()) drawBackgroundLayer(layers[i], rect, box, rowClip)
    }
}

private fun DrawScope.drawBackgroundLayer(layer: ReaderBackgroundLayer, rect: Rect, box: ReaderBackgroundBox?, rowClip: Rect?) {
    val spec = layer.spec.takeIf { rowClip == null }
    val origin = if (box != null && spec != null) box.origin(rect, spec.origin) else rect
    // 定位盒决定瓦片尺寸和起点，平铺和负偏移都可以延伸到定位盒外。
    val painting = rowClip ?: if (box != null && spec != null) box.clip(rect, spec.clip) else rect
    if (origin.isEmpty || painting.isEmpty) return
    when (layer) {
        is ReaderBackgroundImage -> drawReaderBackgroundImage(layer, origin, painting)
        is ReaderBackgroundGradient -> drawReaderBackgroundGradient(layer, origin, painting)
    }
}

/** 绘制 CSS 背景图：按 size 计算瓦片尺寸，repeat 横向／纵向平铺，position 为剩余空间偏移。 */
internal fun DrawScope.drawReaderBackgroundImage(image: ReaderBackgroundImage, rect: Rect, painting: Rect = rect) {
    val tile = roundTiles(backgroundTileSize(image, rect), rect.size, image.repeat, image.size)
    val tiles = backgroundTileGrid(rect, painting, tile, image.repeat, image.position) ?: return
    // 单张图恰好铺满定位框时只计算一次边缘覆盖，避免与同范围裁剪叠乘。
    if (tiles.count == IntSize(1, 1) && tiles.start == painting.topLeft && tiles.size == painting.size &&
        drawSampledImage(image.bitmap, painting)
    ) return
    clipRect(painting.left, painting.top, painting.right, painting.bottom) {
        drawBackgroundTiles(image.bitmap, tiles)
    }
}

private data class BackgroundTileGrid(val size: Size, val start: Offset, val count: IntSize, val step: Size)
private data class TileAxis(val start: Float, val step: Float, val count: Float)
private data class TileRegion(val start: Float, val length: Float, val clipStart: Float, val clipEnd: Float)

/** round 先适配定位区整份数，另一轴为 auto 时仅图片保持原比例。 */
private fun roundTiles(tile: Size, area: Size, repeat: CssBackgroundRepeat, imageSize: CssBackgroundSize?): Size {
    val x = repeat.x == CssBackgroundRepeatMode.Round
    val y = repeat.y == CssBackgroundRepeatMode.Round
    if ((!x && !y) || !validBackgroundSize(tile)) return tile
    fun fit(length: Float, space: Float): Float {
        val n = floor(space / length + .5f)
        return if (n.isFinite()) space / max(1f, n) else length
    }
    var width = if (x) fit(tile.width, area.width) else tile.width
    var height = if (y) fit(tile.height, area.height) else tile.height
    val autoWidth = imageSize == CssBackgroundSize.Auto || imageSize is CssBackgroundSize.Explicit && imageSize.width == null
    val autoHeight = imageSize == CssBackgroundSize.Auto || imageSize is CssBackgroundSize.Explicit && imageSize.height == null
    if (x && !y && autoHeight) height *= width / tile.width
    if (y && !x && autoWidth) width *= height / tile.height
    return Size(width, height)
}

/** 图片与渐变共用相位、可见计数和预算；超限时只返回覆盖绘制区的一张瓦片。 */
private fun backgroundTileGrid(
    rect: Rect, painting: Rect, tile: Size, repeat: CssBackgroundRepeat, position: CssBackgroundPosition,
): BackgroundTileGrid? {
    if (!rect.isFinite || !validBackgroundSize(rect.size) || !validBackgroundSize(tile)) return null
    val x = TileRegion(rect.left, rect.width, painting.left, painting.right)
        .tiles(tile.width, repeat.x, position.x.resolve(rect.width - tile.width)) ?: return null
    val y = TileRegion(rect.top, rect.height, painting.top, painting.bottom)
        .tiles(tile.height, repeat.y, position.y.resolve(rect.height - tile.height)) ?: return null
    if (!BackgroundTileDiagnostics.withinBudget(x.count, y.count)) {
        return BackgroundTileGrid(painting.size, painting.topLeft, IntSize(1, 1), painting.size)
    }
    return BackgroundTileGrid(tile, Offset(x.start, y.start), IntSize(x.count.toInt(), y.count.toInt()), Size(x.step, y.step))
}

private fun TileRegion.tiles(tile: Float, mode: CssBackgroundRepeatMode, offset: Float): TileAxis? {
    if (!offset.isFinite()) return null
    val fit = length / tile
    if (mode == CssBackgroundRepeatMode.NoRepeat || mode == CssBackgroundRepeatMode.Space && fit < 2f) {
        val first = start + offset
        return if (first >= clipEnd || first + tile <= clipStart) null else TileAxis(first, tile, 1f)
    }
    if (!fit.isFinite()) return TileAxis(start, tile, Float.POSITIVE_INFINITY)
    val spaced = mode == CssBackgroundRepeatMode.Space
    val step = if (spaced) (length - tile) / (floor(fit) - 1) else tile
    // repeat 和 round 共用指定位置，向两侧补齐。space 在能放下两块时贴齐两端。
    val anchor = if (spaced) start else start + positiveModulo(offset, tile)
    var first = anchor + floor((clipStart - anchor) / step) * step
    if (first + tile <= clipStart) first += step
    if (!first.isFinite() || first >= clipEnd) return null
    return TileAxis(first, step, ceil((clipEnd - first) / step))
}

private fun validBackgroundSize(size: Size): Boolean =
    size.width.isFinite() && size.height.isFinite() && size.width > 0f && size.height > 0f

private fun DrawScope.drawBackgroundTiles(bitmap: ImageBitmap, tiles: BackgroundTileGrid) {
    val (tile, start, count, step) = tiles
    for (row in 0 until count.height) {
        for (column in 0 until count.width) {
            withTransform({
                translate(start.x + column * step.width, start.y + row * step.height)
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

internal fun DrawScope.drawReaderBackgroundGradient(background: ReaderBackgroundGradient, rect: Rect, painting: Rect = rect) {
    val tile = roundTiles(gradientTileSize(background.size, rect), rect.size, background.repeat, null)
    val tiles = backgroundTileGrid(rect, painting, tile, background.repeat, background.position) ?: return
    clipRect(painting.left, painting.top, painting.right, painting.bottom) {
        for (row in 0 until tiles.count.height) {
            for (column in 0 until tiles.count.width) {
                withTransform({ translate(tiles.start.x + column * tiles.step.width, tiles.start.y + row * tiles.step.height) }) {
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
    val shader = linearShader(gradient, rect) ?: return
    drawRect(ShaderBrush(shader), rect.topLeft, rect.size)
}

/** 字形与背景共用渐变方向、色标位置和重复周期。画刷只作用于文字前景。 */
internal data class ReaderTextGradient(
    val gradient: CssLinearGradient,
    val scope: CssGradientScope?,
    val bounds: Rect? = null,
) : ShaderBrush() {
    override fun createShader(size: Size): Shader {
        val area = bounds ?: Rect(Offset.Zero, size)
        linearShader(gradient, area)?.let { return it }
        val color = Color(gradient.stops.first().color.toInt())
        return LinearGradientShader(Offset.Zero, Offset(1f, 0f), listOf(color, color))
    }
}

private fun linearShader(gradient: CssLinearGradient, rect: Rect): Shader? {
    val radians = gradient.angleDegrees * kotlin.math.PI.toFloat() / 180f
    val dx = sin(radians)
    val dy = -cos(radians)
    val length = abs(dx) * rect.width + abs(dy) * rect.height
    val resolved = resolveGradientStops(gradient.stops, length, gradient.repeating) ?: return null
    val half = Offset(dx * length / 2f, dy * length / 2f)
    val begin = rect.center - half
    val end = if (gradient.repeating) {
        begin + Offset(dx, dy) * max(1e-6f, resolved.periodFraction * length)
    } else {
        rect.center + half
    }
    return LinearGradientShader(
        begin, end, resolved.stops.map { Color(it.color.toInt()) }, resolved.stops.map { it.position },
        if (gradient.repeating) TileMode.Repeated else TileMode.Clamp,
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
