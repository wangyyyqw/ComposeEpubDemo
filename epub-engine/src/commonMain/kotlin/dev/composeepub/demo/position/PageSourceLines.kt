package dev.composeepub.demo.position

import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.translated

/** 复用绘制带保留的真实来源，使重复表头和跨页续格可命中，不再次累计章节原文。 */
internal fun ReaderPage.positionLines(checkCancellation: () -> Unit = {}): List<ReaderLine> {
    checkCancellation()
    if (textSlices.none { it.tableSources.isNotEmpty() }) return if (tableLines.isEmpty()) lines else lines + tableLines
    val result = lines.toMutableList()
    result.addAll(tableLines)
    val existing = result.toHashSet()
    for (slice in textSlices) for (source in slice.tableSources) {
        checkCancellation()
        val line = source.translated(slice.origin - source.layoutOrigin)
        if (!existing.add(line)) continue
        val top = maxOf(line.rect.top, slice.top)
        val bottom = minOf(line.rect.bottom, slice.bottom)
        if (bottom <= top) continue
        result += line.copy(rect = line.rect.copy(top = top, bottom = bottom), paintGroupId = slice.paintGroupId)
            .withVerticalFragment(line.verticalFragment)
    }
    return result
}
