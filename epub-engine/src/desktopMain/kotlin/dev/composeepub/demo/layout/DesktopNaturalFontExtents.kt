@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.FontLoadResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextDecoration
import org.jetbrains.skia.Font
import kotlin.math.roundToInt

// 桌面光标范围已经保留 Skia 的小数字体度量。
internal actual fun platformNaturalFontExtents(input: TextLayoutInput, familyProbe: Boolean): NaturalFontExtents? = null

internal actual fun platformUnderlines(layout: TextLayoutResult, text: AnnotatedString): List<ReaderUnderline> {
    if (layout.layoutInput.placeholders.isNotEmpty()) return emptyList()
    return text.spanStyles.flatMap { range ->
        if (range.item.textDecoration != TextDecoration.Underline || range.start >= range.end) return@flatMap emptyList()
        val style = layout.underlineStyle(text, range) ?: return@flatMap emptyList()
        val metrics = layout.underlineMetrics(text, range, style) ?: return@flatMap emptyList()
        val position = metrics.underlinePosition ?: return@flatMap emptyList()
        val half = (metrics.underlineThickness ?: return@flatMap emptyList()) / 2f
        val shift = layout.underlineShift(style.fontSize.isEm && style.fontSize.value < 1f)
        val lines = layout.getLineForOffset(range.start)..layout.getLineForOffset(range.end - 1)
        lines.mapNotNull { line ->
            val from = maxOf(range.start, layout.getLineStart(line))
            val to = minOf(range.end, layout.getLineEnd(line, visibleEnd = true))
            if (from >= to) return@mapNotNull null
            val bounds = layout.getPathForRange(from, to).getBounds()
            val center = layout.getLineBaseline(line) + position + shift
            ReaderUnderline(from, to, Rect(bounds.left, center - half, bounds.right, center + half), style.color)
        }
    }
}

/** 字距跨度不改变线位。局部换色、换字形或复合装饰仍交给原生段落分段绘制。 */
private fun TextLayoutResult.underlineStyle(text: AnnotatedString, target: AnnotatedString.Range<SpanStyle>): SpanStyle? {
    var style = layoutInput.style.toSpanStyle()
    for (span in text.spanStyles) {
        if (span.start >= target.end || span.end <= target.start) continue
        val part = span.item
        if (span.start <= target.start && span.end >= target.end) {
            style = style.merge(part)
        } else if (part.fontFamily != null || part.fontSize.isSp || part.fontSize.isEm || part.fontWeight != null ||
            part.fontStyle != null || part.color != Color.Unspecified || part.baselineShift != null || part.textDecoration != null
        ) return null
    }
    return style.takeIf { it.baselineShift == null && it.textDecoration == TextDecoration.Underline }
}

private fun TextLayoutResult.underlineMetrics(
    text: AnnotatedString, range: AnnotatedString.Range<SpanStyle>, style: SpanStyle,
): org.jetbrains.skia.FontMetrics? {
    val input = layoutInput
    if (!input.style.fontSize.isSp) return null
    val loaded = input.fontFamilyResolver.resolve(style.fontFamily, style.fontWeight ?: FontWeight.Normal,
        style.fontStyle ?: FontStyle.Normal, style.fontSynthesis ?: FontSynthesis.None).value as? FontLoadResult
    val face = loaded?.typeface ?: return null
    if ((range.start until range.end).any {
            getBidiRunDirection(it) != ResolvedTextDirection.Ltr || face.getUTF32Glyph(text[it].code).toInt() == 0
        }) return null
    val size = with(input.density) {
        if (style.fontSize.isEm) input.style.fontSize.toPx() * style.fontSize.value else style.fontSize.toPx()
    }
    return Font(face, size).use { it.metrics }
}

// 字形已经按行上沿对齐，缩小链接的下划线使用正文行高取整的余量。
private fun TextLayoutResult.underlineShift(relativeSize: Boolean): Float {
    if (!relativeSize || lineCount != 1 || !layoutInput.style.lineHeight.isSp) return 0f
    val native = getCursorRect(0).height
    val css = with(layoutInput.density) { layoutInput.style.lineHeight.toPx() }
    if (native <= css) return 0f
    return (css.roundToInt() - css) - (native.roundToInt() - native)
}

// Compose Desktop 1.9.3 的 ParagraphBuilder 在所有段落间共享未同步的 WeakHashMap。
// 改色绘制也会重建段落，必须与后台排版共用同一把可重入锁。
private val textStyleMonitor = Any()

internal actual inline fun <T> withTextStyleCache(block: () -> T): T = synchronized(textStyleMonitor, block)

// Skia 段落接收设备像素的标准差，CSS 模糊半径是标准差的两倍。
internal actual fun textShadowBlur(radius: Float, density: Float): Float = radius * density * .5f
