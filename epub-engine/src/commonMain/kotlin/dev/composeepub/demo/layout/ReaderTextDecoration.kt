package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import dev.composeepub.demo.css.CssBackgroundPosition
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextDecorationLine
import dev.composeepub.demo.css.CssTextDecorationStyle
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.textShadows
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal fun CssStyle.withTextDecoration(owner: CssStyle, lines: Set<CssTextDecorationLine>): CssStyle {
    val position = backgroundPosition
    val source = owner.backgroundPosition.area
    val thickness = source.decorationThickness
    // 百分比按发起装饰的元素字号求值，后代改变字号或偏移不移动祖先的线。
    val offset = source.underlineOffset?.let { if (owner.fontSize == fontSize) it else CssLength(it.resolve(owner.fontSize)) }
    return copy(
        textDecorationLines = lines, textDecorationColor = owner.textDecorationColor,
        textDecorationStyle = owner.textDecorationStyle,
        backgroundPosition = if (thickness == position.area.decorationThickness && offset == position.area.underlineOffset) position else
            CssBackgroundPosition(position.x, position.y, position.area.copy(decorationThickness = thickness, underlineOffset = offset)),
    )
}

private const val DECORATION = "reader-css-decoration"

internal fun CssStyle.needsCssDecoration(): Boolean =
    visibility == CssVisibility.Visible && textDecorationLines.isNotEmpty() &&
        (backgroundPosition.area.decorationThickness != null || textShadows.isNotEmpty() ||
            textDecorationStyle != CssTextDecorationStyle.Solid || textDecorationColor != null ||
            CssTextDecorationLine.Overline in textDecorationLines ||
            backgroundPosition.area.underlineOffset != null && CssTextDecorationLine.Underline in textDecorationLines)

/** 普通下划线沿用平台字体度量。保留特殊装饰的来源区间，断行后再计算线段。 */
internal fun AnnotatedString.Builder.addCssDecoration(range: AnnotatedString.Range<InlineStyle>) {
    if (range.item.isImage || range.item.span.textDecoration == null) return
    val css = range.item.spacingCss ?: return
    if (!css.needsCssDecoration()) return
    val thickness = css.backgroundPosition.area.decorationThickness
    val offset = css.backgroundPosition.area.underlineOffset?.resolve(css.fontSize)
    for (line in css.textDecorationLines) {
        val value = "$line|${css.textDecorationStyle}|${css.textDecorationColor}|${css.fontSize}|$thickness|$offset"
        addStringAnnotation(DECORATION, value, range.start, range.end)
    }
}

internal fun TextLayoutResult.cssDecorations(text: AnnotatedString): List<ReaderUnderline> = buildList {
    for (range in text.getStringAnnotations(DECORATION, 0, text.length)) {
        if (range.start >= range.end) continue
        val fields = range.item.split('|')
        val (line, type, ink, size, thickness) = fields
        val kind = CssTextDecorationLine.valueOf(line)
        val offset = fields[5].toFloatOrNull()
        val font = size.toFloat()
        val specified = thickness.toFloatOrNull()
        val width = specified ?: font / 10f
        val color = ink.toUIntOrNull()?.let { Color(it.toInt()) } ?: text.spanStyles.lastOrNull {
            it.start <= range.start && it.end > range.start && it.item.color != Color.Unspecified
        }?.item?.color ?: Color.Black
        val style = CssTextDecorationStyle.valueOf(type)
        for (index in getLineForOffset(range.start)..getLineForOffset(range.end - 1)) {
            val start = maxOf(range.start, getLineStart(index))
            val end = minOf(range.end, getLineEnd(index, visibleEnd = true))
            if (start >= end) continue
            val bounds = getPathForRange(start, end).getBounds()
            // 原生字形在线内取整基线，再叠加段落原点。下划线间距留到绘制时按设备密度计算。
            val lineTop = getLineTop(index)
            val top = lineTop + (getLineBaseline(index) - lineTop).roundToInt() + when (kind) {
                CssTextDecorationLine.Underline -> 0f
                CssTextDecorationLine.LineThrough -> -font * .35f
                CssTextDecorationLine.Overline -> -font * .85f
            }
            add(ReaderUnderline(start, end, Rect(bounds.left, top, bounds.right, top + width), color, style,
                kind, specified == null, offset))
        }
    }
}

private fun ReaderUnderline.deviceThickness(density: Float): Float {
    val width = rect.height * density
    return maxOf(1f, if (autoThickness) width else floor(width + .5f))
}

internal fun ReaderUnderline.paintRect(origin: Offset, density: Float): Rect {
    if (cssLine == null) return rect.translate(origin)
    val width = deviceThickness(density)
    val gap = if (cssLine != CssTextDecorationLine.Underline) 0f else
        underlineOffset?.let { if (it < 0f) -floor(-it * density + .5f) else floor(it * density + .5f) }
            ?: ceil(width / 2f)
    val top = (floor((origin.y + rect.top) * density + .5f) + gap) / density
    val height = if (style == CssTextDecorationStyle.Solid || style == CssTextDecorationStyle.Double) floor(width) else width
    // Blink 把塑形区间的端点向上取到 1/64 设备像素。仅校正绘制，不改变命中范围。
    val grid = 64f * density
    return Rect(ceil(rect.left * grid) / grid + origin.x, top,
        ceil(rect.right * grid) / grid + origin.x, top + height / density)
}

internal fun DrawScope.drawCssDecoration(rect: Rect, line: ReaderUnderline, blend: BlendMode) {
    if (line.cssLine == null) return drawReaderDecoration(rect, line.color, blend)
    val width = rect.height
    val center = rect.center.y
    when (line.style) {
        CssTextDecorationStyle.Solid -> drawRect(line.color, rect.topLeft, rect.size, blendMode = blend)
        CssTextDecorationStyle.Double -> {
            drawRect(line.color, rect.topLeft, rect.size, blendMode = blend)
            val distance = line.deviceThickness(density) + 1f
            val shift = when (line.cssLine) {
                CssTextDecorationLine.Overline -> -distance.roundToInt()
                CssTextDecorationLine.LineThrough -> distance.toInt()
                else -> distance.roundToInt()
            }
            drawRect(line.color, rect.topLeft + Offset(0f, shift / density), rect.size, blendMode = blend)
        }
        CssTextDecorationStyle.Dashed, CssTextDecorationStyle.Dotted -> {
            val dash = if (line.style == CssTextDecorationStyle.Dashed) width * 3 else width
            drawLine(line.color, Offset(rect.left, center), Offset(rect.right, center), width,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, width * 2)), blendMode = blend)
        }
        CssTextDecorationStyle.Wavy -> {
            val path = Path()
            var x = rect.left
            var amplitude = width * 2
            path.moveTo(x, center)
            while (x < rect.right) {
                val end = minOf(rect.right, x + width * 3)
                if (end <= x) break
                path.quadraticTo((x + end) / 2, center + amplitude, end, center)
                amplitude = -amplitude
                x = end
            }
            drawPath(path, line.color, style = Stroke(width), blendMode = blend)
        }
    }
}
