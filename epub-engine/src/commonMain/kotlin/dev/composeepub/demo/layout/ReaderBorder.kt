package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import dev.composeepub.demo.css.CssBorderSide
import dev.composeepub.demo.css.CssBorderImage
import dev.composeepub.demo.css.CssBorderImageRepeat
import dev.composeepub.demo.css.CssBorderStyle
import dev.composeepub.demo.css.CssBorders
import kotlin.math.ceil
import kotlin.math.pow
import kotlin.math.roundToInt

/** 保留真实首末身份；clone 的续页上下边与分页占位共用同一矩形。 */
internal data class ReaderBorder(
    val sides: CssBorders,
    val rect: Rect,
    val starts: Boolean,
    val ends: Boolean,
    val clone: Boolean = false,
    val borderImage: ReaderBorderImage? = null,
    val paintGroupId: Int? = null,
    val paintOrder: Int = 0,
    /** 正式滚动的自然装饰片；分页绘制仍使用 [rect]。 */
    val scrollRect: Rect? = null,
    val tableCell: Boolean = false,
    /** 表格片的下沿，保留抗锯齿裁剪与边框覆盖的合成。 */
    val clipBottom: Float? = null,
    /** 浮动盒自身装饰的切片范围，不限制越出声明高度的子内容。 */
    val decorationClip: Rect? = null,
    val bleed: dev.composeepub.demo.css.CssBleed = noBleed,
    val marginEdges: dev.composeepub.demo.css.CssBleed = noBleed,
    val roundedBox: ReaderBackgroundBox? = null,
    /** 行内底边所属文字行的绘制序；前景阶段按它插在本行文字之前。 */
    val inlineOrder: Int? = null,
)

/** 已解析的边图规格与可选位图；图片缺失时仍抑制普通边框绘制。 */
internal data class ReaderBorderImage(val spec: CssBorderImage, val bitmap: ImageBitmap?)

internal fun DrawScope.drawReaderBorder(border: ReaderBorder, inkBlend: BlendMode) {
    val clip = border.decorationClip
    if (clip == null) drawReaderSliceBorder(border, inkBlend)
    else clipRect(clip.left, clip.top, clip.right, clip.bottom) { drawReaderSliceBorder(border, inkBlend) }
}

private fun DrawScope.drawReaderSliceBorder(border: ReaderBorder, inkBlend: BlendMode) {
    // 分片裁剪覆盖整个表格，内部单元格也沿用同一抗锯齿路径。
    val bottom = border.clipBottom
    if (bottom == null || (!border.tableCell && border.rect.bottom < bottom)) drawReaderBorderContent(border, inkBlend)
    else clipRect(bottom = bottom) { drawReaderBorderContent(border, inkBlend) }
}

private fun DrawScope.drawReaderBorderContent(border: ReaderBorder, inkBlend: BlendMode) {
    val box = border.rect
    if (box.width <= 0f || box.height <= 0f) return
    val borderImage = border.borderImage
    if (borderImage != null) {
        // 冻结引擎：边图只画完整块或 clone 续框；slice 跨页不画，也不回退普通边框。
        val complete = border.clone || border.starts && border.ends
        if (complete) borderImage.bitmap?.let { drawReaderBorderImage(borderImage.spec, it, box, border.sides) }
        return
    }
    val sides = border.sides
    val widths = listOf(
        if (border.starts || border.clone) sides.top.effectiveWidth else 0f, sides.right.effectiveWidth,
        if (border.ends || border.clone) sides.bottom.effectiveWidth else 0f, sides.left.effectiveWidth,
    )
    if (border.tableCell) return drawCellBorder(box, sides, widths, inkBlend)
    if (border.roundedBox != null && drawRoundedBorder(border, border.roundedBox, inkBlend)) return
    if (drawUniformSolidBorder(border, inkBlend)) return
    val outer = listOf(box.topLeft, box.topRight, box.bottomRight, box.bottomLeft)
    val inner = listOf(
        Offset(box.left + widths[3], box.top + widths[0]), Offset(box.right - widths[1], box.top + widths[0]),
        Offset(box.right - widths[1], box.bottom - widths[2]), Offset(box.left + widths[3], box.bottom - widths[2]),
    )
    listOf(sides.top, sides.right, sides.bottom, sides.left).forEachIndexed { index, side ->
        if (widths[index] <= 0f) return@forEachIndexed
        clipPath(borderSideClip(outer, inner, index)) { drawBorderSide(side, box, index) }
    }
}

