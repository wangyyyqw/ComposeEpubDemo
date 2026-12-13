@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.FontLoadResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.sp
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMetrics
import org.jetbrains.skia.FontSlant
import org.jetbrains.skia.Typeface

/** 只准入LTR、等实际字号及同一族、primary全串覆盖的纯词；多行另核后补线的顺序可交换。 */
internal actual fun readerFootnoteOverlines(layout: TextLayoutResult): List<ReaderFootnoteOverline> {
    val text = layout.layoutInput.text
    val ranges = text.getStringAnnotations(ReaderFootnoteOverlineTag, 0, text.length)
    if (ranges.isEmpty()) return emptyList()
    if (layout.hasVisualOverflow || layout.getParagraphDirection(0) != ResolvedTextDirection.Ltr) {
        return emptyList()
    }
    val height = text.paragraphStyles.singleOrNull()?.item?.lineHeight ?: return emptyList()
    val style = layout.overlineFontStyle() ?: return emptyList()
    if (!height.isSp || height.value <= style.size) return emptyList()
    val family = style.family ?: return emptyList()
    val loaded = layout.layoutInput.fontFamilyResolver.resolve(family, style.weight ?: FontWeight.Normal,
        style.style ?: FontStyle.Normal, style.synthesis ?: FontSynthesis.None).value as? FontLoadResult
        ?: return emptyList()
    val face = loaded.typeface ?: return emptyList()
    if (face.fontStyle.weight != (style.weight ?: FontWeight.Normal).weight || face.fontStyle.slant != FontSlant.UPRIGHT) {
        return emptyList()
    }
    // 这是primary准入，不是逐glyph回退观测；含代理码点或主face缺字即不绘制。
    if (text.any { it.isSurrogate() || face.getUTF32Glyph(it.code).toInt() == 0 }) return emptyList()
    val size = with(layout.layoutInput.density) { style.size.sp.toPx() }
    return Font(face, size).use { font ->
        val metrics = font.metrics
        val thickness = metrics.underlineThickness?.takeIf { it > 0f } ?: (size / 14f)
        if (!layout.overlinePaintOrderSafe(metrics, thickness, face)) return@use emptyList()
        ranges.flatMap { range -> layout.overlineStrokes(range, metrics, thickness) }
    }
}

private data class OverlineFontKey(
    val family: FontFamily?, val size: Float, val weight: FontWeight?, val style: FontStyle?, val synthesis: FontSynthesis?,
)

private fun TextLayoutResult.overlineFontStyle(): OverlineFontKey? {
    val input = layoutInput
    val styles = input.text.spanStyles.filter { it.start < it.end }.map { input.style.toSpanStyle().merge(it.item) }
    if (styles.isEmpty() || styles.any { !it.fontSize.isSp || it.baselineShift?.multiplier?.let { shift -> shift != 0f } == true ||
            it.textGeometricTransform != null || !it.fontFeatureSettings.isNullOrEmpty() ||
            (it.letterSpacing.isSp && it.letterSpacing.value != 0f) || it.fontStyle == FontStyle.Italic }) return null
    return styles.map { OverlineFontKey(it.fontFamily, it.fontSize.value, it.fontWeight, it.fontStyle, it.fontSynthesis) }
        .distinct().singleOrNull()
}

/** 后补线只可越过不相交的后继glyph/线带；作者背景、shadow和其他装饰保持旧消费。 */
private fun TextLayoutResult.overlinePaintOrderSafe(metrics: FontMetrics, thickness: Float, face: Typeface): Boolean {
    if (lineCount == 1) return true
    // macOS同版Skia的Typeface.bounds会把kBoundsInvalid（含彩色glyph）转为空Rect。
    val bounds = face.bounds
    if (face.variationAxes != null || !(bounds.width > 0f && bounds.height > 0f)) return false
    val styles = listOf(layoutInput.style.toSpanStyle()) + layoutInput.text.spanStyles.map { it.item }
    if (styles.any { it.shadow != null || it.background != Color.Unspecified || it.textDecoration != null }) return false
    return (0 until lineCount - 1).all { line ->
        val bottom = getLineBaseline(line) + metrics.ascent + thickness / 2f
        val nextBaseline = getLineBaseline(line + 1)
        nextBaseline + metrics.top > bottom && nextBaseline + metrics.ascent - thickness / 2f > bottom
    }
}

private fun TextLayoutResult.overlineStrokes(
    range: AnnotatedString.Range<String>, metrics: FontMetrics, thickness: Float,
): List<ReaderFootnoteOverline> {
    val text = layoutInput.text
    if (!text.isOverlineWord(range) ||
        (range.start until range.end).any { getBidiRunDirection(it) != ResolvedTextDirection.Ltr }) return emptyList()
    val authorColor = range.item.takeIf { it.isNotEmpty() }?.toUIntOrNull()
    val own = text.spanStyles.singleOrNull { it.start == range.start && it.end == range.end } ?: return emptyList()
    val textColor = layoutInput.style.toSpanStyle().merge(own.item).color
    val color = if (authorColor == null || authorColor == 0u) textColor else Color(authorColor.toInt())
    return (0 until lineCount).mapNotNull { line ->
        val start = maxOf(range.start, getLineStart(line))
        val end = minOf(range.end, getLineEnd(line, visibleEnd = true))
        if (start >= end) return@mapNotNull null
        val bounds = getPathForRange(start, end).getBounds()
        // 每行仅取该marker交集横边；线位使用实际baseline与同font ascent，MAX top不参与。
        val center = getLineBaseline(line) + metrics.ascent
        val rect = Rect(bounds.left, center - thickness / 2f, bounds.right, center + thickness / 2f)
        if (rect.left < 0f || rect.top < 0f || rect.right > size.width || rect.bottom > size.height) null
        else ReaderFootnoteOverline(rect, color)
    }
}

private val markerBrackets = mapOf('[' to ']', '〔' to '〕', '(' to ')', '（' to '）', '【' to '】', '［' to '］')

/** 成对括号已限定数字脚注的范围，中文正文中编号两侧通常没有空格。 */
private fun AnnotatedString.isOverlineWord(range: AnnotatedString.Range<String>): Boolean {
    val word = text.substring(range.start, range.end)
    if (word.isEmpty()) return false
    val closing = markerBrackets[word.first()]
    if (closing != null) return word.length > 2 && word.last() == closing &&
        word.substring(1, word.lastIndex).all { it in '0'..'9' }
    if ((range.start > 0 && text[range.start - 1] != ' ') || (range.end < length && text[range.end] != ' ')) return false
    return word.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' } || word.all { it in '\u4e00'..'\u9fff' }
}
