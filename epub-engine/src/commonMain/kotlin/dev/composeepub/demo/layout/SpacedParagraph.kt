package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import kotlin.math.ceil

internal data class SpacedLine(
    val start: Int,
    val end: Int,
    val layout: TextLayoutResult,
    val spacing: LineSpacing,
    val bounds: Rect,
    val indent: Float,
) {
    val width: Float get() = bounds.width
}

internal data class SpacedParagraphInput(
    val text: AnnotatedString,
    val native: TextLayoutInput,
    val width: Float,
    val firstLine: Boolean,
    val autospace: Map<Int, Float>,
    val quoteBreaks: List<Int> = emptyList(),
    val indentLimit: Int? = null,
)

/** 墨屿只用前 32 个 UTF-16 码元探测缩进首行，排得下才倍增。整段塑形可能提前拆开超宽词。 */
internal fun TextLayoutResult.indentWordProbeLimit(checkCancellation: () -> Unit): Int? {
    if (!layoutInput.softWrap || lineCount < 2 || layoutInput.placeholders.isNotEmpty() ||
        (layoutInput.style.textIndent?.firstLine?.value ?: 0f) == 0f) return null
    val text = layoutInput.text.text
    val end = getLineEnd(0, visibleEnd = false)
    var limit = 32
    while (limit <= end && limit < text.length) limit *= 2
    if (limit >= text.length || end <= 0 || !text[end - 1].isWordPart() || !text[end].isWordPart()) return null
    return limit.takeIf { text.canMoveWordToNextLine(end, checkCancellation) }
}

// 段首纯长词没有可回退的断点。检查完整词，带连字符的网址和路径也继续按平台拆行。
private fun String.canMoveWordToNextLine(end: Int, checkCancellation: () -> Unit): Boolean {
    var start = end
    while (start > 0 && this[start - 1].isWordPart()) start--
    if (start == 0 && (0 until end).none { this[it] == '-' }) return false
    for (index in start until length) {
        checkCancellation()
        if (!this[index].isWordPart()) break
        if (this[index] == '/') return false
    }
    return true
}

private fun Char.isWordPart(): Boolean = code.isJustifyWordPart() || category == CharCategory.NON_SPACING_MARK

/** 原生单行快路径可能忽略首行缩进，图片占位两侧也可能绕过中文禁则。 */
internal fun TextLayoutResult.needsLineRefit(width: Float): Boolean {
    if (!layoutInput.softWrap || !width.isFinite()) return false
    val indent = layoutInput.style.textIndent?.firstLine?.value ?: 0f
    if (lineCount == 1 && indent > 0f && getLineRight(0) - getLineLeft(0) + indent > width + .01f) return true
    return layoutInput.placeholders.any { slot ->
        val text = layoutInput.text.text
        if (slot.start == 0 || text.getOrNull(slot.end) !in prohibitedLineStart) return@any false
        val line = getLineForOffset(slot.start)
        getLineStart(line) == slot.start || getLineEnd(line) == slot.end
    }
}

