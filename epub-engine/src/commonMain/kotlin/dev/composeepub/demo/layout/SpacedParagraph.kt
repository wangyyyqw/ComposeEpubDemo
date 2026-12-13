package dev.composeepub.demo.layout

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
    val indent: Float,
)

internal data class SpacedParagraphInput(
    val text: AnnotatedString,
    val native: TextLayoutInput,
    val width: Float,
    val firstLine: Boolean,
    val autospace: Map<Int, Float>,
)

/** 平台提供合法断点，单行按实际相邻关系和可回收的行边留白重测。 */
internal class SpacedParagraph(
    private val input: SpacedParagraphInput,
    private val spacing: PunctuationSpacing,
    private val measurer: TextMeasurer,
    private val checkCancellation: () -> Unit,
) {
    private val text = input.text
    private val style = input.native.style
    private val base = style.toSpanStyle()
    private val width = input.width
    private val wrapping = input.native.softWrap
    private val firstIndent = if (wrapping && width.isFinite()) {
        (style.textIndent?.firstLine?.value ?: 0f).coerceIn(-width, maxOf(0f, width - 1f))
    } else 0f
    private val clusters by lazy { justifyGraphemeBoundaries(text.text, checkCancellation) }
    private data class MeasureKey(val start: Int, val end: Int, val trimEnd: Boolean)
    private val measurements = linkedMapOf<MeasureKey, SpacedLine>()

    fun lines(baseline: TextLayoutResult): List<SpacedLine>? {
        if (!spacing.hasAdjustments && !spacing.hasEdgeAdjustments) return null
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
            var limit = ranges.getOrNull(baselineIndex + 2)?.second ?: text.length
            limit = maxOf(limit, nextCluster(start))
            val end = if (!wrapping) text.text.indexOf('\n', start).takeIf { it >= 0 } ?: text.length
                else fit(start, limit, available)
            val consumed = if (text.text.getOrNull(end) == '\n') end + 1 else end
            val measured = measure(start, consumed)
            result += measured.copy(indent = indent)
            start = maxOf(consumed, nextCluster(start))
        }
        return result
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

        extend(start, end, limit, width)?.let { return it }
        var measured = measure(start, end)
        while (measured.layout.spacingWidth() > width + .01f && end > start) {
            val narrower = (width - (measured.layout.spacingWidth() - width) - .01f).coerceAtLeast(.01f)
            val next = start + probe(start, limit, narrower).getLineEnd(0, visibleEnd = false)
            if (next >= end || next <= start) break
            end = if (text.text.getOrNull(next - 1) == '\n') next - 1 else next
            measured = measure(start, end)
        }
        return end
    }

    private fun extend(start: Int, end: Int, limit: Int, width: Float): Int? {
        val extra = spacing.maxEndReduction
        if (extra <= 0f || !width.isFinite() || end >= text.length || text.text[end] == '\n') return null
        val wider = start + probe(start, limit, width + extra).getLineEnd(0, visibleEnd = false)
        for (candidate in wider downTo end + 1) {
            checkCancellation()
            if (!spacing.canTrimEnd(candidate - 1)) continue
            val measured = measure(start, candidate)
            if (measured.layout.spacingWidth() <= width + .01f && legalBoundary(start, candidate, limit)) return candidate
        }
        return null
    }

    /** 用未加行尾调整的同一平台探针确认候选，不能自行拆词或突破禁则。 */
    private fun legalBoundary(start: Int, end: Int, limit: Int): Boolean {
        val source = adjusted(start, end, trimEnd = false, trimTrailing = false)
        val natural = native(source, slots(start, end), Float.POSITIVE_INFINITY, false)
        val width = natural.spacingWidth() + .01f
        return start + probe(start, limit, width).getLineEnd(0, visibleEnd = false) == end
    }

    private fun probe(start: Int, end: Int, width: Float): TextLayoutResult = native(
        adjusted(start, end, trimEnd = false, trimTrailing = false), slots(start, end), width, true,
    )

    private fun measure(start: Int, end: Int): SpacedLine {
        val key = MeasureKey(start, end, true)
        measurements[key]?.let { return it }
        val contentEnd = if (end > start && text.text[end - 1] == '\n') end - 1 else end
        val plan = spacing.range(start, contentEnd, SpacingEdges(isFirst(start), true))
        // 硬换行仍保留在来源和最终文字中，单行指标只读取其前一行。
        val source = withoutTrailingAutospace(applyTextSpacing(text.subSequence(start, end), base, plan), start, contentEnd)
        val layout = native(source, slots(start, end), Float.POSITIVE_INFINITY, false)
        val result = SpacedLine(start, end, layout, plan, 0f)
        if (measurements.size >= 256) measurements.remove(measurements.keys.first())
        measurements[key] = result
        return result
    }

    private fun adjusted(start: Int, end: Int, trimEnd: Boolean, trimTrailing: Boolean): AnnotatedString {
        val plan = spacing.range(start, end, SpacingEdges(isFirst(start), trimEnd), trimTrailing)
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
        return measurer.measure(
            text = source, style = style.copy(textIndent = TextIndent.None, textAlign = TextAlign.Left),
            placeholders = slots, overflow = TextOverflow.Visible, softWrap = wrap, maxLines = 1,
            constraints = Constraints(maxWidth = pixels, maxHeight = Constraints.Infinity),
            layoutDirection = LayoutDirection.Ltr, density = input.native.density,
            fontFamilyResolver = input.native.fontFamilyResolver,
            // 仅复用短行及断点探针。图片、过长行及多跨度输入仍按原路径独立测量。
            skipCache = slots.isNotEmpty() || source.length > 192 || source.spanStyles.size > 16,
        ).also { checkCancellation() }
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

internal fun TextLayoutResult.spacingWidth(): Float = lineRect(
    0, 0f, trimWhitespace = false, usePlaceholders = true, checkCancellation = {},
).width
