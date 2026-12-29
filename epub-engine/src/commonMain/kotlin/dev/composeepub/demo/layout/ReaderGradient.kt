package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.RadialGradientShader
import androidx.compose.ui.graphics.SweepGradientShader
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
import dev.composeepub.demo.css.CssGradientStop
import dev.composeepub.demo.css.InterpolatedStops
import dev.composeepub.demo.css.stopDistances
import dev.composeepub.demo.css.CssBackgroundClip
import dev.composeepub.demo.css.CssBackgroundAttachment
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
import dev.composeepub.demo.css.CssLinearGradient
import dev.composeepub.demo.css.CssRadialGradient
import dev.composeepub.demo.css.CssRadialRadii
import dev.composeepub.demo.css.CssRadialShape
import dev.composeepub.demo.css.CssRadialSize
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.resolveBlockMargins
import dev.composeepub.demo.css.resolveBoxHeight
import dev.composeepub.demo.css.resolveBoxWidth
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

internal sealed interface ReaderBackgroundLayer {
    val spec: CssBackgroundLayer?
}

internal fun ReaderBackgroundLayer?.hasFixedAttachment(): Boolean = when (this) {
    null -> false
    is ReaderBackgroundImage -> spec?.attachment == CssBackgroundAttachment.Fixed || layers.any { it.hasFixedAttachment() }
    is ReaderBackgroundGradient -> spec?.attachment == CssBackgroundAttachment.Fixed || layers.any { it.hasFixedAttachment() }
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

    private fun contentBox(rect: Rect, referenceWidth: Float = rect.width): Rect {
        val inner = paddingBox(rect)
        return Rect(
            inner.left + padding.left.resolve(referenceWidth), inner.top + padding.top.resolve(referenceWidth),
            inner.right - padding.right.resolve(referenceWidth), inner.bottom - padding.bottom.resolve(referenceWidth),
        )
    }

    fun clip(rect: Rect, mode: CssBackgroundClip = colorClip): Rect = when (mode) {
        CssBackgroundClip.BorderBox -> rect
        CssBackgroundClip.ContentBox -> contentBox(rect)
        CssBackgroundClip.Text, CssBackgroundClip.PaddingBox -> paddingBox(rect)
    }

    fun origin(rect: Rect, mode: CssBackgroundOrigin, referenceWidth: Float = rect.width): Rect = when (mode) {
        CssBackgroundOrigin.BorderBox -> rect
        CssBackgroundOrigin.ContentBox -> contentBox(rect, referenceWidth)
        CssBackgroundOrigin.PaddingBox -> paddingBox(rect)
    }
}