private fun borderSideClip(outer: List<Offset>, inner: List<Offset>, index: Int) = Path().apply {
    val next = (index + 1) % 4
    moveTo(outer[index].x, outer[index].y)
    lineTo(outer[next].x, outer[next].y)
    lineTo(inner[next].x, inner[next].y)
    lineTo(inner[index].x, inner[index].y)
    close()
}

/** 按外框解算百分比半径，内圈同步收缩。续页接缝向外延伸后裁掉横边。 */
private fun DrawScope.drawRoundedBorder(border: ReaderBorder, box: ReaderBackgroundBox, blend: BlendMode): Boolean {
    val sides = border.sides
    val side = sides.left
    val width = side.effectiveWidth
    val start = border.starts || border.clone
    val end = border.ends || border.clone
    val shape = box.slice(start, end)
    val rect = border.rect
    if (side != sides.right || side != sides.top || side != sides.bottom) {
        return drawRoundedSides(shape, rect, blend)
    }
    if (width <= 0f) return false
    val outer = rect.copy(top = if (start) rect.top else rect.top - width, bottom = if (end) rect.bottom else rect.bottom + width)
    val color = Color((side.color ?: 0xFF000000u).toInt())
    if (side.style == CssBorderStyle.Dashed || side.style == CssBorderStyle.Dotted) {
        val center = outer.deflate(width / 2f)
        if (center.isEmpty) return false
        val inset = shape.innerShape(outer, center)
        clipRect(rect.left, rect.top, rect.right, rect.bottom) {
            drawPatternBorder(inset, center, side, blend)
        }
        return true
    }
    if (side.style != CssBorderStyle.Solid && side.style != CssBorderStyle.Double) return false
    fun ring(inset: Float, stripe: Float) {
        val bounds = outer.deflate(inset)
        if (bounds.isEmpty) return
        val path = shape.shape(bounds, -inset)
        path.fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
        val inner = bounds.deflate(stripe)
        if (!inner.isEmpty) path.addPath(shape.shape(inner, -inset - stripe))
        drawPath(path, color, blendMode = blend)
    }
    clipRect(rect.left, rect.top, rect.right, rect.bottom) {
        if (side.style == CssBorderStyle.Double) {
            ring(0f, width / 3f)
            ring(width * 2f / 3f, width / 3f)
        } else ring(0f, width)
    }
    return true
}

/** 闭合框从左上圆角的上切点顺时针起笔，续页沿用裁掉横边的原轮廓。 */
private fun ReaderBackgroundBox.patternPath(center: Rect): Path {
    val clip = radius?.takeIf { it.insetRadiiX.isNotEmpty() }
    if (!starts || !ends || clip == null) return shape(center)
    val rect = clip.insetRoundRect(center, center)
    val path = Path()
    fun turn(corner: Offset, r: CornerRadius, angle: Float) {
        if (r.x <= 0f || r.y <= 0f) return path.lineTo(corner.x, corner.y)
        val x = if (corner.x == center.left) center.left else center.right - r.x * 2f
        val y = if (corner.y == center.top) center.top else center.bottom - r.y * 2f
        path.arcTo(Rect(x, y, x + r.x * 2f, y + r.y * 2f), angle, 90f, false)
    }
    path.moveTo(center.left + rect.topLeftCornerRadius.x, center.top)
    turn(center.topRight, rect.topRightCornerRadius, -90f)
    turn(center.bottomRight, rect.bottomRightCornerRadius, 0f)
    turn(center.bottomLeft, rect.bottomLeftCornerRadius, 90f)
    turn(center.topLeft, rect.topLeftCornerRadius, 180f)
    path.close()
    return path
}

