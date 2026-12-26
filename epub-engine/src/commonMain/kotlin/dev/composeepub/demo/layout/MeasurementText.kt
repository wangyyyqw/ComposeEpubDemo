package dev.composeepub.demo.layout

import androidx.compose.ui.text.AnnotatedString
import dev.composeepub.demo.css.CssStyle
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
internal fun InlineParagraph.softBreakPlan(
    css: CssStyle, contentWidth: Float, wordWidth: (String) -> Float, checkCancellation: () -> Unit,
): SoftHyphenPlan = if (boxes.isNotEmpty() || images.isNotEmpty()) SoftHyphenPlan(text.text)
    else softHyphenPlan(text.text, css, contentWidth, wordWidth, checkCancellation)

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
                textMap = composeTextMaps(run.textMap, map.sourceRange(run.layoutStart, run.layoutEnd)),
                aliases = run.aliases.map { it.copy(layoutOffset = map.displayAt(it.layoutOffset)) })
        },
        sourceMarkers = sourceMarkers.map { it.copy(layoutOffset = map.displayAt(it.layoutOffset)) },
        images = images.map { it.copy(layoutOffset = map.displayAt(it.layoutOffset)) },
        boxes = boxes.map { it.copy(layoutOffset = map.displayAt(it.layoutOffset)) },
        styles = styles.map { AnnotatedString.Range(it.item, map.displayAt(it.start), map.displayAt(it.end)) },
        rubies = rubies.map { it.copy(start = map.displayAt(it.start), end = map.displayAt(it.end)) },
        bidiRuns = bidiRuns.map { it.copy(start = map.displayAt(it.start), end = map.displayAt(it.end)) },
    )
}

/** 来源 run 的原范围已知；跳过某个边界的混合 SHY 不能把相邻 DOM 码元借入此 run。 */
private fun Utf16TextMap.sourceRange(start: Int, end: Int): Utf16TextMap {
    return SourceRangeTextMap(this, start, end, displayAt(start), displayAt(end))
}

private class SourceRangeTextMap(
    private val parent: Utf16TextMap, private val start: Int, end: Int,
    private val outputStart: Int, outputEnd: Int,
) : Utf16TextMap {
    override val inputLength = end - start
    override val outputLength = outputEnd - outputStart
    override fun sourceAt(display: Int, ceiling: Boolean): Int =
        (parent.sourceAt(outputStart + display.coerceIn(0, outputLength), ceiling) - start).coerceIn(0, inputLength)
    override fun displayAt(source: Int): Int =
        (parent.displayAt(start + source.coerceIn(0, inputLength)) - outputStart).coerceIn(0, outputLength)
}
