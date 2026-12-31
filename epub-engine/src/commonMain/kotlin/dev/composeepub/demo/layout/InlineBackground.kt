package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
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
    val offset: Float, val lineAscent: Float, val ascent: Float, val descent: Float,
) {
    fun metrics(baseline: LinePaintBaseline?, firstLine: LinePaintBaseline?) =
        InlineBackgroundMetrics(lineAscent, ascent, descent, baseline, firstLine)

    fun bounds(line: ReaderLine, baseline: Offset, width: Float): Rect? {
        val layout = line.textLayout
        val start = line.layoutStart + from
        val end = minOf(line.layoutStart + until, line.layoutEnd)
        if (start >= end) return null
        val content = if (end == start + 1) layout.getBoundingBox(start) else layout.getPathForRange(start, end).getBounds()
        if (content.width <= 0f) return null
        val x = baseline.x
        val y = baseline.y + offset + (lineAscent.roundToInt() - lineAscent)
        val padding = style.padding
        val border = style.border
        // 已参与断行的首尾字框包含内边距和边框，底色只需扣除外边距。
        val reserved = layout.layoutInput.text.hasStringAnnotations(INLINE_INSET, start, end)
        val left = if (reserved) -maxOf(0f, style.margin.left.resolve(width))
            else padding.left.resolve(width) + border.left.effectiveWidth
        val right = if (reserved) -maxOf(0f, style.margin.right.resolve(width))
            else padding.right.resolve(width) + border.right.effectiveWidth
        return Rect(
            x + content.left - if (first) left else 0f,
            y - ascent.roundToInt() - padding.top.resolve(width) - border.top.effectiveWidth,
            x + content.right + if (last) right else 0f,
            y + descent.roundToInt() + padding.bottom.resolve(width) + border.bottom.effectiveWidth,
        )
    }
}

/** 保留未取整的上下沿，宿主切换画布密度时只重新对齐像素，不重新分页。 */
internal class InlineBackgroundMetrics(
    private val lineAscent: Float, private val ascent: Float, private val descent: Float,
    private val baseline: LinePaintBaseline?, private val firstLine: LinePaintBaseline?,
) {
    fun paintRect(rect: Rect, density: Float, prepared: Boolean): Rect {
        fun snap(value: Float) = (value * density).roundToInt() / density
        // 在设备像素里合并余量，避免长页小数坐标多次换算，把半像素边缘取到错误一侧。
        fun deltaPx(value: Float) = (value * density).roundToInt() - value.roundToInt() * density
        val dy = if (prepared && baseline != null) baseline.shiftPx(density, firstLine) else deltaPx(lineAscent)
        return Rect(
            snap(rect.left), (rect.top * density + dy - deltaPx(ascent)).roundToInt() / density,
            snap(rect.right), (rect.bottom * density + dy + deltaPx(descent)).roundToInt() / density,
        )
    }
}

internal fun ReaderBackground.paintRect(density: Float, prepared: Boolean = true): Rect =
    inlineMetrics?.paintRect(rect, density, prepared) ?: rect