private fun DrawScope.drawPatternBorder(box: ReaderBackgroundBox, center: Rect, side: CssBorderSide, blend: BlendMode) {
    val path = box.patternPath(center)
    val width = side.effectiveWidth
    val color = Color((side.color ?: 0xFF000000u).toInt())
    val closed = box.starts && box.ends
    if (side.style == CssBorderStyle.Dotted) {
        return drawRoundDots(path, width, color, blend, path.closedPeriod(width * 2f, nearest = closed))
    }
    val intervals = side.dashIntervals(if (closed) density else 1f)
    if (closed) {
        val period = path.closedPeriod(intervals[0] + intervals[1])
        if (period > intervals[0]) intervals[1] = period - intervals[0]
    }
    drawPath(path, color, style = Stroke(width, pathEffect = PathEffect.dashPathEffect(intervals)), blendMode = blend)
}

/** 按每条边的实际宽度扣除内圈，缺边处内外轮廓重合，不补画接缝。 */
private fun DrawScope.drawRoundedSides(box: ReaderBackgroundBox, rect: Rect, blend: BlendMode): Boolean {
    val sides = box.border
    val visible = listOf(sides.top, sides.right, sides.bottom, sides.left).filter { it.effectiveWidth > 0f }
    val first = visible.firstOrNull() ?: return false
    val ink = first.color ?: return false
    when (first.style) {
        CssBorderStyle.Dashed -> if (visible.any { it != first }) return false
        CssBorderStyle.Solid, CssBorderStyle.Double -> if (visible.any { it.style != first.style }) return false
        else -> return false
    }
    val dashed = first.style == CssBorderStyle.Dashed
    val outer = rect.copy(
        top = if (box.starts) rect.top else rect.top - sides.top.effectiveWidth,
        bottom = if (box.ends) rect.bottom else rect.bottom + sides.bottom.effectiveWidth,
    )
    val contour = box.shape(outer)
    val path = if (dashed) Path().apply { addPath(contour) } else contour
    path.fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
    val inner = box.paddingBox(outer)
    val inset = box.innerShape(outer, inner)
    if (!inner.isEmpty) path.addPath(inset.shape(inner))
    if (first.style == CssBorderStyle.Double) {
        for (fraction in listOf(1f / 3f, 2f / 3f)) {
            val stripe = lerp(outer, inner, fraction)
            if (!stripe.isEmpty) path.addPath(box.innerShape(outer, stripe).shape(stripe))
        }
    }
    clipRect(rect.left, rect.top, rect.right, rect.bottom) {
        if (dashed) {
            // 沿外轮廓连续排布虚线，仅保留落在边框环内的半幅描边。
            val stroke = Stroke(2f * first.effectiveWidth, pathEffect = PathEffect.dashPathEffect(first.dashIntervals()))
            clipPath(path) { drawPath(contour, Color(ink.toInt()), style = stroke, blendMode = blend) }
        } else if (visible.all { it.color == ink }) drawPath(path, Color(ink.toInt()), blendMode = blend)
        else drawBorderColors(inset, outer, inner, path, blend)
    }
    return true
}

/** 颜色分界按相邻边宽的比例向内延伸，直到进入圆角内沿，避免直角裁片切断弧线。 */
private fun DrawScope.drawBorderColors(box: ReaderBackgroundBox, outer: Rect, inner: Rect, ring: Path, blend: BlendMode) {
    val sides = listOf(box.border.top, box.border.right, box.border.bottom, box.border.left)
    val corners = listOf(outer.topLeft, outer.topRight, outer.bottomRight, outer.bottomLeft)
    val targets = listOf(inner.topLeft, inner.topRight, inner.bottomRight, inner.bottomLeft)
    val radius = box.radius?.takeIf { it.insetRadiiX.isNotEmpty() }
    val joins = targets.mapIndexed { i, target ->
        if (inner.isEmpty) return@mapIndexed outer.center
        val vector = target - corners[i]
        if (radius == null || vector == Offset.Zero) return@mapIndexed target
        val rx = radius.insetRadiiX[i].value
        val ry = radius.insetRadiiY[i].value
        val x = if (vector.x == 0f) Float.POSITIVE_INFINITY else rx / kotlin.math.abs(vector.x)
        val y = if (vector.y == 0f) Float.POSITIVE_INFINITY else ry / kotlin.math.abs(vector.y)
        target + vector * minOf(x, y)
    }
    sides.forEachIndexed { i, side ->
        if (side.effectiveWidth <= 0f) return@forEachIndexed
        val color = side.color ?: return@forEachIndexed
        clipPath(borderSideClip(corners, joins, i)) { drawPath(ring, Color(color.toInt()), blendMode = blend) }
    }
}

