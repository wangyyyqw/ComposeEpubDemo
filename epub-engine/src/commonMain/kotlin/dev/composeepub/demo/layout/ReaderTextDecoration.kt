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
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextDecorationLine
import dev.composeepub.demo.css.CssTextDecorationStyle
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.textShadows
import kotlin.math.ceil

internal fun CssStyle.withTextDecoration(owner: CssStyle, lines: Set<CssTextDecorationLine>): CssStyle {
    val position = backgroundPosition
    val thickness = owner.backgroundPosition.area.decorationThickness
    return copy(
        textDecorationLines = lines, textDecorationColor = owner.textDecorationColor,
        textDecorationStyle = owner.textDecorationStyle,
        backgroundPosition = if (thickness == position.area.decorationThickness) position else
            CssBackgroundPosition(position.x, position.y, position.area.copy(decorationThickness = thickness)),
    )
}

private const val DECORATION = "reader-css-decoration"

/** 普通下划线沿用平台字体度量。保留特殊装饰的来源区间，断行后再计算线段。 */
internal fun AnnotatedString.Builder.addCssDecoration(range: AnnotatedString.Range<InlineStyle>) {
    if (range.item.span.textDecoration == null) return
    val css = range.item.spacingCss ?: return
    if (range.item.isImage || css.visibility != CssVisibility.Visible || css.textDecorationLines.isEmpty()) return
    val thickness = css.backgroundPosition.area.decorationThickness
    if (thickness == null && css.textShadows.isEmpty() && css.textDecorationStyle == CssTextDecorationStyle.Solid && css.textDecorationColor == null &&
        CssTextDecorationLine.Overline !in css.textDecorationLines) return
    for (line in css.textDecorationLines) {
        val value = "$line|${css.textDecorationStyle}|${css.textDecorationColor}|${css.fontSize}|$thickness"
        addStringAnnotation(DECORATION, value, range.start, range.end)
    }
}

internal fun TextLayoutResult.cssDecorations(text: AnnotatedString): List<ReaderUnderline> = buildList {
    for (range in text.getStringAnnotations(DECORATION, 0, text.length)) {
        if (range.start >= range.end) continue
        val (line, type, ink, size, thickness) = range.item.split('|')
        val font = size.toFloat()
        val width = thickness.toFloatOrNull()?.coerceAtLeast(1f) ?: maxOf(1f, font / 10f)
        val color = ink.toUIntOrNull()?.let { Color(it.toInt()) } ?: text.spanStyles.lastOrNull {
            it.start <= range.start && it.end > range.start && it.item.color != Color.Unspecified
        }?.item?.color ?: Color.Black
        val style = CssTextDecorationStyle.valueOf(type)
        for (index in getLineForOffset(range.start)..getLineForOffset(range.end - 1)) {
            val start = maxOf(range.start, getLineStart(index))
            val end = minOf(range.end, getLineEnd(index, visibleEnd = true))
            if (start >= end) continue
            val bounds = getPathForRange(start, end).getBounds()
            val top = getLineBaseline(index) + when (CssTextDecorationLine.valueOf(line)) {
                CssTextDecorationLine.Underline -> ceil(width / 2f)
                CssTextDecorationLine.LineThrough -> -font * .35f
                CssTextDecorationLine.Overline -> -font * .85f
            }
            add(ReaderUnderline(start, end, Rect(bounds.left, top, bounds.right, top + width), color, style))
        }
    }
}

internal fun DrawScope.drawCssDecoration(rect: Rect, line: ReaderUnderline, blend: BlendMode) {
    val width = rect.height
    val center = rect.center.y
    when (line.style) {
        CssTextDecorationStyle.Solid -> drawReaderDecoration(rect, line.color, blend)
        CssTextDecorationStyle.Double -> {
            drawReaderDecoration(rect, line.color, blend)
            drawReaderDecoration(rect.translate(Offset(0f, width * 2)), line.color, blend)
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
