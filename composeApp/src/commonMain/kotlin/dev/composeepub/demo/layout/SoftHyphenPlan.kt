package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssHyphens

/** 冻结 Flutter 9da4dc2 的手动分支：只等长替换 SHY，原文与 UTF-16 边界不变。 */
internal data class SoftHyphenPlan(val text: String, val points: Set<Int> = emptySet()) {
    // 原生行末可能包含 ZWSP，也可能停在它之前；两种边界都属于同一断词点。
    fun hyphenated(end: Int): Boolean = end in points || end > 0 && end - 1 in points
}

internal fun softHyphenPlan(text: String, mode: CssHyphens, checkCancellation: () -> Unit): SoftHyphenPlan {
    if (mode == CssHyphens.None || '\u00AD' !in text) return SoftHyphenPlan(text)
    val display = StringBuilder(text.length)
    val points = mutableSetOf<Int>()
    for (index in text.indices) {
        checkCancellation()
        if (text[index] == '\u00AD') {
            display.append('\u200B')
            points += index
        } else display.append(text[index])
    }
    // auto 的词表和实际宽度强制断行是独立阶段；这里仅消费它同有的手动 SHY 分支。
    return SoftHyphenPlan(display.toString(), points)
}