// 冻结 Flutter 的完整等边实线框一次描边，四角与外沿只计算一次覆盖率。
private fun DrawScope.drawUniformSolidBorder(border: ReaderBorder, inkBlend: BlendMode): Boolean {
    val sides = border.sides
    val side = sides.top
    if (!(border.starts && border.ends || border.clone) ||
        side != sides.right || side != sides.bottom || side != sides.left ||
        side.style != CssBorderStyle.Solid || side.effectiveWidth <= 0f
    ) return false
    val strokeBox = border.rect.deflate(side.effectiveWidth / 2f)
    val color = Color((side.color ?: 0xFF000000u).toInt())
    if (!drawReaderSolidRect(strokeBox, color, inkBlend, side.effectiveWidth)) {
        drawRect(color, strokeBox.topLeft, strokeBox.size, style = Stroke(side.effectiveWidth), blendMode = inkBlend)
    }
    return true
}

/** 单元格的四条边独立覆盖角点，不再用斜角路径对小数边缘做第二次抗锯齿。 */
private fun DrawScope.drawCellBorder(box: Rect, sides: CssBorders, widths: List<Float>, inkBlend: BlendMode) {
    fun side(index: Int, side: CssBorderSide, start: Offset, end: Offset) {
        val width = widths[index]
        if (width <= 0f) return
        if (side.style == CssBorderStyle.Solid) {
            val color = Color((side.color ?: 0xFF000000u).toInt())
            // 仅不透明纸面可替换合成模式。预览与透明分组保留原生线段。
            if (inkBlend == BlendMode.SrcAtop && drawReaderSolidLine(start, end, color, width)) return
            drawLine(color, start, end, width, blendMode = inkBlend)
        } else drawBorderSide(side, box, index)
    }
    val top = box.top + widths[0] / 2f
    val bottom = box.bottom - widths[2] / 2f
    val left = box.left + widths[3] / 2f
    val right = box.right - widths[1] / 2f
    side(0, sides.top, Offset(box.left, top), Offset(box.right, top))
    side(2, sides.bottom, Offset(box.left, bottom), Offset(box.right, bottom))
    side(3, sides.left, Offset(left, box.top), Offset(left, box.bottom))
    side(1, sides.right, Offset(right, box.top), Offset(right, box.bottom))
}

