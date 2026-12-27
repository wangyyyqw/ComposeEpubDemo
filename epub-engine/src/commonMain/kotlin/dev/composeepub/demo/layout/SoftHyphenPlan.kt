package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssHyphens
import dev.composeepub.demo.css.CssLineBreak
import dev.composeepub.demo.css.CssOverflowWrap
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssWordBreak

/** 冻结 _softBreakSteps 的单次计划；测量副本与行尾标记共享同一边界映射。 */
internal data class SoftHyphenPlan(
    val text: String,
    val points: Set<Int> = emptySet(),
    val map: Utf16TextMap? = null,
    val replaced: Set<Int> = emptySet(),
    val forcedAutomatic: Boolean = false,
    val quoteBreaks: Boolean = false,
) {
    // 原生行末可能包含 ZWSP，也可能停在它之前；两种边界都属于同一断词点。
    fun hyphenated(end: Int): Boolean = end in points || end > 0 && end - 1 in points
}

internal fun softHyphenPlan(
    text: String, css: CssStyle, contentWidth: Float, wordWidth: (String) -> Float, checkCancellation: () -> Unit,
): SoftHyphenPlan {
    val automatic = css.hyphens == CssHyphens.Auto
    val manual = css.hyphens != CssHyphens.None
    val anywhere = css.wordBreak == CssWordBreak.BreakAll || css.overflowWrap == CssOverflowWrap.Anywhere ||
        css.lineBreak == CssLineBreak.Anywhere
    val breakWord = css.overflowWrap == CssOverflowWrap.BreakWord
    if (!automatic && !(manual && '\u00AD' in text) && !anywhere && !breakWord) {
        return chineseQuotePlan(text, css, checkCancellation)
    }
    val breaks = mutableMapOf<Int, Boolean>()
    val forced = mutableSetOf<Int>()
    var content = false
    var offset = 0
    while (offset < text.length) {
        checkCancellation()
        val char = text[offset]
        if (char.isFrozenLatinToken()) {
            val start = offset++
            while (offset < text.length && text[offset].isFrozenLatinToken()) { checkCancellation(); offset++ }
            val word = text.substring(start, offset)
            val long = breakWord && wordWidth(word) > contentWidth
            if (long && !anywhere && content) forced += start
            val positions = when {
                word.length < 4 -> emptyList()
                anywhere || long -> (1 until word.length).toList()
                automatic -> EnUsHyphenator.breakOffsets(word, checkCancellation)
                else -> emptyList()
            }
            for (position in positions) { checkCancellation(); breaks[start + position] = automatic && !anywhere }
            content = true
        } else {
            // 段尾没有后续文字可换行，保留原软连字符的末边界，避免生成额外的可见短横。
            if (char == '\u00AD' && manual && offset < text.lastIndex) breaks[offset] = true
            if (char == '\n' || char == '\r') content = false
            else if (char != ' ' && char != '\t' && char != '\u000C') content = true
            offset++
        }
    }
    if (breaks.isEmpty()) return SoftHyphenPlan(text)
    return buildSoftHyphenPlan(text, breaks, forced, automatic, checkCancellation)
}

/** 部分平台把弯引号两侧一并禁断。只开放中文开引号之前和闭引号之后，测量后还原原文。 */
internal fun chineseQuoteBreaks(text: String, css: CssStyle, checkCancellation: () -> Unit): List<Int> {
    if (css.wordBreak != CssWordBreak.Normal || css.whiteSpace != dev.composeepub.demo.css.CssWhiteSpace.Normal ||
        css.writingMode != dev.composeepub.demo.css.CssWritingMode.HorizontalTb ||
        css.direction != dev.composeepub.demo.css.CssDirection.Ltr || css.lineBreak == CssLineBreak.Anywhere ||
        text.none { it in "“”‘’" }) return emptyList()
    val breaks = mutableListOf<Int>()
    for (index in 1 until text.length) {
        checkCancellation()
        val left = text[index - 1]
        val right = text[index]
        if (right in "“‘" && (left in "：，。！？；" || left.isAutospaceCjk()) ||
            left in "”’" && right.isAutospaceCjk()) breaks += index
    }
    return breaks
}

private fun chineseQuotePlan(text: String, css: CssStyle, checkCancellation: () -> Unit): SoftHyphenPlan {
    val breaks = chineseQuoteBreaks(text, css, checkCancellation).associateWith { false }
    if (breaks.isEmpty()) return SoftHyphenPlan(text)
    return buildSoftHyphenPlan(text, breaks, emptySet(), false, checkCancellation).copy(quoteBreaks = true)
}

private fun buildSoftHyphenPlan(
    text: String, breaks: Map<Int, Boolean>, forced: Set<Int>, preserveEqualLengthMap: Boolean,
    checkCancellation: () -> Unit,
): SoftHyphenPlan {
    val display = StringBuilder()
    val offsets = mutableListOf(0)
    val points = mutableSetOf<Int>()
    val replaced = mutableSetOf<Int>()
    for (index in text.indices) {
        checkCancellation()
        if (index in forced) { display.append('\n'); offsets += index }
        if (index in breaks) {
            display.append('\u200B'); offsets += index
            if (breaks[index] == true) points += display.lastIndex
            if (text[index] == '\u00AD') { replaced += display.lastIndex; continue }
        }
        display.append(text[index]); offsets += index + 1
    }
    val identity = offsets.indices.all { offsets[it] == it }
    if (identity) return SoftHyphenPlan(text)
    // generic auto 的等长 SHY→ZWSP 替换也有重复/跳跃边界；冻结 manual 专分支保留既有合同。
    val map = if (display.length == text.length && !preserveEqualLengthMap) null
        else SoftBreakTextMap(offsets.toIntArray(), text.length)
    return SoftHyphenPlan(display.toString(), points, map, replaced)
}

private fun Char.isFrozenLatinToken(): Boolean = this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9' ||
    this == '\'' || this == '\u2019'

/** 冻结 offsets 的精确单调边界；SHY 与插点混合时不能用均匀比例代替。 */
internal class SoftBreakTextMap(private val offsets: IntArray, override val inputLength: Int) : Utf16TextMap {
    override val outputLength get() = offsets.lastIndex
    override fun sourceAt(display: Int, ceiling: Boolean): Int = offsets[display.coerceIn(0, outputLength)]
    override fun displayAt(source: Int): Int {
        val target = source.coerceIn(0, inputLength)
        var low = 0
        var high = offsets.lastIndex
        while (low < high) {
            val middle = (low + high) ushr 1
            if (offsets[middle] < target) low = middle + 1 else high = middle
        }
        return low
    }
}