/** 平台提供合法断点，单行按实际相邻关系和可回收的行边留白重测。 */
internal class SpacedParagraph(
    private val input: SpacedParagraphInput,
    private val spacing: PunctuationSpacing?,
    private val measurer: TextMeasurer,
    private val checkCancellation: () -> Unit,
) {
    private val text = input.text
    private val style = input.native.style
    private val base = style.toSpanStyle()
    private val lineStyle = style.copy(textIndent = TextIndent.None, textAlign = TextAlign.Left)
    private val width = input.width
    private val wrapping = input.native.softWrap
    private val firstIndent = if (wrapping && width.isFinite()) {
        (style.textIndent?.firstLine?.value ?: 0f).coerceIn(-width, maxOf(0f, width - 1f))
    } else 0f
    private val clusters by lazy { justifyGraphemeBoundaries(text.text, checkCancellation) }
    private data class MeasureKey(val start: Int, val end: Int, val trimEnd: Boolean)
    private data class ProbeSource(
        val start: Int, val end: Int, val text: AnnotatedString, val slots: List<AnnotatedString.Range<Placeholder>>,
    )
    private val measurements = linkedMapOf<MeasureKey, SpacedLine>()
    private var previousProbe: ProbeSource? = null

    fun lines(baseline: TextLayoutResult): List<SpacedLine> {
        val ranges = (0 until baseline.lineCount).map { index ->
            baseline.getLineStart(index) to baseline.getLineEnd(index, visibleEnd = false)
        }
        val result = mutableListOf<SpacedLine>()
        var start = 0
        while (start < text.length) {
            checkCancellation()
            val indent = if (start == 0) firstIndent else 0f
            val available = (width - indent).coerceAtLeast(1f)
            val baselineIndex = ranges.binarySearchBy(start + 1) { it.second }.let { found ->
                if (found >= 0) found else (-found - 1).coerceAtMost(ranges.lastIndex)
            }
            val head = input.indentLimit?.takeIf { start == 0 }
            val limit = if (head != null) nextCluster(head - 1)
                else maxOf(ranges.getOrNull(baselineIndex + 2)?.second ?: text.length, nextCluster(start))
            val end = if (!wrapping) text.text.indexOf('\n', start).takeIf { it >= 0 } ?: text.length
                else keepNoteWithText(start, fit(start, limit, available))
            val consumed = if (text.text.getOrNull(end) == '\n') end + 1 else end
            val measured = measure(start, consumed)
            result += measured.copy(indent = indent)
            start = maxOf(consumed, nextCluster(start))
        }
        return result
    }

    /** 只回退完整字簇，窄行放不下组合时保留平台断点，确保每次前进。 */
    private fun keepNoteWithText(start: Int, end: Int): Int {
        val slot = input.native.placeholders.firstOrNull { it.start == end || it.end == end } ?: return end
        if (text.text.getOrNull(slot.end) !in prohibitedLineStart || slot.start <= start) return end
        var index = clusters.binarySearch(slot.start) - 1
        // 闭引号不能独占下一行，回退到基字；同时避免把开引号留在上一行末尾。
        while (index >= 0 && clusters[index] > start && text[clusters[index]] in prohibitedLineStart) index--
        if (index < 0 || !text[clusters[index]].isAutospaceCjk()) return end
        while (index > 0 && clusters[index] > start && text[clusters[index - 1]] in prohibitedLineEnd) index--
        val previous = clusters[index]
        if (previous <= start) return end
        var until = nextCluster(slot.end)
        while (until < text.length && text[until] in prohibitedLineStart) until = nextCluster(until)
        if (measure(previous, until).width > width + .01f) return end
        return previous
    }

    private fun fit(start: Int, initialLimit: Int, width: Float): Int {
        var limit = initialLimit
        var probe = probe(start, limit, width)
        var end = start + probe.getLineEnd(0, visibleEnd = false)
        while (end >= limit && limit < text.length && text.text.getOrNull(end - 1) != '\n') {
            limit = minOf(text.length, limit + (limit - start).coerceAtLeast(1))
            probe = probe(start, limit, width)
            end = start + probe.getLineEnd(0, visibleEnd = false)
        }
        if (text.text.getOrNull(end - 1) == '\n') end--
        if (end <= start) return if (text.text[start] == '\n') start else nextCluster(start)

        // 行内盒不能插入测量字符。用原始字串重测紧随断点的引号，保留图片与点击坐标。
        val nextQuote = input.quoteBreaks.binarySearch(end + 1).let { if (it < 0) -it - 1 else it }
        val candidate = input.quoteBreaks.getOrNull(nextQuote)
        if (candidate != null && candidate < limit && (end until candidate).none { text[it] == '\n' } &&
            measure(start, candidate).width <= width + .01f) return candidate
        extend(start, end, limit, width)?.let { return it }
        var measuredWidth = measure(start, end).width
        while (measuredWidth > width + .01f && end > start) {
            val narrower = (width - (measuredWidth - width) - .01f).coerceAtLeast(.01f)
            val next = start + probe(start, limit, narrower).getLineEnd(0, visibleEnd = false)
            if (next >= end || next <= start) break
            end = if (text.text.getOrNull(next - 1) == '\n') next - 1 else next
            measuredWidth = measure(start, end).width
        }
        return end
    }

    private fun extend(start: Int, end: Int, limit: Int, width: Float): Int? {
        val extra = spacing?.maxEndReduction ?: return null
        if (extra <= 0f || !width.isFinite() || end >= text.length || text.text[end] == '\n') return null
        val wider = start + probe(start, limit, width + extra).getLineEnd(0, visibleEnd = false)
        for (candidate in wider downTo end + 1) {
            checkCancellation()
            if (!spacing.canTrimEnd(candidate - 1)) continue
            if (measure(start, candidate).width <= width + .01f && legalBoundary(start, candidate, limit)) return candidate
        }
        return null
    }

    /** 用未加行尾调整的同一平台探针确认候选，不能自行拆词或突破禁则。 */
    private fun legalBoundary(start: Int, end: Int, limit: Int): Boolean {
        val source = adjusted(start, end)
        val natural = native(source, slots(start, end), Float.POSITIVE_INFINITY, false)
        val width = natural.spacingWidth() + .01f
        return start + probe(start, limit, width).getLineEnd(0, visibleEnd = false) == end
    }

    private fun probe(start: Int, end: Int, width: Float): TextLayoutResult {
        val previous = previousProbe
        // 同一段源区间会按不同宽度探测断点，字距和占位仍按同一原串生成。
        val source = if (previous != null && previous.start == start && previous.end == end) previous else
            ProbeSource(start, end, adjusted(start, end), slots(start, end)).also { previousProbe = it }
        return native(source.text, source.slots, width, true)
    }

    private fun measure(start: Int, end: Int): SpacedLine {
        val key = MeasureKey(start, end, true)
        measurements[key]?.let { return it }
        val contentEnd = if (end > start && text.text[end - 1] == '\n') end - 1 else end
        val plan = spacing?.range(start, contentEnd, SpacingEdges(isFirst(start), true)) ?: LineSpacing()
        // 硬换行仍保留在来源和最终文字中，单行指标只读取其前一行。
        val source = withoutTrailingAutospace(applyTextSpacing(text.subSequence(start, end), base, plan), start, contentEnd)
        val layout = native(source, slots(start, end), Float.POSITIVE_INFINITY, false)
        // 断行和对齐共用同一个含占位的原生行框。
        val result = SpacedLine(start, end, layout, plan, layout.spacingBounds(checkCancellation), indent = 0f)
        if (measurements.size >= 256) measurements.remove(measurements.keys.first())
        measurements[key] = result
        return result
    }

    private fun adjusted(start: Int, end: Int): AnnotatedString {
        val plan = spacing?.range(start, end, SpacingEdges(isFirst(start), trimEnd = false), trimTrailing = false)
            ?: return text.subSequence(start, end)
        return applyTextSpacing(text.subSequence(start, end), base, plan)
    }

    private fun withoutTrailingAutospace(source: AnnotatedString, start: Int, end: Int): AnnotatedString {
        if (end <= start) return source
        val amount = input.autospace[end - 1] ?: return source
        val local = end - start - 1
        val authored = source.spanStyles.filter { local in it.start until it.end }.fold(base) { result, range -> result.merge(range.item) }
        val current = authored.letterSpacing.takeIf { it.isSp }?.value ?: 0f
        return AnnotatedString.Builder(source).apply {
            addStyle(SpanStyle(letterSpacing = (current - amount).sp), local, local + 1)
        }.toAnnotatedString()
    }

    private fun native(
        source: AnnotatedString, slots: List<AnnotatedString.Range<Placeholder>>, width: Float, wrap: Boolean,
    ): TextLayoutResult {
        checkCancellation()
        val pixels = if (!width.isFinite()) Constraints.Infinity else ceil(width).toInt().coerceAtLeast(1)
        return withTextStyleCache { measurer.measure(
            text = source, style = lineStyle,
            placeholders = slots, overflow = TextOverflow.Visible, softWrap = wrap, maxLines = 1,
            constraints = Constraints(maxWidth = pixels, maxHeight = Constraints.Infinity),
            layoutDirection = LayoutDirection.Ltr, density = input.native.density,
            fontFamilyResolver = input.native.fontFamilyResolver,
            // Compose 的键包含占位区间、尺寸和对齐，可复用单个脚注图标的短行及断点探针。
            skipCache = slots.size > 1 || source.length > 192 || source.spanStyles.size > 16,
        ) }.also { checkCancellation() }
    }

    private fun slots(start: Int, end: Int) = input.native.placeholders.mapNotNull {
        if (it.start < start || it.end > end) null else AnnotatedString.Range(it.item, it.start - start, it.end - start)
    }

    private fun isFirst(start: Int): Boolean = if (start == 0) input.firstLine else text.text[start - 1] == '\n'

    private fun nextCluster(start: Int): Int {
        val found = clusters.binarySearch(start)
        val next = if (found >= 0) found + 1 else -found - 1
        return clusters.getOrNull(next) ?: minOf(text.length, start + 1)
    }
}

internal fun TextLayoutResult.spacingWidth(): Float = spacingBounds {}.width

private fun TextLayoutResult.spacingBounds(checkCancellation: () -> Unit): Rect =
    lineRect(0, 0f, checkCancellation, trimWhitespace = false, usePlaceholders = true)