/** 画 `border-image` 九宫格：四角拉伸，四边 repeat/round/space 或 stretch，fill 补中心。 */
private fun DrawScope.drawReaderBorderImage(
    spec: CssBorderImage,
    bitmap: ImageBitmap,
    box: Rect,
    sides: CssBorders,
) {
    val left = sides.left.effectiveWidth
    val top = sides.top.effectiveWidth
    val right = sides.right.effectiveWidth
    val bottom = sides.bottom.effectiveWidth
    if (left + right + top + bottom <= 0f) return
    val imageWidth = bitmap.width.toFloat()
    val imageHeight = bitmap.height.toFloat()
    if (imageWidth <= 0f || imageHeight <= 0f) return
    fun slice(value: Float, extent: Float) = if (spec.slicePercent) value * extent else value
    val sliceLeft = slice(spec.sliceLeft, imageWidth).coerceIn(0f, imageWidth)
    val sliceRight = slice(spec.sliceRight, imageWidth).coerceIn(0f, imageWidth)
    val sliceTop = slice(spec.sliceTop, imageHeight).coerceIn(0f, imageHeight)
    val sliceBottom = slice(spec.sliceBottom, imageHeight).coerceIn(0f, imageHeight)

    // 四角：源图四角 → 边框四角。
    drawImagePart(
        bitmap,
        Rect(0f, 0f, sliceLeft, sliceTop),
        Rect(box.left, box.top, box.left + left, box.top + top),
    )
    drawImagePart(
        bitmap,
        Rect(imageWidth - sliceRight, 0f, imageWidth, sliceTop),
        Rect(box.right - right, box.top, box.right, box.top + top),
    )
    drawImagePart(
        bitmap,
        Rect(0f, imageHeight - sliceBottom, sliceLeft, imageHeight),
        Rect(box.left, box.bottom - bottom, box.left + left, box.bottom),
    )
    drawImagePart(
        bitmap,
        Rect(imageWidth - sliceRight, imageHeight - sliceBottom, imageWidth, imageHeight),
        Rect(box.right - right, box.bottom - bottom, box.right, box.bottom),
    )

    val centerWidth = (imageWidth - sliceLeft - sliceRight).coerceAtLeast(0f)
    val centerHeight = (imageHeight - sliceTop - sliceBottom).coerceAtLeast(0f)
    val topSrc = Rect(sliceLeft, 0f, sliceLeft + centerWidth, sliceTop)
    val bottomSrc = Rect(sliceLeft, imageHeight - sliceBottom, sliceLeft + centerWidth, imageHeight)
    val leftSrc = Rect(0f, sliceTop, sliceLeft, sliceTop + centerHeight)
    val rightSrc = Rect(imageWidth - sliceRight, sliceTop, imageWidth, sliceTop + centerHeight)

    drawBorderImageEdge(
        bitmap, topSrc,
        Rect(box.left + left, box.top, box.right - right, box.top + top),
        spec.repeat, horizontal = true,
    )
    drawBorderImageEdge(
        bitmap, bottomSrc,
        Rect(box.left + left, box.bottom - bottom, box.right - right, box.bottom),
        spec.repeat, horizontal = true,
    )
    drawBorderImageEdge(
        bitmap, leftSrc,
        Rect(box.left, box.top + top, box.left + left, box.bottom - bottom),
        spec.repeat, horizontal = false,
    )
    drawBorderImageEdge(
        bitmap, rightSrc,
        Rect(box.right - right, box.top + top, box.right, box.bottom - bottom),
        spec.repeat, horizontal = false,
    )

    if (spec.fill && centerWidth > 0f && centerHeight > 0f) {
        val dst = Rect(
            box.left + left,
            box.top + top,
            box.right - right,
            box.bottom - bottom,
        )
        val naturalWidth = if (left > 0f && sliceLeft > 0f) centerWidth * left / sliceLeft else centerWidth
        val naturalHeight = if (top > 0f && sliceTop > 0f) centerHeight * top / sliceTop else centerHeight
        drawBorderImageFill(
            bitmap, Rect(sliceLeft, sliceTop, sliceLeft + centerWidth, sliceTop + centerHeight),
            dst, spec.repeat, naturalWidth, naturalHeight,
        )
    }
}

private fun DrawScope.drawBorderImageEdge(
    bitmap: ImageBitmap,
    src: Rect,
    dst: Rect,
    repeat: CssBorderImageRepeat,
    horizontal: Boolean,
) {
    if (src.width <= 0f || src.height <= 0f || dst.width <= 0f || dst.height <= 0f) return
    if (repeat == CssBorderImageRepeat.Stretch) {
        drawImagePart(bitmap, src, dst)
        return
    }
    val natural = if (horizontal) src.width * dst.height / src.height else src.height * dst.width / src.width
    val target = if (horizontal) dst.width else dst.height
    if (natural <= 0f || target <= 0f) return
    val count = if (repeat == CssBorderImageRepeat.Round) {
        maxOf(1, (target / natural).roundToInt())
    } else {
        maxOf(1, ceil(target / natural).toInt())
    }
    val piece = target / count
    clipRect(dst.left, dst.top, dst.right, dst.bottom) {
        for (index in 0 until count) {
            val part = if (horizontal) {
                Rect(dst.left + piece * index, dst.top, dst.left + piece * (index + 1), dst.bottom)
            } else {
                Rect(dst.left, dst.top + piece * index, dst.right, dst.top + piece * (index + 1))
            }
            drawImagePart(bitmap, src, part)
        }
    }
}

