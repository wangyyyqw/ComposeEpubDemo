package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import dev.composeepub.demo.css.CssBorderSide
import dev.composeepub.demo.css.CssBorderStyle
import dev.composeepub.demo.css.CssBorders
import kotlin.math.pow

/** 保留真实首末身份；clone 的续页上下边与分页占位共用同一矩形。 */
internal data class ReaderBorder(val sides: CssBorders, val rect: Rect, val starts: Boolean, val ends: Boolean, val clone: Boolean = false)

internal fun DrawScope.drawReaderBorder(border: ReaderBorder) {
    val box = border.rect
    if (box.width <= 0f || box.height <= 0f) return
    val sides = border.sides
    val widths = listOf(
        if (border.starts || border.clone) sides.top.effectiveWidth else 0f, sides.right.effectiveWidth,
        if (border.ends || border.clone) sides.bottom.effectiveWidth else 0f, sides.left.effectiveWidth,
    )
    val outer = listOf(box.topLeft, box.topRight, box.bottomRight, box.bottomLeft)
    val inner = listOf(
        Offset(box.left + widths[3], box.top + widths[0]), Offset(box.right - widths[1], box.top + widths[0]),
        Offset(box.right - widths[1], box.bottom - widths[2]), Offset(box.left + widths[3], box.bottom - widths[2]),
    )
    listOf(sides.top, sides.right, sides.bottom, sides.left).forEachIndexed { index, side ->
        if (widths[index] <= 0f) return@forEachIndexed
        val next = (index + 1) % 4
        val clip = Path().apply {
            moveTo(outer[index].x, outer[index].y)
            lineTo(outer[next].x, outer[next].y)
            lineTo(inner[next].x, inner[next].y)
            lineTo(inner[index].x, inner[index].y)
            close()
        }
        clipPath(clip) { drawBorderSide(side, box, index) }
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
        CssBorderStyle.Dashed, CssBorderStyle.Dotted -> drawPattern(side, box, index, length)
        else -> {
            if (width < 2f) stripe(0f, width) else {
                stripe(0f, width / 2f, borderShade(side.style, color, index, true))
                stripe(width / 2f, width / 2f, borderShade(side.style, color, index, false))
            }
        }
    }
}

private fun DrawScope.drawPattern(side: CssBorderSide, box: Rect, index: Int, length: Float) {
    val width = side.effectiveWidth
    val dotted = side.style == CssBorderStyle.Dotted
    val dash = width * if (dotted) 1f else if (width < 3f) 3f else 2f
    val gap = width * if (!dotted && width < 3f) 2f else 1f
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
