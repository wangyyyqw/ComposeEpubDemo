package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssHyphens
import dev.composeepub.demo.css.CssLineBreak
import dev.composeepub.demo.css.CssOverflowWrap
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssWhiteSpace
import dev.composeepub.demo.css.CssWordBreak
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.epub.EpubElement

/** 冻结 _softBreakSteps 的单次计划；测量副本与行尾标记共享同一边界映射。 */
internal data class SoftHyphenPlan(
    val text: String,
    val points: Set<Int> = emptySet(),
    val map: Utf16TextMap? = null,
    val replaced: Set<Int> = emptySet(),
    val forcedAutomatic: Boolean = false,
    val restoreBreakText: Boolean = false,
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
    return buildSoftHyphenPlan(text, breaks, emptySet(), false, checkCancellation).copy(restoreBreakText = true)
}

/** CSS Text §5.3：中文、日文的 normal/loose 可在波浪线及片假名双连字符之前断行。 */
internal fun SoftHyphenPlan.withCjkHyphenBreaks(
    paragraph: InlineParagraph, css: CssStyle, root: EpubElement?, checkCancellation: () -> Unit,
): SoftHyphenPlan {
    if (css.lineBreak != CssLineBreak.Normal && css.lineBreak != CssLineBreak.Loose ||
        css.wordBreak != CssWordBreak.Normal || css.whiteSpace == CssWhiteSpace.Pre || css.whiteSpace == CssWhiteSpace.NoWrap ||
        css.writingMode != CssWritingMode.HorizontalTb || paragraph.images.isNotEmpty() || paragraph.boxes.isNotEmpty()
    ) return this
    var offset = text.indexOfAny(cjkHyphenMarks, startIndex = 1)
    if (offset < 0) return this
    val breaks = mutableMapOf<Int, Boolean>()
    while (offset >= 0) {
        checkCancellation()
        val source = map?.sourceAt(offset) ?: offset
        val previous = text[offset - 1]
        if ((previous.isLetterOrDigit() || previous.isLowSurrogate()) && paragraph.cjkWritingSystem(source, root)) {
            breaks[offset] = false
        }
        offset = text.indexOfAny(cjkHyphenMarks, startIndex = offset + 1)
    }
    if (breaks.isEmpty()) return this
    val inserted = buildSoftHyphenPlan(text, breaks, emptySet(), false, checkCancellation)
    val extra = checkNotNull(inserted.map)
    return copy(text = inserted.text, map = composeTextMaps(map, extra), restoreBreakText = true,
        points = points.mapTo(mutableSetOf()) { extra.displayAt(it + 1) - 1 },
        replaced = replaced.mapTo(mutableSetOf()) { extra.displayAt(it + 1) - 1 })
}

private val cjkHyphenMarks = charArrayOf('〜', '゠')

private fun InlineParagraph.cjkWritingSystem(offset: Int, root: EpubElement?): Boolean {
    val run = sourceRuns.firstOrNull { offset in it.layoutStart until it.layoutEnd }
    var element = root
    var language: String? = null
    for (index in run?.domPath.orEmpty()) {
        val current = element ?: break
        language = current.attributes["xml:lang"] ?: current.attributes["lang"] ?: language
        element = current.children.getOrNull(index) as? EpubElement
    }
    if (language != null) return when (language.substringBefore('-').lowercase()) {
        "zh", "ja" -> true
        else -> false
    }
    // 无声明时据相邻汉字或假名推断，避免改变拉丁和谚文段落的断词。
    val source = text.text
    val before = if (offset >= 2 && source[offset - 1].isLowSurrogate()) offset - 2 else offset - 1
    fun hanOrKana(at: Int): Boolean {
        if (at !in source.indices) return false
        val code = source.justifyCodePointAt(at)
        return code in 0x3400..0x4dbf || code in 0x4e00..0x9fff || code in 0xf900..0xfaff ||
            code in 0x20000..0x323af || code in 0x3041..0x3096 || code in 0x30a1..0x30fa
    }
    return hanOrKana(before) || hanOrKana(offset + 1)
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
