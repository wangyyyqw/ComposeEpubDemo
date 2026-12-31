package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StampedPathEffectStyle
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import dev.composeepub.demo.css.CssBorderSide
import dev.composeepub.demo.css.CssBorderStyle
import dev.composeepub.demo.css.CssBorders
import dev.composeepub.demo.css.CssBoxShadow
import dev.composeepub.demo.css.CssLength
import kotlin.math.floor
import kotlin.math.round

/** 圆角取自原边框盒，轮廓扩张时直角仍保持直角。 */
internal fun ReaderBackgroundBox.shape(rect: Rect, delta: Float = 0f, outline: Boolean = false): Path {
    val rounded = radius ?: return Path().apply { addRect(rect) }
    if (delta < 0f && !outline) return innerShape(rect.inflate(-delta), rect).shape(rect)
    fun grow(length: CssLength, extent: Float): CssLength {
        val value = length.resolve(extent - delta * 2f)
        if (outline && value == 0f) return CssLength(0f)
        // CSS Backgrounds 3 §6.1.1 要求小圆角按三次曲线扩张，直角不变。
        if (!outline && delta > value && delta > 0f) {
            val ratio = value / delta - 1f
            return CssLength(value + delta * (1f + ratio * ratio * ratio))
        }
        return CssLength((value + delta).coerceAtLeast(0f))
    }
    val adjusted = if (delta == 0f) rounded else rounded.copy(
        insetRadiiX = rounded.insetRadiiX.map { grow(it, rect.width) },
        insetRadiiY = rounded.insetRadiiY.map { grow(it, rect.height) },
    )
    return clipPathFor(adjusted, rect, starts, ends) ?: Path()
}

/** 相邻圆角挤在一起时四角共用最小缩放比例，再扣除各边到内圈的距离。 */
internal fun ReaderBackgroundBox.innerShape(bounds: Rect, area: Rect): ReaderBackgroundBox {
    val rounded = radius?.takeIf { it.insetRadiiX.isNotEmpty() } ?: return this
    val outer = rounded.insetRoundRect(bounds, bounds, starts, ends)
    val corners = listOf(outer.topLeftCornerRadius, outer.topRightCornerRadius,
        outer.bottomRightCornerRadius, outer.bottomLeftCornerRadius)
    val horizontal = maxOf(corners[0].x + corners[1].x, corners[2].x + corners[3].x)
    val vertical = maxOf(corners[0].y + corners[3].y, corners[1].y + corners[2].y)
    val scale = minOf(1f, bounds.width / maxOf(bounds.width, horizontal), bounds.height / maxOf(bounds.height, vertical))
    fun inner(value: Float, width: Float) = CssLength((value * scale - width).coerceAtLeast(0f))
    return copy(radius = rounded.copy(
        insetRadiiX = corners.mapIndexed { i, corner ->
            inner(corner.x, if (i == 0 || i == 3) area.left - bounds.left else bounds.right - area.right)
        },
        insetRadiiY = corners.mapIndexed { i, corner ->
            inner(corner.y, if (i < 2) area.top - bounds.top else bounds.bottom - area.bottom)
        },
    ))
}

/** 同类阴影共用裁剪，逆序绘制使第一层位于最上方。跨页片段不在页缝重复投影。 */
internal fun DrawScope.drawBoxShadows(box: ReaderBackgroundBox, bounds: Rect, inset: Boolean, opaque: Boolean = false) {
    val shadows = box.decoration?.shadows ?: return
    if (bounds.isEmpty) return
    val last = shadows.indexOfLast { it.inset == inset && it.visibleOnBox }
    if (last < 0) return
    val rect = if (inset) box.paddingBox(bounds) else bounds
    if (rect.isEmpty) return
    val shape = if (inset && rect != bounds) box.innerShape(bounds, rect) else box
    val draw: DrawScope.() -> Unit = {
        drawShadowLayer(shape, shadows[last], rect)
        for (i in last - 1 downTo 0) {
            val layer = shadows[i]
            if (layer.inset == inset && layer.visibleOnBox) drawShadowLayer(shape, layer, rect)
        }
    }
    if (box.starts && box.ends) return clipShadowLayers(shape, rect, inset, opaque, draw)
    // 跨页切口只显示两侧投影，阴影源延伸到切口外，避免横向暗线。
    clipRect(top = if (box.starts) -size.height else rect.top, bottom = if (box.ends) size.height * 2 else rect.bottom) {
        clipShadowLayers(shape, rect, inset, opaque, draw)
    }
}

private fun DrawScope.clipShadowLayers(
    box: ReaderBackgroundBox, rect: Rect, inset: Boolean, opaque: Boolean, draw: DrawScope.() -> Unit,
) {
    val op = if (inset) ClipOp.Intersect else ClipOp.Difference
    // 不透明底色会覆盖内侧，外阴影裁剪往内退一像素，避免圆角处重复抗锯齿露出纸色。
    val delta = if (opaque) -1f / density else 0f
    val clip = if (opaque) rect.inflate(delta) else rect
    when {
        clip.isEmpty -> draw()
        box.radius == null -> clipRect(clip.left, clip.top, clip.right, clip.bottom, op, draw)
        else -> clipPath(box.shape(clip, delta), op, draw)
    }
}

