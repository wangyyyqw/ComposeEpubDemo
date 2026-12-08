package dev.composeepub.demo.layout

import androidx.compose.ui.text.AnnotatedString
import dev.composeepub.demo.css.CssLineBreak
import dev.composeepub.demo.css.CssOverflowWrap
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssWordBreak
import kotlin.math.floor
import kotlin.math.roundToInt

/** 冻结 expandTabs：硬行前缀按实际字宽到达下一个空格制表位，不按字符数猜列。 */
internal fun InlineParagraph.expandedTabs(tabSize: Int, width: (String) -> Float, checkCancellation: () -> Unit): InlineParagraph {
    if (hasAuthoredInlineRuns || boxes.isNotEmpty() || images.isNotEmpty() || '\t' !in text.text) return this
    val space = width(" ")
    if (space <= 0f) return this
    val stop = tabSize * space
    val map = Utf16TextMapBuilder()
    val display = StringBuilder()
    val prefix = StringBuilder()
    for (char in text.text) {
        checkCancellation()
        when (char) {
            '\t' -> {
                val current = width(prefix.toString())
                val next = floor(current / stop + 1e-9) * stop + stop
                val spaces = ((next - current) / space).roundToInt().coerceAtLeast(1)
                repeat(spaces) { display.append(' '); prefix.append(' ') }
                map.add(1, spaces)
            }
            '\n' -> { display.append(char); prefix.clear(); map.add(1, 1) }
            else -> { display.append(char); prefix.append(char); map.add(1, 1) }
        }
    }
    return mappedDisplay(display.toString(), map.build())
}

/** 正式软点保留冻结 token 范围与四码元门槛；行内盒（含图片）整段直通。 */
internal fun InlineParagraph.softBreaks(
    css: CssStyle, contentWidth: Float, wordWidth: (String) -> Float, checkCancellation: () -> Unit,
): InlineParagraph {
    val anywhere = css.wordBreak == CssWordBreak.BreakAll || css.overflowWrap == CssOverflowWrap.Anywhere ||
        css.lineBreak == CssLineBreak.Anywhere
    val breakWord = css.overflowWrap == CssOverflowWrap.BreakWord
    if ((!anywhere && !breakWord) || boxes.isNotEmpty() || images.isNotEmpty()) return this
    val source = text.text
    val breaks = mutableSetOf<Int>()
    val forced = mutableSetOf<Int>()
    var content = false
    var offset = 0
    while (offset < source.length) {
        checkCancellation()
        val char = source[offset]
        if (char.isFrozenLatinToken()) {
            val start = offset++
            while (offset < source.length && source[offset].isFrozenLatinToken()) { checkCancellation(); offset++ }
            val long = breakWord && wordWidth(source.substring(start, offset)) > contentWidth
            if (long && !anywhere && content) forced += start
            if (offset - start >= 4 && (anywhere || long)) for (index in start + 1 until offset) breaks += index
            content = true
        } else {
            if (char == '\n' || char == '\r') content = false
            else if (char != ' ' && char != '\t' && char != '\u000C') content = true
            offset++
        }
    }
    if (breaks.isEmpty()) return this
    val display = StringBuilder()
    val map = Utf16TextMapBuilder()
    for (index in source.indices) {
        checkCancellation()
        if (index in forced) { display.append('\n'); map.add(0, 1) }
        if (index in breaks) { display.append('\u200B'); map.add(0, 1) }
        display.append(source[index]); map.add(1, 1)
    }
    return mappedDisplay(display.toString(), map.build())
}

private fun Char.isFrozenLatinToken(): Boolean = this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9' ||
    this == '\'' || this == '\u2019'

/** 显示文字、样式、对象和来源一起投影，任何增补都不进入 sourceText 或 DOM。 */
internal fun InlineParagraph.mappedDisplay(display: String, map: Utf16TextMap?): InlineParagraph {
    if (map == null) {
        if (display == text.text) return this
        val builder = AnnotatedString.Builder(display)
        text.spanStyles.forEach { builder.addStyle(it.item, it.start, it.end) }
        text.paragraphStyles.forEach { builder.addStyle(it.item, it.start, it.end) }
        text.getStringAnnotations(0, text.length).forEach { builder.addStringAnnotation(it.tag, it.item, it.start, it.end) }
        return copy(text = builder.toAnnotatedString())
    }
    val builder = AnnotatedString.Builder(display)
    text.spanStyles.forEach { builder.addStyle(it.item, map.displayAt(it.start), map.displayAt(it.end)) }
    text.paragraphStyles.forEach { builder.addStyle(it.item, map.displayAt(it.start), map.displayAt(it.end)) }
    text.getStringAnnotations(0, text.length).forEach {
        builder.addStringAnnotation(it.tag, it.item, map.displayAt(it.start), map.displayAt(it.end))
    }
    return copy(
        text = builder.toAnnotatedString(), layoutMap = composeTextMaps(layoutMap, map),
        sourceRuns = sourceRuns.map { run ->
            val start = map.displayAt(run.layoutStart)
            val end = map.displayAt(run.layoutEnd)
            run.copy(layoutStart = start, layoutEnd = end,
                textMap = composeTextMaps(run.textMap, map.window(start, end)),
                aliases = run.aliases.map { it.copy(layoutOffset = map.displayAt(it.layoutOffset)) })
        },
        sourceMarkers = sourceMarkers.map { it.copy(layoutOffset = map.displayAt(it.layoutOffset)) },
        images = images.map { it.copy(layoutOffset = map.displayAt(it.layoutOffset)) },
        boxes = boxes.map { it.copy(layoutOffset = map.displayAt(it.layoutOffset)) },
        styles = styles.map { AnnotatedString.Range(it.item, map.displayAt(it.start), map.displayAt(it.end)) },
        rubies = rubies.map { it.copy(start = map.displayAt(it.start), end = map.displayAt(it.end)) },
    )
}