private fun DrawScope.drawBorderImageFill(
    bitmap: ImageBitmap,
    src: Rect,
    dst: Rect,
    repeat: CssBorderImageRepeat,
    naturalWidth: Float,
    naturalHeight: Float,
) {
    if (src.width <= 0f || src.height <= 0f || dst.width <= 0f || dst.height <= 0f) return
    if (repeat == CssBorderImageRepeat.Stretch) {
        drawImagePart(bitmap, src, dst)
        return
    }
    val countX = if (repeat == CssBorderImageRepeat.Round) {
        maxOf(1, (dst.width / naturalWidth).roundToInt())
    } else {
        maxOf(1, ceil(dst.width / naturalWidth).toInt())
    }
    val countY = if (repeat == CssBorderImageRepeat.Round) {
        maxOf(1, (dst.height / naturalHeight).roundToInt())
    } else {
        maxOf(1, ceil(dst.height / naturalHeight).toInt())
    }
    val pieceWidth = if (repeat == CssBorderImageRepeat.Round) dst.width / countX else naturalWidth
    val pieceHeight = if (repeat == CssBorderImageRepeat.Round) dst.height / countY else naturalHeight
    clipRect(dst.left, dst.top, dst.right, dst.bottom) {
        for (y in 0 until countY) {
            for (x in 0 until countX) {
                drawImagePart(
                    bitmap, src,
                    Rect(
                        dst.left + pieceWidth * x,
                        dst.top + pieceHeight * y,
                        dst.left + pieceWidth * (x + 1),
                        dst.top + pieceHeight * (y + 1),
                    ),
                )
            }
        }
    }
}

private fun DrawScope.drawImagePart(bitmap: ImageBitmap, src: Rect, dst: Rect) {
    if (src.width <= 0f || src.height <= 0f || dst.width <= 0f || dst.height <= 0f) return
    val scaleX = dst.width / src.width
    val scaleY = dst.height / src.height
    clipRect(dst.left, dst.top, dst.right, dst.bottom) {
        withTransform({
            translate(dst.left - src.left * scaleX, dst.top - src.top * scaleY)
            scale(scaleX, scaleY, pivot = Offset.Zero)
        }) {
            drawImage(bitmap, filterQuality = FilterQuality.High)
        }
    }
}

private fun DrawScope.drawBorderSide(side: CssBorderSide, box: Rect, index: Int) {
    val color = Color((side.color ?: 0xFF000000u).toInt())
    val width = side.effectiveWidth
    val horizontal = index % 2 == 0
    val length = if (horizontal) box.width else box.height
    fun stripe(from: Float, thickness: Float, tint: Color = color) {
        val rect = when (index) {
            0 -> Rect(box.left, box.top + from, box.right, box.top + from + thickness)
            1 -> Rect(box.right - from - thickness, box.top, box.right - from, box.bottom)
            2 -> Rect(box.left, box.bottom - from - thickness, box.right, box.bottom - from)
            else -> Rect(box.left + from, box.top, box.left + from + thickness, box.bottom)
        }
        drawRect(tint, rect.topLeft, rect.size)
    }
    when (side.style) {
        CssBorderStyle.None, CssBorderStyle.Hidden -> Unit
        CssBorderStyle.Solid -> stripe(0f, width)
        CssBorderStyle.Double -> {
            stripe(0f, width / 3f)
            stripe(width * 2f / 3f, width / 3f)
        }
        CssBorderStyle.Dashed -> drawDashes(side, box, index, length)
        CssBorderStyle.Dotted -> drawSideDots(box, index, width, color)
        else -> {
            if (width < 2f) stripe(0f, width) else {
                stripe(0f, width / 2f, borderShade(side.style, color, index, true))
                stripe(width / 2f, width / 2f, borderShade(side.style, color, index, false))
            }
        }
    }
}

