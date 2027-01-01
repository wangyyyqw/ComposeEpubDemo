package dev.composeepub.demo.layout

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp

private const val FLOAT_EMOJI = "float-emoji"

/** 浮动文字按整簇预留一个全角字位，实际彩色字形、断行和命中共用同一份排版。 */
internal fun AnnotatedString.withFloatEmojiSpacing(
    style: TextStyle, measurer: TextMeasurer, checkCancellation: () -> Unit,
): AnnotatedString {
    var result: AnnotatedString.Builder? = null
    val boundaries = justifyGraphemeBoundaries(text, checkCancellation)
    for (i in 1 until boundaries.size) {
        val start = boundaries[i - 1]
        val end = boundaries[i]
        if (!text.isEmojiCluster(start, end)) continue
        checkCancellation()
        val cluster = text.substring(start, end)
        val span = spanStyles.asSequence().filter { start in it.start until it.end }
            .fold(style.toSpanStyle()) { base, range -> base.merge(range.item) }
        val native = withTextStyleCache { measurer.measure(
            AnnotatedString(cluster, span.copy(letterSpacing = 0.sp)), style = style,
            softWrap = false, overflow = TextOverflow.Visible, density = cssDensity, layoutDirection = LayoutDirection.Ltr,
        ) }
        val spacing = span.letterSpacing.value + span.fontSize.value - native.lineRect(0, 0f).width
        if (result == null) result = AnnotatedString.Builder(this)
        result.addStyle(SpanStyle(letterSpacing = spacing.sp), start, end)
        result.addStringAnnotation(FLOAT_EMOJI, "", start, end)
    }
    return result?.toAnnotatedString() ?: this
}

/** 只在测量上下沿时改用同字号正文的指标，保留跨度与 UTF-16 坐标。 */
internal fun AnnotatedString.floatMetricText(): AnnotatedString {
    val ranges = getStringAnnotations(FLOAT_EMOJI, 0, length)
    if (ranges.isEmpty()) return this
    val chars = text.toCharArray()
    for (range in ranges) chars.fill('x', range.start, range.end)
    return AnnotatedString(chars.concatToString(), spanStyles, paragraphStyles)
}

internal fun ReaderLine.startsWithFloatEmoji(): Boolean =
    textLayout.layoutInput.text.getStringAnnotations(FLOAT_EMOJI, layoutStart, layoutStart + 1).isNotEmpty()

private fun String.isEmojiCluster(start: Int, end: Int): Boolean {
    val first = justifyCodePointAt(start)
    for (offset in start + 1 until end) when (this[offset]) {
        '\ufe0e' -> return false
        '\ufe0f', '\u20e3' -> return true
    }
    return first >= 0x231a && defaultEmoji.any { first in it }
}

// Unicode 17.0 的 Emoji_Presentation，合并相邻区间。保留默认文本符号的原生字宽。
// https://www.unicode.org/Public/17.0.0/ucd/emoji/emoji-data.txt · © 2025 Unicode®, Inc.
// Unicode License v3 完整声明见 commonMain/resources/licenses/Unicode-3.0.txt。
private val defaultEmoji = listOf(
    0x231a..0x231b, 0x23e9..0x23ec, 0x23f0..0x23f0, 0x23f3..0x23f3, 0x25fd..0x25fe,
    0x2614..0x2615, 0x2648..0x2653, 0x267f..0x267f, 0x2693..0x2693, 0x26a1..0x26a1,
    0x26aa..0x26ab, 0x26bd..0x26be, 0x26c4..0x26c5, 0x26ce..0x26ce, 0x26d4..0x26d4,
    0x26ea..0x26ea, 0x26f2..0x26f3, 0x26f5..0x26f5, 0x26fa..0x26fa, 0x26fd..0x26fd,
    0x2705..0x2705, 0x270a..0x270b, 0x2728..0x2728, 0x274c..0x274c, 0x274e..0x274e,
    0x2753..0x2755, 0x2757..0x2757, 0x2795..0x2797, 0x27b0..0x27b0, 0x27bf..0x27bf,
    0x2b1b..0x2b1c, 0x2b50..0x2b50, 0x2b55..0x2b55, 0x1f004..0x1f004, 0x1f0cf..0x1f0cf,
    0x1f18e..0x1f18e, 0x1f191..0x1f19a, 0x1f1e6..0x1f1ff, 0x1f201..0x1f201, 0x1f21a..0x1f21a,
    0x1f22f..0x1f22f, 0x1f232..0x1f236, 0x1f238..0x1f23a, 0x1f250..0x1f251, 0x1f300..0x1f320,
    0x1f32d..0x1f335, 0x1f337..0x1f37c, 0x1f37e..0x1f393, 0x1f3a0..0x1f3ca, 0x1f3cf..0x1f3d3,
    0x1f3e0..0x1f3f0, 0x1f3f4..0x1f3f4, 0x1f3f8..0x1f43e, 0x1f440..0x1f440, 0x1f442..0x1f4fc,
    0x1f4ff..0x1f53d, 0x1f54b..0x1f54e, 0x1f550..0x1f567, 0x1f57a..0x1f57a, 0x1f595..0x1f596,
    0x1f5a4..0x1f5a4, 0x1f5fb..0x1f64f, 0x1f680..0x1f6c5, 0x1f6cc..0x1f6cc, 0x1f6d0..0x1f6d2,
    0x1f6d5..0x1f6d8, 0x1f6dc..0x1f6df, 0x1f6eb..0x1f6ec, 0x1f6f4..0x1f6fc, 0x1f7e0..0x1f7eb,
    0x1f7f0..0x1f7f0, 0x1f90c..0x1f93a, 0x1f93c..0x1f945, 0x1f947..0x1f9ff, 0x1fa70..0x1fa7c,
    0x1fa80..0x1fa8a, 0x1fa8e..0x1fac6, 0x1fac8..0x1fac8, 0x1facd..0x1fadc, 0x1fadf..0x1faea,
    0x1faef..0x1faf8,
)
