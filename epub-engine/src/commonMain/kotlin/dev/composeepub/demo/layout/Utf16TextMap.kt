package dev.composeepub.demo.layout

/** 原布局串与测量串之间的 UTF-16 边界；只记录实际扩展的片段，恒等以 null 表达。 */
internal sealed interface Utf16TextMap {
    val inputLength: Int
    val outputLength: Int
    fun sourceAt(display: Int, ceiling: Boolean = false): Int
    fun displayAt(source: Int): Int
}

private data class Utf16MapSpan(val start: Int, val end: Int, val outputStart: Int, val outputEnd: Int)

private class SegmentedTextMap(
    private val spans: List<Utf16MapSpan>,
    override val inputLength: Int,
    override val outputLength: Int,
) : Utf16TextMap {
    override fun sourceAt(display: Int, ceiling: Boolean): Int {
        val safe = display.coerceIn(0, outputLength)
        val span = spans[spanAt(safe, false)]
        val numerator = (safe - span.outputStart).toLong() * (span.end - span.start)
        val denominator = span.outputEnd - span.outputStart
        return span.start + ((numerator + if (ceiling) denominator - 1 else 0) / denominator).toInt()
    }

    override fun displayAt(source: Int): Int {
        val safe = source.coerceIn(0, inputLength)
        val span = spans[spanAt(safe, true)]
        if (span.start == span.end) return span.outputStart
        return span.outputStart + ((safe - span.start).toLong() * (span.outputEnd - span.outputStart) /
            (span.end - span.start)).toInt()
    }

    private fun spanAt(offset: Int, input: Boolean): Int {
        var low = 0
        var high = spans.lastIndex
        while (low < high) {
            val middle = (low + high) ushr 1
            val end = if (input) spans[middle].end else spans[middle].outputEnd
            if (end < offset) low = middle + 1 else high = middle
        }
        return low
    }
}

private class ChainedTextMap(private val first: Utf16TextMap, private val next: Utf16TextMap) : Utf16TextMap {
    override val inputLength get() = first.inputLength
    override val outputLength get() = next.outputLength
    override fun sourceAt(display: Int, ceiling: Boolean): Int = first.sourceAt(next.sourceAt(display, ceiling), ceiling)
    override fun displayAt(source: Int): Int = next.displayAt(first.displayAt(source))
}

private class TextMapWindow(
    private val parent: Utf16TextMap,
    private val start: Int,
    private val outputStart: Int,
    override val inputLength: Int,
    override val outputLength: Int,
) : Utf16TextMap {
    override fun sourceAt(display: Int, ceiling: Boolean): Int =
        (parent.sourceAt(outputStart + display.coerceIn(0, outputLength), ceiling) - start).coerceIn(0, inputLength)
    override fun displayAt(source: Int): Int =
        (parent.displayAt(start + source.coerceIn(0, inputLength)) - outputStart).coerceIn(0, outputLength)
}

internal fun Utf16TextMap.window(start: Int, end: Int): Utf16TextMap? {
    val inputStart = sourceAt(start)
    val length = sourceAt(end, ceiling = true) - inputStart
    // 混合 SHY 替换与自动插点的等长窗口也可能含重复和跳跃边界，不能按总长抹掉映射。
    val identity = length == end - start && (start..end).all { sourceAt(it) == inputStart + it - start }
    return if (identity) null else TextMapWindow(this, inputStart, start, length, end - start)
}

internal fun composeTextMaps(first: Utf16TextMap?, next: Utf16TextMap?): Utf16TextMap? = when {
    first == null -> next
    next == null -> first
    else -> ChainedTextMap(first, next)
}

internal class Utf16TextMapBuilder {
    private var spans: MutableList<Utf16MapSpan>? = null
    private var input = 0
    private var output = 0

    fun add(inputLength: Int, outputLength: Int) {
        if (inputLength == 0 && outputLength == 0) return
        if (spans == null && inputLength != outputLength) {
            spans = mutableListOf<Utf16MapSpan>().apply {
                if (input > 0) add(Utf16MapSpan(0, input, 0, output))
            }
        }
        spans?.let { values ->
            val previous = values.lastOrNull()
            if (previous != null && previous.end - previous.start == previous.outputEnd - previous.outputStart &&
                inputLength == outputLength
            ) values[values.lastIndex] = previous.copy(end = input + inputLength, outputEnd = output + outputLength)
            else values += Utf16MapSpan(input, input + inputLength, output, output + outputLength)
        }
        input += inputLength
        output += outputLength
    }

    fun build(): Utf16TextMap? = spans?.let { SegmentedTextMap(it.toList(), input, output) }
}
