package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.SpanStyle
import dev.composeepub.demo.css.CssStyle
import kotlin.math.roundToInt

/** 按元素身份合并同一行内的子样式，两个并列的同色元素仍各有自己的绘制框。 */
internal class InlineBackgroundStyle(
    val css: CssStyle, val font: SpanStyle, val offset: Float, val outer: InlineBackgroundStyle?,
)

/** 横向从最终排版取范围，纵向按字体上下沿定位，不把行间留白涂上底色。 */
internal data class InlineBackgroundRun(
    val style: CssStyle, val from: Int, val until: Int, val first: Boolean, val last: Boolean,
    val offset: Float, val metrics: InlineBackgroundMetrics,
) {
    fun bounds(line: ReaderLine, x: Float, baseline: Float, width: Float): Rect? {
        val layout = line.textLayout
        val start = line.layoutStart + from
        val end = minOf(line.layoutStart + until, line.layoutEnd)
        if (start >= end) return null
        val content = if (end == start + 1) layout.getBoundingBox(start) else layout.getPathForRange(start, end).getBounds()
        if (content.width <= 0f) return null
        val y = baseline + offset + (metrics.lineAscent.roundToInt() - metrics.lineAscent)
        val padding = style.padding
        val border = style.border
        return Rect(
            x + content.left - if (first) padding.left.resolve(width) + border.left.effectiveWidth else 0f,
            y - metrics.ascent.roundToInt() - padding.top.resolve(width) - border.top.effectiveWidth,
            x + content.right + if (last) padding.right.resolve(width) + border.right.effectiveWidth else 0f,
            y + metrics.descent.roundToInt() + padding.bottom.resolve(width) + border.bottom.effectiveWidth,
        )
    }
}

/** 保留未取整的上下沿，宿主切换画布密度时只重新对齐像素，不重新分页。 */
internal class InlineBackgroundMetrics(val lineAscent: Float, val ascent: Float, val descent: Float) {
    fun paintRect(rect: Rect, density: Float): Rect {
        fun snap(value: Float) = (value * density).roundToInt() / density
        fun delta(value: Float) = snap(value) - value.roundToInt()
        val shift = delta(lineAscent)
        return Rect(
            snap(rect.left), snap(rect.top + shift - delta(ascent)),
            snap(rect.right), snap(rect.bottom + shift + delta(descent)),
        )
    }
}

internal fun ReaderBackground.paintRect(density: Float): Rect = inlineMetrics?.paintRect(rect, density) ?: rect