internal fun CssStyle.readerBackgroundBox(): ReaderBackgroundBox? {
    val layers = backgroundLayers
    val colorClip = layers.lastOrNull()?.clip ?: backgroundClip
    val decoration = components.decoration.box?.takeIf { it.visible }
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

/** 画布承接 html 或 body 的背景，定位仍用根元素的盒。自动高度包含收尾时的折叠段距。 */
internal class ReaderCanvasBackground(
    private val style: CssStyle, layoutWidth: Float, extent: Float, private val first: Boolean, private val last: Boolean,
) {
    val box = ReaderBackgroundBox(style.border, style.padding, CssBackgroundClip.BorderBox, null)

    private val measuredHeight: Float

    init {
        // 从版心流高还原内容高。根盒的百分比内边距在绘制时再按实际纸宽计算。
        val top = if (first) style.margin.top.resolve(layoutWidth) else 0f
        val bottom = if (last) style.margin.bottom.resolve(layoutWidth) else 0f
        val insets = if (first && last) BoxInsets(style, layoutWidth) else null
        val edges = if (insets != null) insets.top + insets.bottom else 0f
        measuredHeight = (extent - top - bottom - edges).coerceAtLeast(0f)
    }

    fun borderBox(canvas: Rect): Rect {
        val insets = BoxInsets(style, canvas.width)
        val width = style.resolveBoxWidth(canvas.width) + insets.left + insets.right
        val margin = style.resolveBlockMargins(canvas.width, width, replaced = false)
        val x = canvas.left + margin.left.resolve(canvas.width)
        val y = canvas.top + if (first) margin.top.resolve(canvas.width) else 0f
        val height = if (first && last) {
            style.resolveBoxHeight(canvas.width, measuredHeight, canvas.height) + insets.top + insets.bottom
        } else measuredHeight
        return Rect(x, y, x + width, y + height)
    }
}

internal fun DrawScope.drawAuthorPageBackground(
    page: ReaderPage, bounds: Rect = Rect(Offset.Zero, size), fixedViewport: Rect? = null,
) {
    val opacity = page.authorPageOpacity
    if (opacity <= 0f) return
    if (opacity < 1f) drawIntoCanvas { it.saveLayer(bounds, Paint().apply { alpha = opacity }) }
    try {
        page.authorPageBackground?.let { drawRect(it, bounds.topLeft, bounds.size) }
        val root = page.canvasBackground
        if (page.authorPageBackgroundImage != null || page.authorPageGradient != null) {
            val area = BackgroundArea(root?.borderBox(bounds) ?: bounds, root?.box, bounds, fixedViewport ?: bounds)
            drawBackgroundLayers(area, page.authorPageBackgroundImage, page.authorPageGradient)
        }
    } finally {
        if (opacity < 1f) drawIntoCanvas { it.restore() }
    }
}

/** 普通块逐层应用 background-clip。画布和表格行则有独立的绘制边界。 */
internal class BackgroundArea(
    private val rect: Rect, private val box: ReaderBackgroundBox?, private val painting: Rect?, private val viewport: Rect?,
) {
    fun origin(spec: CssBackgroundLayer?): Rect = when {
        spec?.attachment == CssBackgroundAttachment.Fixed && viewport != null -> viewport
        box != null && spec != null -> box.origin(rect, spec.origin, painting?.width ?: rect.width)
        else -> rect
    }

    fun clip(spec: CssBackgroundLayer?): Rect =
        painting ?: if (box != null && spec != null) box.clip(rect, spec.clip) else rect
}

/** 首项在最上层。图片全部缺失时仍可绘制独立的渐变层。 */
internal fun DrawScope.drawBackgroundLayers(
    area: BackgroundArea, image: ReaderBackgroundImage?, gradient: ReaderBackgroundGradient?,
) {
    val layers = image?.layers ?: gradient?.layers ?: return
    if (layers.isEmpty()) {
        image?.let { drawBackgroundLayer(it, area) }
        gradient?.let { drawBackgroundLayer(it, area) }
    } else {
        for (i in layers.indices.reversed()) drawBackgroundLayer(layers[i], area)
    }
}

private fun DrawScope.drawBackgroundLayer(layer: ReaderBackgroundLayer, area: BackgroundArea) {
    val origin = area.origin(layer.spec)
    val painting = area.clip(layer.spec)
    // 空根盒仍可定位有固有尺寸的图片，例如只有背景的空文档。
    if (painting.isEmpty) return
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
    if (!rect.isFinite || rect.width !in 0f..Float.MAX_VALUE || rect.height !in 0f..Float.MAX_VALUE ||
        !validBackgroundSize(painting.size) || !validBackgroundSize(tile)) return null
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
    // 同一背景层中的瓦片只有平移量不同，复用色标、画刷和局部几何。
    val drawTile = background.gradient.prepareTile(Rect(Offset.Zero, tiles.size)) ?: return
    clipRect(painting.left, painting.top, painting.right, painting.bottom) {
        for (row in 0 until tiles.count.height) {
            for (column in 0 until tiles.count.width) {
                withTransform({ translate(tiles.start.x + column * tiles.step.width, tiles.start.y + row * tiles.step.height) }) {
                    drawTile()
                }
            }
        }
    }
}

internal fun CssGradient.prepareTile(rect: Rect): (DrawScope.() -> Unit)? {
    // 单色标仍使用图像的尺寸、平铺和裁剪，瓦片内部无需着色器。
    if (stops.size == 1) {
        val color = Color(stops.first().color.toInt())
        return { drawRect(color, rect.topLeft, rect.size) }
    }
    val brush = gradientBrush(rect) ?: return null
    return { drawRect(brush, rect.topLeft, rect.size) }
}

private fun CssGradient.gradientBrush(rect: Rect): ShaderBrush? {
    if (rect.isEmpty) return null
    return when (this) {
        is CssLinearGradient -> ShaderBrush(linearShader(this, rect) ?: return null)
        is CssRadialGradient -> radialBrush(rect)
        is CssConicGradient -> conicBrush(rect)
    }
}

private fun CssGradient.paintStops(extent: Float): List<CssGradientStop> =
    (stops as? InterpolatedStops)?.sample(extent) ?: stops

private fun CssConicGradient.conicBrush(rect: Rect): ShaderBrush? {
    if (stops.size < 2) return null
    val origin = rect.topLeft + Offset(center.x.resolve(rect.width), center.y.resolve(rect.height))
    val shader = if (stops !is InterpolatedStops && stops.all { it.position == null }) {
        SweepGradientShader(origin, stops.map { Color(it.color.toInt()) })
    } else {
        val resolved = conicStops()
        SweepGradientShader(origin, resolved.colors, resolved.positions)
    }
    // 画刷从三点开始，CSS 从十二点开始。旋转只作用于画刷坐标。
    // 像素中心恰落在斜向接缝时取顺时针一侧，抵消矩阵平移和旋转的舍入差。
    // 一圈的 8 个浮点间距，在半径 2048px 处小于 0.01px。
    val rotation = angleDegrees % 360f - 90f
    val angle = if (rotation % 90f == 0f) rotation else rotation - 1f / 4096f
    if (angle == 0f) return ShaderBrush(shader)
    val matrix = Matrix().apply {
        translate(origin.x, origin.y)
        rotateZ(angle)
        translate(-origin.x, -origin.y)
    }
    return ShaderBrush(shader).apply { transform = matrix }
}

/** 扫描画刷仅覆盖一圈。把色带裁到可见区间，跨越接缝的部分在截点插值。 */
private fun CssConicGradient.conicStops(): GradientStops {
    val stops = paintStops(1f)
    val distances = stops.stopDistances(1f)
    val first = distances.first()
    val period = distances.last() - first
    if (repeating && period == 0f) return solidStops(Color(stops.last().color.toInt()))
    val start = if (repeating) -positiveModulo(-first, period) else first
    val count = if (repeating) ceil((1f - start) / period).toInt() else 1
    // 避免极短周期引发无界展开。超过预算时以一周期的加权色代替。
    if (count > 1 && count > DEFAULT_BACKGROUND_TILE_LIMIT / stops.size) {
        return solidStops(averageColor(stops, distances))
    }
    val colors = ArrayList<Color>(stops.size)
    val positions = ArrayList<Float>(stops.size)
    for (cycle in 0 until count) {
        appendCycle(stops, distances, start + cycle * period) { position, color ->
            positions.add(position)
            colors.add(color)
        }
    }
    if (colors.isEmpty()) return solidStops(Color((if (first > 1f) stops.first() else stops.last()).color.toInt()))
    if (colors.size == 1) return solidStops(colors.first())
    return GradientStops(0f, 1f, colors, positions)
}

private inline fun CssConicGradient.appendCycle(
    stops: List<CssGradientStop>, distances: FloatArray, shift: Float, append: (Float, Color) -> Unit,
) {
    val first = distances.first()
    var previous = shift
    var left = Color(stops.first().color.toInt())
    for (i in stops.indices) {
        val position = if (repeating) shift + (distances[i] - first) else distances[i]
        val color = Color(stops[i].color.toInt())
        if (previous < 0f && position > 0f) append(0f, mixStops(left, color, -previous / (position - previous)))
        if (position > 1f) {
            if (previous < 1f) append(1f, mixStops(left, color, (1f - previous) / (position - previous)))
            break
        }
        if (position >= 0f) append(position, color)
        previous = position
        left = color
    }
}

private fun solidStops(color: Color) = GradientStops(0f, 1f, listOf(color, color))

/** 字形与背景共用渐变方向、色标位置和重复周期。画刷只作用于文字前景。 */
internal data class ReaderTextGradient(
    val gradient: CssGradient,
    val scope: CssGradientScope?,
    val bounds: Rect? = null,
) : ShaderBrush() {
    override fun createShader(size: Size): Shader {
        val area = bounds ?: Rect(Offset.Zero, size)
        if (gradient is CssLinearGradient) {
            linearShader(gradient, area)?.let { return it }
        } else gradient.gradientBrush(area)?.let { brush ->
            // 文字布局直接请求着色器，需先应用椭圆缩放或圆锥旋转。
            if (brush.transform == null) return brush.createShader(area.size)
            val paint = Paint()
            brush.applyTo(area.size, paint, 1f)
            return checkNotNull(paint.shader)
        }
        val color = Color(gradient.stops.first().color.toInt())
        return LinearGradientShader(Offset.Zero, Offset(1f, 0f), listOf(color, color))
    }
}

private fun gradientDirection(degrees: Float): Offset = when (val angle = positiveModulo(degrees, 360f)) {
    0f -> Offset(0f, -1f)
    90f -> Offset(1f, 0f)
    180f -> Offset(0f, 1f)
    270f -> Offset(-1f, 0f)
    else -> {
        val radians = angle * kotlin.math.PI.toFloat() / 180f
        Offset(sin(radians), -cos(radians))
    }
}

private fun linearShader(gradient: CssLinearGradient, rect: Rect): Shader? {
    val direction = if (gradient.toCorner) {
        // 渐变线垂直于相邻两角的连线，两个分量分别由高度和宽度决定。
        val x = if (gradient.angleDegrees < 180f) rect.height else -rect.height
        val y = if (gradient.angleDegrees in 90f..270f) rect.width else -rect.width
        val vector = Offset(x, y)
        vector / vector.getDistance()
    } else gradientDirection(gradient.angleDegrees)
    val length = abs(direction.x) * rect.width + abs(direction.y) * rect.height
    val resolved = gradient.resolveStops(length) ?: return null
    val origin = rect.center - direction * (length / 2f)
    return LinearGradientShader(
        origin + direction * resolved.start, origin + direction * resolved.end, resolved.colors, resolved.positions,
        if (gradient.repeating) TileMode.Repeated else TileMode.Clamp,
    )
}

private fun CssRadialGradient.radialBrush(rect: Rect): ShaderBrush? {
    val cx = rect.left + centerX.resolve(rect.width)
    val cy = rect.top + centerY.resolve(rect.height)
    val center = Offset(cx, cy)
    val radii = radii(rect, center)
    if (radii.isEmpty()) {
        val color = degenerateColor()
        return ShaderBrush(LinearGradientShader(Offset.Zero, Offset(1f, 0f), listOf(color, color)))
    }
    val resolved = resolveStops(radii.width) ?: return null
    val shader = RadialGradientShader(
        center, resolved.end, resolved.colors, resolved.positions,
        if (repeating) TileMode.Repeated else TileMode.Clamp,
    )
    if (radii.width == radii.height) return ShaderBrush(shader)
    val matrix = Matrix().apply {
        translate(0f, cy)
        scale(1f, radii.height / radii.width)
        translate(0f, -cy)
    }
    return ShaderBrush(shader).apply { transform = matrix }
}

/** 百分比半径分别以渐变盒宽高为准，色标距离始终沿水平半径计算。 */
private fun CssRadialGradient.radii(rect: Rect, center: Offset): Size {
    val dimensions = size
    if (dimensions is CssRadialRadii) {
        return Size(dimensions.x.resolve(rect.width), dimensions.y.resolve(rect.height))
    }
    dimensions as CssRadialSize.Extent
    fun edge(a: Float, b: Float) = if (dimensions.closest) min(abs(a), abs(b)) else max(abs(a), abs(b))
    val dx = edge(center.x - rect.left, rect.right - center.x)
    val dy = edge(center.y - rect.top, rect.bottom - center.y)
    if (shape == CssRadialShape.Circle) {
        val radius = if (dimensions.corner) sqrt(dx * dx + dy * dy) else edge(dx, dy)
        return Size(radius, radius)
    }
    // 角点椭圆与对应的边缘椭圆相似，同时放大两轴使角点落在椭圆上。
    return if (dimensions.corner) Size(dx * sqrt(2f), dy * sqrt(2f)) else Size(dx, dy)
}

/** 零半径按 Chrome 的实测结果绘制。重复渐变用归一化色带宽度分别加权各颜色通道。 */
private fun CssRadialGradient.degenerateColor(): Color {
    val last = Color(stops.last().color.toInt())
    if (!repeating) return last
    val colors = paintStops(0f)
    return averageColor(colors, colors.stopDistances(0f))
}

private fun averageColor(stops: List<CssGradientStop>, positions: FloatArray): Color {
    val period = positions.last() - positions.first()
    if (period <= 0f) return Color(stops.last().color.toInt())
    var red = 0f
    var green = 0f
    var blue = 0f
    var alpha = 0f
    for (i in stops.indices) {
        val weight = (positions[min(i + 1, stops.lastIndex)] - positions[max(i - 1, 0)]) / (2f * period)
        val color = Color(stops[i].color.toInt())
        red += color.red * weight
        green += color.green * weight
        blue += color.blue * weight
        alpha += color.alpha * weight
    }
    return Color(red, green, blue, alpha)
}

private class GradientStops(
    val start: Float, val end: Float, val colors: List<Color>, val positions: List<Float>? = null,
)

/** 线性渐变可移动画刷起点。径向渐变固定从圆心开始，需要将色带切回非负半径。 */
private fun CssGradient.resolveStops(extent: Float): GradientStops? {
    if (stops.size < 2 || extent <= 0f) return null
    val stops = paintStops(extent)
    if (stops.all { it.position == null && it.positionPx == null }) {
        return GradientStops(0f, extent, stops.map { Color(it.color.toInt()) })
    }
    val distances = stops.stopDistances(extent)
    val first = distances.first()
    val last = distances.last()
    val period = last - first
    val solid = if (repeating) period == 0f else this is CssRadialGradient && last <= 0f
    if (solid) {
        // Chrome 在重复周期为零时使用末色。
        val color = Color(stops.last().color.toInt())
        return GradientStops(0f, extent, listOf(color, color))
    }
    if (this is CssRadialGradient) centeredStops(stops, distances, extent, period)?.let { return it }
    val from = if (repeating) first else min(0f, first)
    val length = if (repeating) period else max(extent, last) - from
    val start = if (repeating) first % period else from
    for (index in distances.indices) distances[index] = (distances[index] - from) / length
    return GradientStops(start, start + length, stops.map { Color(it.color.toInt()) }, distances.asList())
}

private fun CssRadialGradient.centeredStops(stops: List<CssGradientStop>, distances: FloatArray, extent: Float, period: Float): GradientStops? {
    val first = distances.first()
    if (!repeating) return if (first >= 0f) null else radialStops(stops, distances, 0f, max(extent, distances.last()))
    val cut = positiveModulo(-first, period)
    if (cut == 0f) return null
    for (i in distances.indices) distances[i] -= first
    return radialStops(stops, distances, cut, period)
}

/** 从圆心对应的色标位置开始，重复时在末色之后接上前半段，保留交界处的突变。 */
private fun CssRadialGradient.radialStops(stops: List<CssGradientStop>, distances: FloatArray, cut: Float, radius: Float): GradientStops {
    val split = distances.indexOfFirst { it >= cut }
    val colors = ArrayList<Color>(stops.size + 2)
    val positions = ArrayList<Float>(stops.size + 2)
    fun append(position: Float, color: Color) {
        colors.add(color)
        positions.add(position.coerceIn(0f, 1f))
    }
    val seam = if (distances[split] == cut) Color(stops[split].color.toInt()) else {
        val previous = distances[split - 1]
        val t = (cut - previous) / (distances[split] - previous)
        mixStops(Color(stops[split - 1].color.toInt()), Color(stops[split].color.toInt()), t)
    }
    if (distances[split] != cut) append(0f, seam)
    for (i in split..stops.lastIndex) append((distances[i] - cut) / radius, Color(stops[i].color.toInt()))
    if (repeating) {
        for (i in 0 until split) append(1f + (distances[i] - cut) / radius, Color(stops[i].color.toInt()))
        append(1f, seam)
    }
    return GradientStops(0f, radius, colors, positions)
}

/** 渐变在边缘截断时，按预乘透明度的 sRGB 插值补上截点颜色。 */
private fun mixStops(left: Color, right: Color, t: Float): Color {
    val a = left.alpha * (1f - t)
    val b = right.alpha * t
    val alpha = a + b
    if (alpha == 0f) return Color.Transparent
    return Color(
        (left.red * a + right.red * b) / alpha,
        (left.green * a + right.green * b) / alpha,
        (left.blue * a + right.blue * b) / alpha,
        alpha,
    )
}
