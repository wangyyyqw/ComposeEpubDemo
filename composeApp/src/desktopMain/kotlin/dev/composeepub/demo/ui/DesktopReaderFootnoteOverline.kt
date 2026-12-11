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

/** 只准入单行LTR、等实际字号及同一族、primary全串覆盖的ASCII字母数字或纯基本汉字词。 */
internal actual fun readerFootnoteOverlines(layout: TextLayoutResult): List<ReaderFootnoteOverline> {
    val text = layout.layoutInput.text
    val ranges = text.getStringAnnotations(ReaderFootnoteOverlineTag, 0, text.length)
    if (ranges.isEmpty()) return emptyList()
    if (layout.lineCount != 1 || layout.hasVisualOverflow || layout.getParagraphDirection(0) != ResolvedTextDirection.Ltr) {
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
        ranges.mapNotNull { range ->
            layout.overlineStroke(range, metrics, thickness)
        }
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

private fun TextLayoutResult.overlineStroke(
    range: AnnotatedString.Range<String>, metrics: FontMetrics, thickness: Float,
): ReaderFootnoteOverline? {
    val text = layoutInput.text
    val word = text.text.substring(range.start, range.end)
    val ascii = word.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' }
    val han = word.all { it in '\u4e00'..'\u9fff' }
    if (word.isEmpty() || (!ascii && !han) ||
        (range.start > 0 && text[range.start - 1] != ' ') || (range.end < text.length && text[range.end] != ' ') ||
        (range.start until range.end).any { getBidiRunDirection(it) != ResolvedTextDirection.Ltr }) return null
    val bounds = getPathForRange(range.start, range.end).getBounds()
    // Skia m132-a00c390e98：overline中心=公开line baseline+真实run font ascent；MAX top不参与。
    val center = getLineBaseline(0) + metrics.ascent
    val rect = Rect(bounds.left, center - thickness / 2f, bounds.right, center + thickness / 2f)
    if (rect.left < 0f || rect.top < 0f || rect.right > size.width || rect.bottom > size.height) return null
    val authorColor = range.item.takeIf { it.isNotEmpty() }?.toUIntOrNull()
    val own = text.spanStyles.singleOrNull { it.start == range.start && it.end == range.end } ?: return null
    val textColor = layoutInput.style.toSpanStyle().merge(own.item).color
    val color = if (authorColor == null || authorColor == 0u) textColor else Color(authorColor.toInt())
    return ReaderFootnoteOverline(rect, color)
}
