@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.AnnotatedString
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
internal actual fun platformNaturalFontExtents(input: TextLayoutInput): NaturalFontExtents? = null

internal actual fun platformUnderline(layout: TextLayoutResult, text: AnnotatedString): ReaderUnderline? {
    val input = layout.layoutInput
    if (layout.lineCount != 1 || input.placeholders.isNotEmpty()) return null
    val range = text.spanStyles.singleOrNull { it.item.textDecoration == TextDecoration.Underline } ?: return null
    val start = range.start
    val size = range.item.fontSize
    if (start == 0 || range.end != text.length || !size.isEm || size.value >= 1f || !input.style.lineHeight.isSp) return null
    val native = layout.getCursorRect(0).height
    val css = with(input.density) { input.style.lineHeight.toPx() }
    if (native <= css) return null
    // 字形已经按行上沿对齐，下划线须用正文行高取整的余量替代混排行高的余量。
    val baseline = layout.firstBaseline + (css.roundToInt() - css) - (native.roundToInt() - native)
    return layout.underlineStroke(text, start, baseline)
}

private fun TextLayoutResult.underlineStroke(text: AnnotatedString, start: Int, baseline: Float): ReaderUnderline? {
    val input = layoutInput
    val spans = text.spanStyles.filter { it.start < text.length && it.end > start }
    if (spans.any { it.start > start || it.end < text.length }) return null
    val style = spans.fold(input.style.toSpanStyle()) { value, range -> value.merge(range.item) }
    if (style.baselineShift != null || !style.fontSize.isEm || !input.style.fontSize.isSp) return null
    val loaded = input.fontFamilyResolver.resolve(style.fontFamily, style.fontWeight ?: FontWeight.Normal,
        style.fontStyle ?: FontStyle.Normal, style.fontSynthesis ?: FontSynthesis.None).value as? FontLoadResult
    val face = loaded?.typeface ?: return null
    if ((start until text.length).any {
            getBidiRunDirection(it) != ResolvedTextDirection.Ltr || face.getUTF32Glyph(text[it].code).toInt() == 0
        }) return null
    val bounds = getPathForRange(start, text.length).getBounds()
    val size = with(input.density) { input.style.fontSize.toPx() } * style.fontSize.value
    return Font(face, size).use { font ->
        val metrics = font.metrics
        val center = baseline + (metrics.underlinePosition ?: return null)
        val half = (metrics.underlineThickness ?: return null) / 2f
        ReaderUnderline(start, Rect(bounds.left, center - half, bounds.right, center + half), style.color)
    }
}
