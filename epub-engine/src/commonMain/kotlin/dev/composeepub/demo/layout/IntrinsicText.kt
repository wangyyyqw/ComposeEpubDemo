package dev.composeepub.demo.layout

import androidx.compose.ui.text.AnnotatedString
import dev.composeepub.demo.css.CssLineBreak
import dev.composeepub.demo.css.CssOverflowWrap
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssWordBreak

internal data class IntrinsicText(
    val text: AnnotatedString,
    val images: List<InlineImage>,
    val boxes: List<InlineBox>,
    val styles: List<AnnotatedString.Range<InlineStyle>>,
    val rubies: List<InlineRuby>,
)

/** 表格保留独立 rune 近似；通用内在宽按字簇与冻结额外断点准备测量副本。 */
internal fun InlineParagraph.minContentText(
    css: CssStyle, table: Boolean, checkCancellation: () -> Unit, hyphenPoints: Set<Int> = emptySet(),
): IntrinsicText {
    return if (table) tableMinContentText(css, checkCancellation, hyphenPoints)
    else intrinsicBreakText(css, checkCancellation, hyphenPoints)
}

private fun InlineParagraph.tableMinContentText(
    css: CssStyle, checkCancellation: () -> Unit, hyphenPoints: Set<Int>,
): IntrinsicText {
    val source = text.text
    val builder = IntrinsicTextBuilder(this, checkCancellation)
    val anywhere = css.wordBreak == CssWordBreak.BreakAll || css.overflowWrap == CssOverflowWrap.Anywhere
    var offset = 0
    var previousAtomic = false
    while (offset < source.length) {
        checkCancellation()
        val end = if (source[offset].isHighSurrogate() && source.getOrNull(offset + 1)?.isLowSurrogate() == true) offset + 2 else offset + 1
        val code = if (end - offset == 2) {
            0x10000 + ((source[offset].code - 0xD800) shl 10) + source[offset + 1].code - 0xDC00
        } else source[offset].code
        if (offset in hyphenPoints) {
            builder.hyphen(offset, end)
            previousAtomic = false
            offset = end
            continue
        }
        val space = code == 0x20 || code == 0x09 || code == 0x0A || code == 0x0D
        val atomic = anywhere || code.isTableIntrinsicCjk() || code == 0xFFFC
        builder.append(offset, end, space || previousAtomic || atomic, space)
        previousAtomic = atomic
        offset = end
    }
    return builder.build()
}

private fun InlineParagraph.intrinsicBreakText(
    css: CssStyle, checkCancellation: () -> Unit, hyphenPoints: Set<Int>,
): IntrinsicText {
    val source = text.text
    val builder = IntrinsicTextBuilder(this, checkCancellation)
    val anywhere = css.wordBreak == CssWordBreak.BreakAll || css.overflowWrap == CssOverflowWrap.Anywhere ||
        css.lineBreak == CssLineBreak.Anywhere
    val boundaries = justifyGraphemeBoundaries(source, checkCancellation)
    var previous = ""
    for ((start, end) in boundaries.zipWithNext()) {
        checkCancellation()
        val cluster = source.substring(start, end)
        if (start in hyphenPoints) {
            builder.hyphen(start, end)
            previous = cluster
            continue
        }
        val space = cluster.all { it == ' ' || it == '\t' || it == '\n' || it == '\r' }
        val extra = previous.isNotEmpty() && previous.isNotBlank() && !cluster.isBlank() &&
            previous != "\u200B" && cluster != "\u200B" && (anywhere ||
            css.wordBreak != CssWordBreak.KeepAll && previous != "\u2060" && cluster != "\u2060" &&
                previous !in intrinsicOpening && cluster !in intrinsicProhibitedStart &&
                (previous.justifyCodePointAt(previous.lastScalarStart()).isGenericIntrinsicCjk() ||
                    cluster.justifyCodePointAt(0).isGenericIntrinsicCjk()))
        // 自然连字符仍提供断点；含 SOLIDUS 的完整 ASCII token 保持原守卫。
        val hyphen = previous == "-" && !anywhere && !source.guardedSlashTokenAt(start)
        builder.append(start, end, extra || hyphen || space || cluster == "\u200B", space || cluster == "\u200B")
        previous = cluster
    }
    return builder.build()
}

private class IntrinsicTextBuilder(private val paragraph: InlineParagraph, private val checkCancellation: () -> Unit) {
    private val measured = StringBuilder()
    private val offsets = IntArray(paragraph.text.length + 1)

    fun append(start: Int, end: Int, breakBefore: Boolean, space: Boolean) {
        if (breakBefore && measured.isNotEmpty() && measured.last() != '\n') measured.append('\n')
        val output = measured.length
        if (!space) measured.append(paragraph.text.text, start, end)
        for (index in start..end) offsets[index] = output + if (space) 0 else index - start
    }

    fun hyphen(start: Int, end: Int) {
        offsets[start] = measured.length
        measured.append('\u2010').append('\n')
        offsets[end] = measured.length
    }

    fun build(): IntrinsicText {
        return IntrinsicText(AnnotatedString(measured.toString(), mappedRanges(paragraph.text.spanStyles)),
            paragraph.images.map { checkCancellation(); it.copy(layoutOffset = offsets[it.layoutOffset]) },
            paragraph.boxes.map { checkCancellation(); it.copy(layoutOffset = offsets[it.layoutOffset]) },
            mappedRanges(paragraph.styles),
            paragraph.rubies.mapNotNull { ruby ->
                checkCancellation()
                val start = offsets[ruby.start]
                val end = offsets[ruby.end]
                if (start < end) ruby.copy(start = start, end = end) else null
            })
    }

    private fun <T> mappedRanges(ranges: List<AnnotatedString.Range<T>>): List<AnnotatedString.Range<T>> =
        ranges.mapNotNull { range ->
            checkCancellation()
            val start = offsets[range.start]
            val end = offsets[range.end]
            if (start < end) AnnotatedString.Range(range.item, start, end, range.tag) else null
        }
}

private fun String.lastScalarStart(): Int = if (last().isLowSurrogate() &&
    getOrNull(lastIndex - 1)?.isHighSurrogate() == true) length - 2 else lastIndex

private fun String.guardedSlashTokenAt(offset: Int): Boolean {
    var start = offset
    var end = offset
    while (start > 0 && this[start - 1].code in 0x21..0x7E) start--
    while (end < length && this[end].code in 0x21..0x7E) end++
    return (start until end).any { this[it] == '/' }
}

private val intrinsicOpening = setOf("「", "『", "（", "《", "【", "〈")
private val intrinsicProhibitedStart = setOf("，", "。", "、", "；", "：", "」", "』", "）", "》", "】", "〉", "！", "？", "…")

private fun Int.isGenericIntrinsicCjk(): Boolean = this in 0x4E00..0x9FFF || this in 0x3400..0x4DBF ||
    this in 0xF900..0xFAFF || this in 0x20000..0x2FA1F || this in 0x3000..0x30FF ||
    this in 0xAC00..0xD7AF || this in 0xFF00..0xFFEF

// 与冻结 ChapterTextMeasurer 的表格 min-content 分段范围一致；非 CJK 脚本保留完整词形。
private fun Int.isTableIntrinsicCjk(): Boolean = this in 0x2E80..0x303F || this in 0x3040..0x30FF ||
    this in 0x3400..0x4DBF || this in 0x4E00..0x9FFF || this in 0xAC00..0xD7AF ||
    this in 0xF900..0xFAFF || this in 0xFF00..0xFFEF || this in 0x1F000..0x1FAFF