private fun DrawScope.drawSideDots(box: Rect, side: Int, width: Float, color: Color) {
    val radius = width / 2f
    val length = if (side % 2 == 0) box.width else box.height
    // 保持直边的起点相位。短边仍有一个居中圆点，并按边框盒裁切。
    val first = minOf(radius, length / 2f)
    val path = Path().apply {
        when (side) {
            0 -> {
                moveTo(box.left + first, box.top + radius)
                lineTo(box.right, box.top + radius)
            }
            1 -> {
                moveTo(box.right - radius, box.top + first)
                lineTo(box.right - radius, box.bottom)
            }
            2 -> {
                moveTo(box.left + first, box.bottom - radius)
                lineTo(box.right, box.bottom - radius)
            }
            else -> {
                moveTo(box.left + radius, box.top + first)
                lineTo(box.left + radius, box.bottom)
            }
        }
    }
    clipRect(box.left, box.top, box.right, box.bottom) {
        drawRoundDots(path, width, color, BlendMode.SrcOver)
    }
}

private fun DrawScope.drawDashes(side: CssBorderSide, box: Rect, index: Int, length: Float) {
    val width = side.effectiveWidth
    val dash = width * if (width < 3f) 3f else 2f
    val gap = width * if (width < 3f) 2f else 1f
    val color = Color((side.color ?: 0xFF000000u).toInt())
    var position = 0f
    while (position < length) {
        val end = minOf(position + dash, length)
        val rect = when (index) {
            0 -> Rect(box.left + position, box.top, box.left + end, box.top + width)
            1 -> Rect(box.right - width, box.top + position, box.right, box.top + end)
            2 -> Rect(box.left + position, box.bottom - width, box.left + end, box.bottom)
            else -> Rect(box.left, box.top + position, box.left + width, box.top + end)
        }
        drawRect(color, rect.topLeft, rect.size)
        position = end + gap
    }
}

private fun borderShade(style: CssBorderStyle, color: Color, index: Int, outer: Boolean): Color {
    val topOrLeft = index == 0 || index == 3
    if (style == CssBorderStyle.Inset || style == CssBorderStyle.Outset) {
        val dark = (style == CssBorderStyle.Inset) == topOrLeft
        if (color.luminance() <= 0.014443844f) {
            val lightened = shade(color, false)
            return if (dark) lightened else shade(lightened, false)
        }
        return if (!dark && color.luminance() > 0.83077f) color else shade(color, dark)
    }
    val dark = if (style == CssBorderStyle.Groove) topOrLeft == outer else topOrLeft != outer
    return shade(color, dark)
}

/** 与原绘制器相同的 33% 明暗色阶，保持透明度。 */
private fun shade(color: Color, dark: Boolean): Color {
    val maximum = maxOf(color.red, color.green, color.blue)
    if (dark && maximum == 1f && color.alpha == 1f) return Color(0xFFABABAB)
    if (maximum == 0f) return if (dark) color else Color(0xFF545454).copy(alpha = color.alpha)
    val factor = (maximum + if (dark) -0.33f else 0.33f).coerceIn(0f, 1f) / maximum
    return Color(color.red * factor, color.green * factor, color.blue * factor, color.alpha)
}

private fun Color.luminance(): Float {
    fun linear(value: Float): Float = if (value <= 0.04045f) value / 12.92f else ((value + 0.055f) / 1.055f).pow(2.4f)
    return 0.2126f * linear(red) + 0.7152f * linear(green) + 0.0722f * linear(blue)
}

internal expect fun DrawScope.drawReaderSolidRect(rect: Rect, color: Color, blend: BlendMode, strokeWidth: Float = 0f): Boolean

internal expect fun DrawScope.drawReaderSolidLine(start: Offset, end: Offset, color: Color, width: Float): Boolean
