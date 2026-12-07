package dev.composeepub.demo.layout

import androidx.compose.ui.text.AnnotatedString

internal data class IntrinsicText(val text: AnnotatedString, val images: List<InlineImage>, val boxes: List<InlineBox>)

/** 表格与收缩浮动的测量副本：西文词保持完整，CJK 与替换图各自提供最小宽。 */
internal fun InlineParagraph.minContentText(checkCancellation: () -> Unit): IntrinsicText {
    val source = text.text
    val measured = StringBuilder()
    val offsets = IntArray(source.length + 1)
    var offset = 0
    var previousAtomic = false
    while (offset < source.length) {
        checkCancellation()
        val end = if (source[offset].isHighSurrogate() && source.getOrNull(offset + 1)?.isLowSurrogate() == true) offset + 2 else offset + 1
        val code = if (end - offset == 2) {
            0x10000 + ((source[offset].code - 0xD800) shl 10) + source[offset + 1].code - 0xDC00
        } else source[offset].code
        val space = code == 0x20 || code == 0x09 || code == 0x0A || code == 0x0D
        val atomic = code.isIntrinsicCjk() || code == 0xFFFC
        val continuation = source[offset].category in intrinsicCombiningCategories || code in 0xE0100..0xE01EF
        if (measured.isNotEmpty() && measured.last() != '\n' &&
            (space || !continuation && (previousAtomic || atomic))
        ) measured.append('\n')
        val start = measured.length
        if (!space) measured.append(source, offset, end)
        for (index in offset..end) offsets[index] = start + if (space) 0 else index - offset
        previousAtomic = atomic || continuation && previousAtomic
        offset = end
    }
    val spans = text.spanStyles.mapNotNull { range ->
        checkCancellation()
        val start = offsets[range.start]
        val end = offsets[range.end]
        if (start < end) AnnotatedString.Range(range.item, start, end) else null
    }
    return IntrinsicText(
        AnnotatedString(measured.toString(), spans),
        images.map { checkCancellation(); it.copy(layoutOffset = offsets[it.layoutOffset]) },
        boxes.map { checkCancellation(); it.copy(layoutOffset = offsets[it.layoutOffset]) },
    )
}

private val intrinsicCombiningCategories = setOf(
    CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK,
)

// 与冻结 ChapterTextMeasurer 的表格 min-content 分段范围一致；非 CJK 脚本保留完整词形。
private fun Int.isIntrinsicCjk(): Boolean = this in 0x2E80..0x303F || this in 0x3040..0x30FF ||
    this in 0x3400..0x4DBF || this in 0x4E00..0x9FFF || this in 0xAC00..0xD7AF ||
    this in 0xF900..0xFAFF || this in 0xFF00..0xFFEF || this in 0x1F000..0x1FAFF
