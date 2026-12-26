package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssTextSpacingTrim
import dev.composeepub.demo.css.CssWritingMode
import kotlin.math.max
import kotlin.math.min

private val closingPunctuation = setOf('，', '。', '、', '；', '：', '」', '』', '）', '》', '】', '〉')
internal val prohibitedLineStart = closingPunctuation + setOf('！', '？', '…', '”', '’')
private val openingPunctuation = setOf('「', '『', '（', '《', '【', '〈')
internal val prohibitedLineEnd = openingPunctuation + setOf('“', '‘')
private val compressionPunctuation = closingPunctuation + openingPunctuation
internal val uniformCompressionPunctuation = compressionPunctuation + setOf(
    '！', '？', '“', '”', '‘', '’', '〔', '〕', '［', '］', '｛', '｝',
)

private const val fullWidthRatio = .9f
private const val innerRatio = .2f
private const val edgeRatio = .4f

/** 段内只测一次字形，每行按实际来源区间应用对应的调整。 */
internal class PunctuationSpacing(
    private val text: String,
    private val styleAt: (Int) -> SpacingStyle,
    private val barriers: Set<Int> = emptySet(),
    private val metricsOf: (String, SpacingStyle) -> PunctuationMetrics,
    clusterEndsProvider: ((String) -> List<Int>)? = null,
    private val mayTrimIsolated: Boolean = true,
) {
    private val punctuation = text.indices.filterTo(linkedSetOf()) { text[it] in uniformCompressionPunctuation }
    private val singleClusters: Set<Int>
    private val metrics = mutableMapOf<Int, PunctuationMetrics>()
    private val metricsByStyle = mutableMapOf<MetricKey, PunctuationMetrics>()
    private val uniform = linkedMapOf<Int, GlyphSpacing>()
    private val pairs = mutableListOf<PairAdjustment>()
    private val blockedGaps = linkedSetOf<Int>()
    private lateinit var uniformOffsets: IntArray
    private lateinit var pairOffsets: IntArray
    private lateinit var blockedOffsets: IntArray

    init {
        val needsPunctuationClusters = punctuation.isNotEmpty() &&
            (mayTrimIsolated || punctuation.any { it + 1 in punctuation })
        val clusterEnds = if (needsPunctuationClusters || barriers.isNotEmpty()) {
            clusterEndsProvider?.invoke(text) ?: graphemeClusterEnds(text)
        } else emptyList()
        singleClusters = if (needsPunctuationClusters) singleCharacterClusterStarts(clusterEnds) else emptySet()
        if (barriers.isNotEmpty()) {
            var start = 0
            for (end in clusterEnds) {
                if (barriers.contains(end)) blockedGaps += start
                start = end
            }
        }
        // 默认的相邻标点模式无需解析孤立标点的最终行内样式。
        if (mayTrimIsolated) collectUniform()
        if (needsPunctuationClusters) collectPairs()
        uniformOffsets = uniform.keys.toIntArray()
        pairOffsets = pairs.map { it.left }.toIntArray()
        blockedOffsets = blockedGaps.toIntArray()
    }

    val hasAdjustments: Boolean get() = uniform.isNotEmpty() || pairs.isNotEmpty()

    val hasEdgeAdjustments: Boolean
        get() {
            if (!mayTrimIsolated) return false
            if (uniform.isNotEmpty()) return true
            return punctuation.any { offset ->
                val trim = styleAt(offset).css.textSpacingTrim
                ((trim.trimsStart() && text[offset] in openingPunctuation) ||
                    (trim.trimsEnd() && text[offset] in closingPunctuation)) &&
                    singleClusters.contains(offset) && metricAt(offset).reduction > 0f
            }
        }

    val maxEndReduction: Float by lazy {
        if (!mayTrimIsolated) return@lazy 0f
        var reduction = 0f
        for ((offset, inner) in uniform) {
            val edge = proportionalGlyph(offset, edgeRatio) ?: continue
            reduction = max(reduction, edge.reduction - inner.reduction)
        }
        for (offset in punctuation) {
            if (styleAt(offset).css.textSpacingTrim.trimsEnd() && text[offset] in closingPunctuation &&
                singleClusters.contains(offset)) {
                reduction = max(reduction, metricAt(offset).reduction)
            }
        }
        reduction
    }

    fun canTrimEnd(offset: Int): Boolean = mayTrimIsolated && offset in text.indices &&
        (uniform.containsKey(offset) ||
            text[offset] in closingPunctuation && styleAt(offset).css.textSpacingTrim.trimsEnd())

    fun metricsAt(offset: Int): PunctuationMetrics = metricAt(offset)

    fun range(
        start: Int,
        end: Int,
        edges: SpacingEdges? = null,
        trimTrailing: Boolean = true,
    ): LineSpacing {
        require(start in 0..text.length && end in start..text.length)
        val contentEnd = contentEnd(start, end)
        if (edges == null && uniform.isEmpty() && pairs.isEmpty() && blockedGaps.isEmpty() &&
            (!trimTrailing || contentEnd == end)) return LineSpacing.empty

        val glyphs = linkedMapOf<Int, GlyphSpacing>()
        val locked = linkedSetOf<Int>()
        forEachInRange(blockedOffsets, start, end) { locked += it - start }
        forEachInRange(uniformOffsets, start, end) { offset ->
            val local = offset - start
            val glyph = if (uniformAdjacent(offset, start, end)) proportionalGlyph(offset, edgeRatio)!!
                else uniform.getValue(offset)
            glyphs[local] = glyph.copy(offset = local)
            if (local > 0) locked += local - 1
            if (offset + 1 < end) locked += local
        }
        var pairIndex = lowerBound(pairOffsets, start)
        while (pairIndex < pairOffsets.size && pairOffsets[pairIndex] < end) {
            val pair = pairs[pairIndex]
            if (pair.right < end) {
                val local = pair.glyph.offset - start
                glyphs[local] = pair.glyph.copy(offset = local)
                locked += pair.left - start
            }
            pairIndex++
        }

        var startTrim = 0f
        var endTrim = 0f
        if (edges != null && contentEnd > start) {
            startTrim = edge(glyphs, start, start, firstLine = edges.firstLine)
            if (edges.trimEnd) endTrim = edge(glyphs, start, contentEnd - 1, atEnd = true)
        }
        return LineSpacing(
            glyphs = glyphs,
            lockedGaps = locked,
            startTrim = startTrim,
            endTrim = endTrim,
            trailingSpaceStart = if (trimTrailing && contentEnd < end) contentEnd - start else null,
        )
    }

    private fun collectUniform() {
        for (offset in punctuation) {
            val css = styleAt(offset).css
            if (css.textSpacingTrim != CssTextSpacingTrim.TrimAll || css.direction == CssDirection.Rtl ||
                css.writingMode != CssWritingMode.HorizontalTb || offset !in singleClusters ||
                offset in barriers || offset + 1 in barriers) continue
            proportionalGlyph(offset, innerRatio)?.let { uniform[offset] = it }
        }
    }

    private fun collectPairs() {
        for (offset in punctuation) {
            if (offset + 1 !in punctuation || offset !in singleClusters || offset + 1 !in singleClusters) continue
            val target = pairTarget(offset) ?: continue
            val closing = text[offset] in closingPunctuation
            val glyph = adjustment(target, fallback = closing && target == offset)
            if (glyph != null) pairs += PairAdjustment(offset, offset + 1, glyph)
            else if (closing && target != offset && !explicitHalt(target)) {
                adjustment(offset, fallback = true)?.let { pairs += PairAdjustment(offset, offset + 1, it) }
            }
        }
    }

    private fun pairTarget(offset: Int): Int? {
        val left = styleAt(offset)
        val right = styleAt(offset + 1)
        if (!compressionPunctuation.contains(text[offset]) || !compressionPunctuation.contains(text[offset + 1]) ||
            left.css.textSpacingTrim == CssTextSpacingTrim.TrimAll ||
            right.css.textSpacingTrim == CssTextSpacingTrim.TrimAll || !canJoin(offset, offset + 1)) return null
        val closing = text[offset] in closingPunctuation
        val opening = text[offset + 1] in openingPunctuation
        val advanced = left.css.textSpacingTrim != CssTextSpacingTrim.TrimAdjacent
        if (!closing && !(advanced && opening)) return null
        return if (!closing || advanced && opening && left.text.fontSize.value >= right.text.fontSize.value) offset + 1 else offset
    }

    private fun canJoin(left: Int, right: Int): Boolean {
        if (right in barriers) return false
        val a = styleAt(left)
        val b = styleAt(right)
        return a.css.direction != CssDirection.Rtl && b.css.direction != CssDirection.Rtl &&
            a.css.writingMode == CssWritingMode.HorizontalTb && b.css.writingMode == CssWritingMode.HorizontalTb &&
            a.css.textSpacingTrim != CssTextSpacingTrim.Normal && b.css.textSpacingTrim != CssTextSpacingTrim.Normal &&
            a.baselineShift == b.baselineShift
    }

    private fun adjustment(offset: Int, fallback: Boolean): GlyphSpacing? {
        if (explicitHalt(offset)) return null
        val metric = metricAt(offset)
        if (metric.reduction > 0f) return GlyphSpacing(
            offset = offset,
            halfWidth = metric.halfWidth,
            letterSpacing = if (metric.halfWidth) 0f else -metric.reduction,
            reduction = metric.reduction,
        )
        val em = styleAt(offset).text.fontSize.value
        if (!fallback || metric.advance < em * fullWidthRatio) return null
        return GlyphSpacing(offset = offset, letterSpacing = -em / 2f, reduction = em / 2f)
    }

    private fun proportionalGlyph(offset: Int, ratio: Float): GlyphSpacing? {
        if (explicitHalt(offset)) return null
        val metric = metricAt(offset)
        if (metric.reduction <= 0f) return null
        val reduction = min(metric.advance * ratio, metric.reduction)
        return GlyphSpacing(
            offset = offset,
            halfWidth = metric.halfWidth,
            letterSpacing = if (metric.halfWidth) metric.reduction - reduction else -reduction,
            reduction = reduction,
        )
    }

    private fun edge(
        glyphs: MutableMap<Int, GlyphSpacing>,
        start: Int,
        offset: Int,
        atEnd: Boolean = false,
        firstLine: Boolean = false,
    ): Float {
        if (!mayTrimIsolated || offset !in punctuation) return 0f
        val css = styleAt(offset).css
        val trim = css.textSpacingTrim
        if (trim == CssTextSpacingTrim.TrimAll) {
            val uniformGlyph = uniform[offset] ?: return 0f
            val local = offset - start
            val previous = glyphs[local]?.reduction ?: 0f
            val glyph = proportionalGlyph(offset, edgeRatio) ?: return 0f
            glyphs[local] = glyph.copy(offset = local)
            return max(0f, glyph.reduction - previous)
        }
        val eligible = if (atEnd) trim.trimsEnd() && text[offset] in closingPunctuation
            else trim.trimsStart() && text[offset] in openingPunctuation &&
                !(firstLine && trim == CssTextSpacingTrim.SpaceFirst)
        if (!eligible || offset !in singleClusters ||
            (if (atEnd) offset + 1 else offset) in barriers || css.direction == CssDirection.Rtl ||
            css.writingMode != CssWritingMode.HorizontalTb) return 0f
        val metric = metricAt(offset)
        if (metric.reduction <= 0f) return 0f
        val local = offset - start
        glyphs[local] = GlyphSpacing(
            offset = local,
            halfWidth = metric.halfWidth,
            letterSpacing = if (metric.halfWidth) 0f else -metric.reduction,
            reduction = metric.reduction,
        )
        return metric.reduction
    }

    private fun metricAt(offset: Int): PunctuationMetrics = metrics.getOrPut(offset) {
        val style = styleAt(offset)
        metricsByStyle.getOrPut(MetricKey(text[offset], style)) {
            metricsOf(text[offset].toString(), style)
        }
    }

    private fun explicitHalt(offset: Int): Boolean = styleAt(offset).text.hasHaltFeature()

    private fun uniformAdjacent(offset: Int, start: Int, end: Int): Boolean =
        offset > start && uniform.containsKey(offset - 1) && canJoin(offset - 1, offset) ||
            offset + 1 < end && uniform.containsKey(offset + 1) && canJoin(offset, offset + 1)

    private fun contentEnd(start: Int, end: Int): Int {
        var result = end
        while (result > start && (text[result - 1] == ' ' || text[result - 1] == '\t')) result--
        return result
    }

    private fun CssTextSpacingTrim.trimsStart(): Boolean =
        this == CssTextSpacingTrim.TrimStart || this == CssTextSpacingTrim.TrimBoth || this == CssTextSpacingTrim.SpaceFirst

    private fun CssTextSpacingTrim.trimsEnd(): Boolean = this == CssTextSpacingTrim.TrimBoth

    private data class PairAdjustment(val left: Int, val right: Int, val glyph: GlyphSpacing)
    private data class MetricKey(val character: Char, val style: SpacingStyle)

    private inline fun forEachInRange(offsets: IntArray, start: Int, end: Int, action: (Int) -> Unit) {
        var index = lowerBound(offsets, start)
        while (index < offsets.size && offsets[index] < end) action(offsets[index++])
    }

    private fun lowerBound(offsets: IntArray, value: Int): Int {
        var low = 0
        var high = offsets.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (offsets[middle] < value) low = middle + 1 else high = middle
        }
        return low
    }

    private fun singleCharacterClusterStarts(ends: List<Int>): Set<Int> {
        val single = mutableSetOf<Int>()
        var start = 0
        for (end in ends) {
            if (end - start == 1) single += start
            start = end
        }
        return single
    }
}
