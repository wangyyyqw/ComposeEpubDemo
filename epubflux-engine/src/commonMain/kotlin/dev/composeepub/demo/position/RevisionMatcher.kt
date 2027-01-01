package dev.composeepub.demo.position

import kotlin.math.abs

internal class RevisionSpan(val index: Int, val path: String, val from: Int, val until: Int)
internal class RevisionHit(
    val start: Int,
    val end: Int?,
    val preferPrevious: Boolean = false,
    val edited: Boolean = false,
)

/** 全书只保留可见正文和章边界。章间不插分隔符，整段拆章、合章后仍可逐字核验。 */
internal class RevisionMatcher(
    private val text: String,
    private val chapters: List<RevisionSpan>,
    private val checkCancellation: () -> Unit,
) {
    fun chapterAt(offset: Int, end: Boolean = false): RevisionSpan {
        val position = if (end && offset > 0) offset - 1 else offset
        val index = chapters.binarySearch { it.from.compareTo(position) }
        return chapters[if (index >= 0) index else -index - 2]
    }

    fun find(source: RevisionAnchor): RevisionHit? {
        if (text.isEmpty() || source.text.isBlank()) return null
        val rangeEnd = source.end
        if (rangeEnd != null) {
            val quote = source.text.substring(source.start, rangeEnd)
            if (quote.isBlank()) return null
            return candidates(source, quote, false) ?: editedRange(source, quote)
        }
        val length = source.chapter.localQuoteLength(source)
        val count = if (length > 0) length else source.text.length - source.start
        val end = source.text.safeCut(source.start + minOf(count, CONTEXT))
        val quote = source.text.substring(source.start, end)
        if (quote.isNotBlank()) return candidates(source, quote, false)
        val before = source.text.substring(source.text.safeCut(source.start - CONTEXT), source.start)
        return if (before.isBlank()) null else candidates(source, before, true)
    }

    private fun candidates(source: RevisionAnchor, quote: String, before: Boolean): RevisionHit? {
        val old = if (before) source.start - quote.length else source.start
        val best = BestMatch()
        var cursor = 0
        while (cursor <= text.length - quote.length) {
            checkCancellation()
            val hit = text.indexOf(quote, cursor)
            if (hit < 0) break
            val span = chapterAt(hit)
            val start = if (before) hit + quote.length else hit
            val context = matchingContext(source.text, old, hit, quote.length)
            val same = source.chapter.path == span.path
            val distance = abs((start - span.from).toDouble() / (span.until - span.from) - source.ratio)
            if (hasEvidence(quote, source, context)) {
                val end = source.end?.let { hit + quote.length }
                best.consider(RevisionHit(start, end, before), context, same, distance)
            }
            cursor = hit + 1
        }
        return best.result(source.text, quote)
    }

    private fun hasEvidence(quote: String, source: RevisionAnchor, context: Int): Boolean {
        if (quote.length >= MIN_EVIDENCE) return true
        if (quote.length == source.text.length && quote.length >= 4) return true
        return context >= 2 && context + quote.length >= 5
    }

    private fun matchingContext(old: String, first: Int, hit: Int, size: Int): Int {
        var before = 0
        while (before < minOf(first, hit, CONTEXT) && old[first - before - 1] == text[hit - before - 1]) before++
        var after = 0
        val limit = minOf(old.length - first - size, text.length - hit - size, CONTEXT)
        while (after < limit && old[first + size + after] == text[hit + size + after]) after++
        return before + after
    }

    /** 修改区间的两端都须有唯一、连续的原文证据，删除原文时不能仅靠邻段重建笔记。 */
    private fun editedRange(source: RevisionAnchor, quote: String): RevisionHit? {
        if (quote.length < MIN_EVIDENCE * 2) return null
        val left = quote.substring(0, quote.safeCut(MIN_EVIDENCE + 1))
        val right = quote.substring(quote.safeCut(quote.length - MIN_EVIDENCE))
        val first = unique(left) ?: return null
        val last = unique(right) ?: return null
        val end = last + right.length
        if (first + left.length > last || abs(end - first - quote.length) > quote.length / 4) return null
        if (chapterAt(first) != chapterAt(end, end = true)) return null
        if (!source.chapter.inOneParagraph(source.start, source.end ?: return null)) return null
        return RevisionHit(first, end, edited = true)
    }

    private fun unique(value: String): Int? {
        checkCancellation()
        val first = text.indexOf(value)
        return first.takeIf { it >= 0 && text.indexOf(value, it + 1) < 0 }
    }
}

/** 只有同章且两处都有充分前后文时才按相对位置消歧。仅路径或页码接近不能自动迁移。 */
private class BestMatch {
    private var winner: RevisionHit? = null
    private var rank = -1
    private var distance = Double.POSITIVE_INFINITY
    private var next = Double.POSITIVE_INFINITY

    fun consider(candidate: RevisionHit, context: Int, same: Boolean, delta: Double) {
        val score = context * 2 + if (same) 1 else 0
        if (score < rank) return
        if (score > rank) {
            rank = score
            next = Double.POSITIVE_INFINITY
            distance = Double.POSITIVE_INFINITY
        }
        if (delta < distance) {
            winner = candidate
            next = distance
            distance = delta
        } else next = minOf(next, delta)
    }

    fun result(original: String, quote: String): RevisionHit? {
        if (!next.isFinite()) return winner
        val strong = rank % 2 == 1 && rank / 2 >= MIN_EVIDENCE
        // 初次复制出的两个相同段落没有稳定的先后关系，不能仅按离原位置更近而关联。
        if (!strong || distance > 0.05 || next < 0.25) return null
        return winner.takeIf { original.indexOf(quote) != original.lastIndexOf(quote) }
    }
}

private const val CONTEXT = 32
private const val MIN_EVIDENCE = 16
private fun String.safeCut(raw: Int): Int = raw.coerceIn(0, length).let { if (isBoundary(it)) it else it - 1 }
