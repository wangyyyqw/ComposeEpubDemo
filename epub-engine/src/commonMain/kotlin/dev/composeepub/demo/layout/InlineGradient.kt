package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import dev.composeepub.demo.css.CssGradientScope

/** 横排行内背景默认按 slice 绘制。先将各行片段按阅读顺序接成一条色带，再按各自行原点切回。 */
internal class InlineGradient(private val scope: CssGradientScope) {
    private var width = 0f
    private val bounds = mutableMapOf<Int, Rect>()

    fun append(lineStart: Int, rect: Rect) {
        bounds[lineStart] = rect.translate(if (scope.rtl) width else -width, 0f)
        if (!scope.clone) width += rect.width
    }

    fun area(lineStart: Int): Rect? = bounds[lineStart]?.let {
        when {
            scope.clone -> it
            scope.rtl -> it.copy(left = it.right - width)
            else -> it.copy(right = it.left + width)
        }
    }
}

private class GradientRange(val start: Int, var end: Int)

internal val MeasuredLine.gradientStart: Int get() =
    if (line.originalDisplayText != null) line.originalDisplayStart else paragraphStart

/** 子级加粗、变色与嵌套渐变都占用外层元素的宽度。范围有序，每次从上行结束位置继续。 */
internal fun InlineParagraph.inlineGradients(
    lines: List<MeasuredLine>, checkCancellation: () -> Unit,
): Map<CssGradientScope, InlineGradient> {
    val gradients = mutableMapOf<CssGradientScope, InlineGradient>()
    val ranges = mutableMapOf<CssGradientScope, GradientRange>()
    var index = 0
    for (measured in lines) {
        checkCancellation()
        val line = measured.line
        val layout = measured.isolatedPaint ?: line.textLayout
        val start = measured.gradientStart
        val end = start + line.layoutEnd - line.layoutStart
        val shift = (if (measured.isolatedPaint == null) line.layoutStart else 0) - start
        while (index < styles.size && styles[index].end <= start) index++
        collectGradientRanges(ranges, index, start, end, shift)
        for ((owner, range) in ranges) {
            val text = layout.layoutInput.text
            val until = if (text.getOrNull(range.end - 1) == '\n') range.end - 1 else range.end
            if (range.start >= until) continue
            val rect = layout.getPathForRange(range.start, until).getBounds()
            gradients.getOrPut(owner) { InlineGradient(owner) }.append(start, rect)
        }
        ranges.clear()
    }
    return gradients
}

private fun InlineParagraph.collectGradientRanges(
    ranges: MutableMap<CssGradientScope, GradientRange>, index: Int, start: Int, end: Int, shift: Int,
) {
    var current = index
    while (current < styles.size && styles[current].start < end) {
        val run = styles[current++]
        var owner = run.item.spacingCss?.backgroundPosition?.area?.textFill?.scope ?: continue
        val until = minOf(end, run.end) + shift
        while (true) {
            ranges.getOrPut(owner) { GradientRange(maxOf(start, run.start) + shift, until) }.end = until
            owner = owner.parent ?: break
        }
    }
}

/** 同一原生文字布局可覆盖多行，各行使用自己的画刷原点，保留原注记与非渐变样式。 */
internal fun TextLayoutResult.positionGradients(
    gradients: Map<CssGradientScope, InlineGradient>, start: Int, paragraph: Rect?,
): AnnotatedString = layoutInput.text.flatMapAnnotations { range ->
    val span = range.item as? SpanStyle ?: return@flatMapAnnotations listOf(range)
    val brush = span.brush as? ReaderTextGradient ?: return@flatMapAnnotations listOf(range)
    val gradient = brush.scope?.let(gradients::get)
    if (gradient == null) {
        if (paragraph == null || brush.scope != null) return@flatMapAnnotations listOf(range)
        val adjusted = span.copy(brush = brush.copy(bounds = paragraph), alpha = 1f)
        return@flatMapAnnotations listOf(AnnotatedString.Range(adjusted, range.start, range.end, range.tag))
    }
    buildList {
        var from = range.start
        while (from < range.end) {
            val line = getLineForOffset(from)
            val end = if (line + 1 == lineCount) range.end else minOf(range.end, getLineStart(line + 1))
            val area = gradient.area(start + getLineStart(line))
            val adjusted = if (area == null) span else span.copy(brush = brush.copy(bounds = area), alpha = 1f)
            add(AnnotatedString.Range(adjusted, from, end, range.tag))
            from = end
        }
    }
}
