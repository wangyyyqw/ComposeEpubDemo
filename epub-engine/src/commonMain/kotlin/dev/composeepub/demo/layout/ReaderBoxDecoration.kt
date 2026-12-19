package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import dev.composeepub.demo.css.CssBorderStyle
import dev.composeepub.demo.css.CssBorders
import dev.composeepub.demo.css.CssBoxShadow
import dev.composeepub.demo.css.CssLength

/** 圆角取自原边框盒，轮廓扩张时直角仍保持直角。 */
internal fun ReaderBackgroundBox.shape(rect: Rect, delta: Float = 0f, outline: Boolean = false): Path {
    val rounded = radius ?: return Path().apply { addRect(rect) }
    fun grow(length: CssLength, extent: Float): CssLength {
        val value = length.resolve(extent - delta * 2f)
        return CssLength(if (outline && value == 0f) 0f else (value + delta).coerceAtLeast(0f))
    }
    val adjusted = if (delta == 0f) rounded else rounded.copy(
        insetRadiiX = rounded.insetRadiiX.map { grow(it, rect.width) },
        insetRadiiY = rounded.insetRadiiY.map { grow(it, rect.height) },
    )
    return clipPathFor(adjusted, rect, starts, ends) ?: Path()
}

/** 外阴影挖掉原边框盒，内阴影只进入内边距盒。跨页片段不在页缝重复投影。 */
internal fun DrawScope.drawBoxShadow(background: ReaderBackground, shadow: CssBoxShadow, boundsRect: Rect) {
    val box = background.backgroundBox ?: return
    if (!box.starts || !box.ends || boundsRect.isEmpty) return
    val inset = shadow.inset
    val rect = if (inset) box.paddingBox(boundsRect) else boundsRect
    if (rect.isEmpty) return
    val delta = if (inset) -shadow.spread else shadow.spread
    val shifted = rect.inflate(delta).translate(Offset(shadow.x, shadow.y))
    if (!inset && shifted.isEmpty) return
    val bounds = (if (inset) rect else shifted).inflate(2f * shadow.blur + 2f)
    val path = if (!inset) box.shape(shifted, delta) else Path().apply {
        fillType = PathFillType.EvenOdd
        addRect(bounds)
        if (!shifted.isEmpty) addPath(box.shape(shifted))
    }
    val body: DrawScope.() -> Unit = { drawPath(path, Color(shadow.color.toInt())) }
    val draw: DrawScope.() -> Unit = {
        // Android 会建立离屏位图，作者的超大偏移和扩张不能直接决定分配尺寸。
        val area = bounds.intersect(Rect(Offset.Zero, size).inflate(shadow.blur.coerceAtMost(100f)))
        if (shadow.blur <= 0f) body()
        else if (!area.isEmpty) drawBlurFilterLayer(this, area, shadow.blur / 2f, body)
    }
    if (inset) clipRect(rect.left, rect.top, rect.right, rect.bottom, block = draw)
    else clipPath(box.shape(rect), ClipOp.Difference, draw)
}

internal fun DrawScope.drawBoxOutline(background: ReaderBackground, prepared: Boolean = true) {
    val clip = background.decorationClip
    if (clip == null) drawOutlineStroke(background, prepared)
    else clipRect(clip.left, clip.top, clip.right, clip.bottom) { drawOutlineStroke(background, prepared) }
}

private fun DrawScope.drawOutlineStroke(background: ReaderBackground, prepared: Boolean) {
    val box = background.backgroundBox ?: return
    val decoration = box.decoration ?: return
    val line = decoration.outline
    val width = line.effectiveWidth
    val delta = decoration.offset + width / 2f
    val rect = background.paintRect(density, prepared).inflate(delta)
    if (width <= 0f || rect.isEmpty) return
    val dash = when (line.style) {
        CssBorderStyle.Solid -> null
        CssBorderStyle.Dashed -> if (width < 3f) floatArrayOf(width * 3f, width * 2f) else floatArrayOf(width * 2f, width)
        CssBorderStyle.Dotted -> floatArrayOf(width, width)
        else -> {
            val border = ReaderBorder(CssBorders(line, line, line, line), rect.inflate(width / 2f), true, true)
            return drawReaderBorder(border, BlendMode.SrcOver)
        }
    }
    val stroke = Stroke(width, pathEffect = dash?.let { PathEffect.dashPathEffect(it) })
    drawPath(box.shape(rect, delta, outline = true), Color(checkNotNull(line.color).toInt()), style = stroke)
}
