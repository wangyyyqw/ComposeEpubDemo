package dev.composeepub.demo.layout

/** 纯正文 automatic 专用的强制 LF 计划，保持 frozen Flutter 的逐行、整词测量合同。 */
internal fun pureAutomaticHyphenPlan(
    text: String,
    width: Float,
    firstLineWidth: Float,
    hyphenAdvance: Float,
    measureText: (String) -> Float,
    checkCancellation: () -> Unit,
): SoftHyphenPlan {
    if (!width.isFinite() || width <= hyphenAdvance) return SoftHyphenPlan(text)
    val breaks = linkedMapOf<Int, Boolean>()
    var lineStart = 0
    var firstLine = true
    while (lineStart < text.length) {
        checkCancellation()
        val available = if (firstLine) firstLineWidth else width
        val (breakAt, hyphenated, nextLine) = nextAutoHyphenLine(
            text, lineStart, available, hyphenAdvance, measureText, checkCancellation,
        )
        when {
            breakAt != null && breakAt > lineStart -> {
                breaks[breakAt] = hyphenated
                lineStart = if (hyphenated) breakAt else nextLine ?: breakAt
            }
            nextLine != null && nextLine > lineStart -> lineStart = nextLine
            else -> break
        }
        firstLine = false
    }
    if (breaks.isEmpty()) return SoftHyphenPlan(text)

    val display = StringBuilder(text.length + breaks.size)
    val offsets = ArrayList<Int>(text.length + breaks.size + 1).apply { add(0) }
    val points = mutableSetOf<Int>()
    var index = 0
    while (index < text.length) {
        checkCancellation()
        val hyphenated = breaks[index]
        if (hyphenated != null) {
            display.append('\n')
            offsets += index
            if (hyphenated) points += display.lastIndex
            else {
                index = skipHorizontalSpaces(text, index + 1)
                continue
            }
        }
        display.append(text[index])
        offsets += index + 1
        index++
    }
    val mapped = offsets.indices.any { offsets[it] != it }
    return SoftHyphenPlan(
        text = display.toString(), points = points,
        map = if (mapped) SoftBreakTextMap(offsets.toIntArray(), text.length) else null,
        forcedAutomatic = true,
    )
}

/** `(断点, 断词标记, 下一自然行起点)`；最早音节放不下时保留原生溢出。 */
private fun nextAutoHyphenLine(
    text: String,
    lineStart: Int,
    width: Float,
    hyphenAdvance: Float,
    measureText: (String) -> Float,
    checkCancellation: () -> Unit,
): Triple<Int?, Boolean, Int?> {
    var cursor = lineStart
    var lastSafeEnd: Int? = null
    while (cursor < text.length) {
        checkCancellation()
        val code = text[cursor].code
        if (code == 0x0A || code == 0x0D) return Triple(null, false, afterLineBreak(text, cursor))
        if (code.isHorizontalSpace()) {
            cursor++
            continue
        }
        val wordStart = cursor
        while (cursor < text.length && !text[cursor].code.isAsciiWhitespace()) {
            checkCancellation()
            cursor++
        }
        val wordEnd = cursor
        if (measureText(text.substring(lineStart, wordEnd)) <= width + 0.5f) {
            lastSafeEnd = wordEnd
            continue
        }
        val hyphenBreak = lastHyphenBreakThatFits(
            text, lineStart, wordStart, wordEnd, width, hyphenAdvance, measureText, checkCancellation,
        )
        if (hyphenBreak != null) return Triple(hyphenBreak, true, hyphenBreak)
        if (lastSafeEnd != null) return Triple(lastSafeEnd, false, skipHorizontalSpaces(text, lastSafeEnd))
        return Triple(null, false, null)
    }
    return Triple(null, false, null)
}

private fun lastHyphenBreakThatFits(
    text: String,
    lineStart: Int,
    wordStart: Int,
    wordEnd: Int,
    width: Float,
    hyphenAdvance: Float,
    measureText: (String) -> Float,
    checkCancellation: () -> Unit,
): Int? {
    var fullWordStart = wordStart
    if (wordStart == lineStart && lineStart > 0) {
        while (fullWordStart > 0 && text[fullWordStart - 1].isFrozenLatinToken()) fullWordStart--
    }
    var fullWordEnd = wordEnd
    while (fullWordEnd < text.length && text[fullWordEnd].isFrozenLatinToken()) fullWordEnd++
    val offsets = EnUsHyphenator.breakOffsets(text.substring(fullWordStart, fullWordEnd), checkCancellation)
    var best: Int? = null
    for (offset in offsets) {
        checkCancellation()
        val point = fullWordStart + offset
        if (point <= lineStart || point >= fullWordEnd) continue
        if (measureText(text.substring(lineStart, point)) + hyphenAdvance <= width + 0.5f) best = point
    }
    return best
}

private fun skipHorizontalSpaces(text: String, from: Int): Int {
    var index = from
    while (index < text.length && text[index].code.isHorizontalSpace()) index++
    return index
}

private fun afterLineBreak(text: String, index: Int): Int =
    if (text[index] == '\r' && text.getOrNull(index + 1) == '\n') index + 2 else index + 1

private fun Int.isAsciiWhitespace(): Boolean = this == 0x20 || this == 0x09 || this == 0x0A || this == 0x0D || this == 0x0C

private fun Int.isHorizontalSpace(): Boolean = this == 0x20 || this == 0x09 || this == 0x0C

private fun Char.isFrozenLatinToken(): Boolean = this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9' ||
    this == '\'' || this == '\u2019'
