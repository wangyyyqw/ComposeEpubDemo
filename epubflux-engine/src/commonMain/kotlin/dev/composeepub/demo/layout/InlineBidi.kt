package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssDirection

internal class InlineBidiScope(val parent: InlineBidiScope?, direction: CssDirection) {
    val depth: Int = (parent?.depth ?: 0) + 1
    val open = if (direction == CssDirection.Rtl) '\u202B' else '\u202A'
}

internal data class InlineBidiRun(val scope: InlineBidiScope, val start: Int, var end: Int) {
    fun slice(from: Int, until: Int): InlineBidiRun? {
        val first = maxOf(start, from)
        val last = minOf(end, until)
        return if (first < last) copy(start = first - from, end = last - from) else null
    }
}

/** 控制符仅写入测量串。来源映射把它们映回插入点，保留章内 UTF-16、搜索和复制内容。 */
internal fun InlineParagraph.withBidiControls(checkCancellation: () -> Unit): InlineParagraph {
    if (bidiRuns.isEmpty()) return this
    val projection = BidiProjection(text.text)
    for (run in bidiRuns) {
        checkCancellation()
        if (projection.offset < run.start) {
            projection.change(null)
            projection.advance(run.start)
        }
        projection.change(run.scope)
        projection.advance(run.end)
    }
    projection.change(null)
    projection.advance(text.length)
    val expanded = copy(bidiRuns = emptyList(), hasBidiControls = true)
        .mappedDisplay(projection.output.toString(), projection.mapping.build())
    // 替换对象和换行的标记须指向实际布局字符，跳过插入在同一原始边界的控制符。
    return expanded.copy(
        images = expanded.images.mapIndexed { index, image ->
            image.copy(layoutOffset = image.layoutOffset + projection.insertedAt(images[index].layoutOffset))
        },
        boxes = expanded.boxes.mapIndexed { index, box ->
            box.copy(layoutOffset = box.layoutOffset + projection.insertedAt(boxes[index].layoutOffset))
        },
        sourceMarkers = expanded.sourceMarkers.mapIndexed { index, marker ->
            marker.copy(layoutOffset = marker.layoutOffset + projection.insertedAt(sourceMarkers[index].layoutOffset))
        },
    )
}

private class BidiProjection(private val text: String) {
    val output = StringBuilder()
    val mapping = Utf16TextMapBuilder()
    var offset = 0
        private set
    private var current: InlineBidiScope? = null
    private val inserted = mutableMapOf<Int, Int>()

    fun insertedAt(offset: Int): Int = inserted[offset] ?: 0

    fun advance(end: Int) {
        output.append(text, offset, end)
        mapping.add(end - offset, end - offset)
        offset = end
    }

    fun change(target: InlineBidiScope?) {
        if (target === current) return
        val start = output.length
        val opening = StringBuilder()
        var from = current
        var to = target
        while (from !== to) {
            val fromDepth = from?.depth ?: 0
            val toDepth = to?.depth ?: 0
            if (from != null && fromDepth >= toDepth) {
                output.append('\u202C')
                from = from.parent
            }
            if (to != null && toDepth >= fromDepth) {
                opening.append(to.open)
                to = to.parent
            }
        }
        output.append(opening.reverse())
        val count = output.length - start
        inserted[offset] = count
        mapping.add(0, count)
        current = target
    }
}
