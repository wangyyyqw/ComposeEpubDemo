package dev.composeepub.demo.layout

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssStyle

/** 将 owner 的 CSS 元数据与最终原生字形样式分开保存。 */
internal data class SpacingStyle(
    val css: CssStyle,
    val text: SpanStyle,
    val baselineShift: Float,
)

internal data class PunctuationMetrics(
    val advance: Float,
    val reduction: Float,
    val halfWidth: Boolean,
)

internal data class SpacingEdges(val firstLine: Boolean, val trimEnd: Boolean)

/** 测量、绘制与命中共用的不可变间距决定。 */
internal class LineSpacing(
    glyphs: Map<Int, GlyphSpacing> = emptyMap(),
    lockedGaps: Set<Int> = emptySet(),
    justifyGaps: List<Int> = emptyList(),
    val startTrim: Float = 0f,
    val endTrim: Float = 0f,
    val trailingSpaceStart: Int? = null,
) {
    val glyphs: Map<Int, GlyphSpacing> = glyphs.toMap()
    val lockedGaps: Set<Int> = lockedGaps.toSet()
    val justifyGaps: List<Int> = justifyGaps.toList()

    fun withJustifyGaps(gaps: List<Int>): LineSpacing =
        if (gaps.isEmpty() && justifyGaps.isEmpty()) this else
            LineSpacing(glyphs, lockedGaps, gaps, startTrim, endTrim, trailingSpaceStart)

    fun remap(originalOffset: (Int) -> Int): LineSpacing = LineSpacing(
        glyphs = glyphs.values.mapNotNull { glyph ->
            val start = originalOffset(glyph.offset)
            val end = originalOffset(glyph.offset + glyph.length)
            if (end <= start) null else start to glyph.copy(offset = start)
        }.toMap(),
        lockedGaps = lockedGaps.mapNotNull { gap ->
            val start = originalOffset(gap)
            start.takeIf { originalOffset(gap + 1) > it }
        }.toSet(),
        justifyGaps = justifyGaps.mapNotNull { gap ->
            val start = originalOffset(gap)
            start.takeIf { originalOffset(gap + 1) > it }
        },
        startTrim = startTrim,
        endTrim = endTrim,
        trailingSpaceStart = trailingSpaceStart?.let(originalOffset),
    )

    val fingerprint: String by lazy {
        buildString {
            glyphs.entries.sortedBy { it.key }.forEach { (_, glyph) ->
                append(glyph.offset).append(':').append(glyph.length).append(':')
                    .append(glyph.letterSpacing).append(':').append(glyph.halfWidth).append(':')
                    .append(glyph.reduction).append(';')
            }
            append("j=").append(justifyGaps.joinToString(","))
            append(";l=").append(lockedGaps.sorted().joinToString(","))
            append(";s=").append(startTrim).append(";e=").append(endTrim)
            append(";t=").append(trailingSpaceStart)
        }
    }

    companion object {
        val empty = LineSpacing()
    }
}

internal data class GlyphSpacing(
    val offset: Int,
    val length: Int = 1,
    val letterSpacing: Float = 0f,
    val halfWidth: Boolean = false,
    val reduction: Float = 0f,
)

/** 只在发生字距调整的位置切分 span，保留未调整文字原有的连续塑形。 */
internal fun applyTextSpacing(
    text: AnnotatedString,
    base: SpanStyle,
    spacing: LineSpacing,
    justifyExtra: Float = 0f,
): AnnotatedString {
    val justifyStep = if (spacing.justifyGaps.isEmpty()) 0f else justifyExtra / spacing.justifyGaps.size
    val adjustedOffsets = buildSet {
        addAll(spacing.glyphs.keys)
        if (justifyStep != 0f) addAll(spacing.justifyGaps)
        spacing.trailingSpaceStart?.let { addAll(it until text.length) }
    }
    if (adjustedOffsets.isEmpty()) return text
    val boundaries = justifyGraphemeBoundaries(text.text) { }
    val builder = AnnotatedString.Builder(text)
    for (offset in adjustedOffsets.sorted()) {
        if (offset !in text.indices) continue
        val boundary = boundaries.binarySearch(offset)
        if (boundary < 0) continue
        val clusterEnd = boundaries[boundary + 1]
        val authored = text.spanStyles.asSequence()
            .filter { offset in it.start until it.end }
            .fold(base) { style, range -> style.merge(range.item) }
        val glyph = spacing.glyphs[offset]
        val gap = if (offset in spacing.justifyGaps) justifyStep else 0f
        val trailing = spacing.trailingSpaceStart?.let { offset >= it } == true
        builder.addStyle(authored.withSpacing(base, glyph, gap, trailing), offset, clusterEnd)
    }
    return builder.toAnnotatedString()
}

private fun SpanStyle.withSpacing(base: SpanStyle, glyph: GlyphSpacing?, gap: Float, trailing: Boolean): SpanStyle {
    val size = if (fontSize.isEm) fontSize.value * base.fontSize.value else fontSize.value
    val authoredSpacing = when {
        letterSpacing.isSp -> letterSpacing.value
        letterSpacing.isEm -> letterSpacing.value * size
        else -> 0f
    }
    val adjusted = copy(
        // 新覆盖跨度不能再次乘原 run 的相对 em；冻结复制的是已解算的绝对字号。
        fontSize = if (fontSize.isEm) size.sp else fontSize,
        letterSpacing = (authoredSpacing + (glyph?.letterSpacing ?: 0f) + gap).sp,
        fontFeatureSettings = if (glyph?.halfWidth == true) withHalt(fontFeatureSettings.orEmpty()) else fontFeatureSettings,
    )
    return if (trailing) adjusted.copy(fontSize = 0.sp, letterSpacing = 0.sp, color = Color.Transparent) else adjusted
}

private fun withHalt(features: String): String {
    val retained = features.split(',').map(String::trim).filter { token -> token.substringBefore(' ').trim() != "halt" }
    return (retained + "halt").filter(String::isNotEmpty).joinToString(", ")
}

internal fun SpanStyle.hasHaltFeature(): Boolean = fontFeatureSettings.orEmpty().split(',').any { token ->
    token.trim().substringBefore(' ') == "halt"
}