private fun DrawScope.drawShadowLayer(box: ReaderBackgroundBox, shadow: CssBoxShadow, rect: Rect) {
    val inset = shadow.inset
    val delta = if (inset) -shadow.spread else shadow.spread
    val reach = shadow.blur * 2f + kotlin.math.abs(shadow.y) + kotlin.math.abs(delta) + 1f
    val source = rect.copy(top = if (box.starts) rect.top else rect.top - reach,
        bottom = if (box.ends) rect.bottom else rect.bottom + reach)
    val shifted = source.inflate(delta).translate(Offset(shadow.x, shadow.y))
    if (!inset && shifted.isEmpty) return
    val color = Color(shadow.color.toInt())
    if (!inset && box.radius == null && shadow.blur == 0f) {
        drawRect(color, shifted.topLeft, shifted.size)
        return
    }
    val bounds = (if (inset) rect else shifted).inflate(2f * shadow.blur + 2f)
    val path = if (!inset) box.shape(shifted, delta) else Path().apply {
        fillType = PathFillType.EvenOdd
        addRect(bounds)
        if (!shifted.isEmpty) {
            if (box.radius == null) addRect(shifted) else addPath(box.shape(shifted, delta))
        }
    }
    if (shadow.blur == 0f) {
        drawPath(path, color)
        return
    }
    // Android 会建立离屏位图，作者的超大偏移和扩张不能直接决定分配尺寸。
    val area = bounds.intersect(Rect(Offset.Zero, size).inflate(shadow.blur.coerceAtMost(100f)))
    if (!area.isEmpty) drawBlurFilterLayer(this, area, shadow.blur / 2f) { drawPath(path, color) }
}

internal fun DrawScope.drawBoxOutline(background: ReaderBackground, prepared: Boolean = true) {
    val clip = background.decorationClip
    if (clip == null) drawOutlineStroke(background, prepared)
    else clipRect(clip.left, clip.top, clip.right, clip.bottom) { drawOutlineStroke(background, prepared) }
}

internal fun CssBorderSide.dashIntervals(density: Float = 1f): FloatArray = dashIntervals(effectiveWidth, density)

internal fun dashIntervals(width: Float, density: Float): FloatArray =
    if (width * density < 3f) floatArrayOf(width * 3f, width * 2f) else floatArrayOf(width * 2f, width)

/** 闭合边框均分最接近的整周期，轮廓与跨页片段保留原有整周期数。 */
internal fun Path.closedPeriod(period: Float, nearest: Boolean = true): Float {
    val length = PathMeasure().apply { setPath(this@closedPeriod, false) }.length
    if (length <= 0f || !length.isFinite()) return period
    val count = length.toDouble() / period
    val cycles = if (nearest) round(count) else floor(count)
    return (length / cycles.coerceAtLeast(1.0)).toFloat()
}

internal fun DrawScope.drawRoundDots(path: Path, width: Float, color: Color, blend: BlendMode, advance: Float = width * 2f) {
    if (advance <= 0f || !advance.isFinite()) return
    val radius = width / 2f
    val dot = Path().apply { addOval(Rect(-radius, -radius, radius, radius)) }
    val effect = PathEffect.stampedPathEffect(dot, advance, 0f, StampedPathEffectStyle.Translate)
    drawPath(path, color, style = Stroke(width, pathEffect = effect), blendMode = blend)
}

private fun DrawScope.drawOutlineStroke(background: ReaderBackground, prepared: Boolean) {
    val source = background.backgroundBox ?: return
    val decoration = source.decoration ?: return
    // 每页的轮廓独立闭合，切口只影响背景、边框和阴影。
    val box = if (source.starts && source.ends) source else source.copy(starts = true, ends = true)
    val line = decoration.outline
    val width = line.effectiveWidth
    val delta = decoration.offset + width / 2f
    val rect = background.paintRect(density, prepared).inflate(delta)
    if (width <= 0f || rect.isEmpty) return
    val color = Color(checkNotNull(line.color).toInt())
    if (line.style == CssBorderStyle.Double) {
        val stripe = width / 3f
        for (shift in listOf(-stripe, stripe)) {
            val center = rect.inflate(shift)
            if (!center.isEmpty) drawPath(box.shape(center, delta + shift, outline = true), color, style = Stroke(stripe))
        }
        return
    }
    if (line.style == CssBorderStyle.Dotted) {
        val path = box.shape(rect, delta, outline = true)
        return drawRoundDots(path, width, color, BlendMode.SrcOver, path.closedPeriod(width * 2f, nearest = false))
    }
    val dash = when (line.style) {
        CssBorderStyle.Solid -> null
        CssBorderStyle.Dashed -> line.dashIntervals()
        else -> {
            val border = ReaderBorder(CssBorders(line, line, line, line), rect.inflate(width / 2f), true, true)
            return drawReaderBorder(border, BlendMode.SrcOver)
        }
    }
    val stroke = Stroke(width, pathEffect = dash?.let { PathEffect.dashPathEffect(it) })
    drawPath(box.shape(rect, delta, outline = true), color, style = stroke)
}
