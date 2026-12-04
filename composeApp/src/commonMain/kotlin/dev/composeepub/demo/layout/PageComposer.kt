package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import dev.composeepub.demo.css.CssBorders
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.position.ChapterCfiIndex
import kotlin.math.abs

internal class PageBand(val color: Color?, val left: Float, val width: Float, val border: CssBorders?) {
    var container: RetainedContainer? = null
}

private data class ActiveBand(val box: PreparedBox, val start: Double, var startLeading: Float, var continued: Boolean = false) {
    val band get() = box.band
}
private data class BandRange(val top: Float, val bottom: Float, val starts: Boolean, val ends: Boolean = false)

internal class PageComposer(
    private val chapter: EpubChapter,
    private val width: Int,
    private val height: Int,
    private val cfi: ChapterCfiIndex,
    private val trimTextEdges: Boolean,
    val authorPageBackground: Color? = null,
    private val checkCancellation: () -> Unit = {},
    private val onStablePages: ((List<ReaderPage>, Boolean) -> Unit)? = null,
) {
    private val pages = mutableListOf<ReaderPage>()
    private val activeBands = mutableListOf<ActiveBand>()
    private var draft = PageDraft(0)
    private var used = 0f
    private var flowPosition = 0.0
    private var leading = 0f
    private var cloneLeading = 0f
    private var acceptedEnds: Set<PreparedBox> = emptySet()
    private var fitPolicy = ChapterFitPolicy.Pending
    private var positiveMargin = 0f
    private var negativeMargin = 0f
    private var probing = false
    private val rollbackFloors = mutableListOf<Int>()
    private var publishedCount = 0
    private val pendingMargin get() = positiveMargin + negativeMargin
    var offset = 0
        private set
    private val position get() = flowPosition + leading + pendingMargin

    fun setFitPolicy(policy: ChapterFitPolicy) {
        check(fitPolicy == ChapterFitPolicy.Pending && policy != ChapterFitPolicy.Pending)
        fitPolicy = policy
    }

    fun beginBlock(box: PreparedBox) {
        checkCancellation()
        check(fitPolicy != ChapterFitPolicy.Pending)
        val startLeading = leading + pendingMargin
        if (box.insetTop > 0f) {
            leading += pendingMargin + box.insetTop
            clearMargin()
        }
        activeBands += ActiveBand(box, position, startLeading)
    }

    fun endBlock(box: PreparedBox, endings: List<PreparedBox>) {
        checkCancellation()
        val active = activeBands.last()
        check(active.box === box)
        val band = box.band
        val measured = (position - active.start).toFloat().coerceAtLeast(0f)
        val difference = box.resolveHeight(measured) - measured
        if (difference < 0f && !active.continued) {
            // 单页 overflow:visible 保留文字和原文索引，只回退后续盒的流位置。
            val target = (flowTop(trimMargin = false) + difference).coerceAtLeast(0f)
            flowPosition += target - used
            used = target
            leading = 0f
            clearMargin()
            draft.bottomTrim = 0f
        }
        // 文字已经跨页的小高度盒仍按原文顺序流动；覆盖层分页尚未接入，不能倒回已完成页面。
        val trailing = difference.coerceAtLeast(0f) + box.insetBottom
        if (trailing > 0f || leading > 0f) space(trailing, box in acceptedEnds, endings)
        draft.bands[band]?.let { range ->
            draft.bands[band] = range.copy(bottom = maxOf(range.top, used), ends = true)
        }
        activeBands.removeLast()
        acceptedEnds = acceptedEnds - box
        publishStable()
    }

    /** 只在新页确实容得下时搬移；超长组恢复原分页，强制断页及源索引随试排一起恢复。 */
    fun keepTogether(enabled: Boolean, content: () -> Unit) {
        checkCancellation()
        if (!enabled || probing || !draft.hasContent) {
            content()
            publishStable()
            return
        }
        val base = pages.size
        val before = checkpoint()
        rollbackFloors += base
        try {
            content()
            checkCancellation()
            if (spansPages(base)) {
                val originalPages = pages.drop(base)
                val original = checkpoint()
                pages.subList(base, pages.size).clear()
                restore(before)
                breakPage()
                val fresh = pages.size
                probing = true
                try { content() } finally { probing = false }
                checkCancellation()
                if (spansPages(fresh)) {
                    pages.subList(base, pages.size).clear()
                    pages.addAll(originalPages)
                    restore(original)
                }
            }
        } finally {
            rollbackFloors.removeLast()
        }
        publishStable()
    }

    private fun spansPages(first: Int): Boolean = pages.size > first + 1 || pages.size == first + 1 && draft.hasContent

    private fun space(extent: Float, accepted: Boolean = false, endings: List<PreparedBox> = emptyList()) {
        var remaining = extent
        advanceLeading()
        if (accepted && flowTop(false) + extent <= height + fitPolicy.tolerance) {
            advanceSpace(extent)
            return
        }
        do {
            checkCancellation()
            val top = flowTop(trimMargin = false)
            val finalTail = tailExtent(remaining, endings) + cloneBottom(endings + activeBands.last().box)
            if (top + remaining + finalTail <= height + fitPolicy.tolerance) {
                advanceSpace(remaining)
                remaining = 0f
            } else {
                val bottom = cloneBottom(emptyList())
                val repeatedTop = activeBands.sumOf {
                    it.band.container?.takeIf { container -> container.clone }?.top?.toDouble() ?: 0.0
                }.toFloat()
                // 装饰本身超过整页时，作者留白仍必须取得正进度；正常续片照常保留上下内缩。
                val fitsDecoration = repeatedTop + bottom < height
                val capacity = (height - top - if (fitsDecoration) bottom else 0f).coerceAtLeast(0f)
                val part = minOf(remaining, capacity)
                advanceSpace(part)
                remaining -= part
                if (remaining > 0f) writePage(repeatDecoration = fitsDecoration)
            }
        } while (remaining > 0f)
        acceptedEnds = endings.toSet()
    }

    private fun advanceSpace(extent: Float) {
        val top = flowTop(trimMargin = false)
        paintBands(top, top + extent)
        flowPosition += top - used + extent - cloneLeading
        used = top + extent
        draft.bottomTrim = 0f
        leading = 0f
        cloneLeading = 0f
        clearMargin()
    }

    fun margin(value: Float) {
        positiveMargin = maxOf(positiveMargin, value)
        negativeMargin = minOf(negativeMargin, value)
    }

    fun line(measured: MeasuredLine, left: Float, endings: List<PreparedBox>) {
        checkCancellation()
        val line = measured.line
        val box = measured.box
        val (top, topTrim) = place(box, endings)
        val baseline = top + box.ascent - topTrim
        val delta = Offset(left, baseline - line.baseline)
        val origin = line.layoutOrigin + delta
        val rect = line.rect.copy(left = line.rect.left + left, top = top, right = line.rect.right + left, bottom = used)
        draft.lines += line.copy(rect = rect, baseline = baseline, layoutOrigin = origin)
        for (ruby in measured.rubies) draft.rubies += ReaderRuby(
            ruby.layout, ruby.origin + delta, ruby.baseStart, ruby.baseEnd, draft.lines.lastIndex,
        )
        draft.bottomTrim = box.trimBottom
        val imageDelta = Offset(origin.x, delta.y)
        for (image in measured.images) draft.images += image.copy(rect = image.rect.translate(imageDelta))
        addTextSlice(line, origin, delta.y)
        draft.sourceText.append(measured.sourceText)
        draft.recordAnchors(line.firstCfi, line.endCfi)
        offset = line.endOffset
        publishStable()
    }

    fun image(node: StyledElement, image: ResolvedImage, box: FlowBox, endings: List<PreparedBox>) {
        checkCancellation()
        if (image.size.width <= 0f || image.size.height <= 0f) return
        val (top) = place(LineBox(0f, image.size.height), endings)
        draft.bottomTrim = 0f
        val free = box.width - image.size.width
        val rtl = node.style.direction == CssDirection.Rtl
        val x = box.left + when (node.style.textAlign) {
            CssTextAlign.Center -> free / 2f
            CssTextAlign.Right -> free
            CssTextAlign.End -> if (rtl) 0f else free
            CssTextAlign.Start, CssTextAlign.Justify -> if (rtl) free else 0f
            CssTextAlign.Left -> 0f
        }
        val path = node.sourcePath
        val anchor = path?.let { cfi.pointAt(it) }
        draft.images += ReaderImage(offset, path, anchor, image.path, Rect(Offset(x, top), image.size), image.bitmap)
        draft.recordAnchors(anchor, anchor)
        publishStable()
    }

    fun breakPage() {
        checkCancellation()
        if (draft.hasContent) writePage()
        clearMargin()
        publishStable()
    }

    fun finish(): List<ReaderPage> {
        checkCancellation()
        if (draft.hasContent || pages.isEmpty()) writePage()
        checkCancellation()
        publishStable(complete = true)
        return pages
    }

    /** 封页仍可能被任一外层 avoid 试排回退；只交付所有回退水位之前的前缀。 */
    private fun publishStable(complete: Boolean = false) {
        val observer = onStablePages ?: return
        val limit = rollbackFloors.minOrNull()?.coerceAtMost(pages.size) ?: pages.size
        if (limit > publishedCount || complete) {
            checkCancellation()
            observer(pages.subList(publishedCount, limit).toList(), complete)
            publishedCount = limit
        }
    }

    private fun place(box: LineBox, endings: List<PreparedBox>): Pair<Float, Float> {
        var trailing = tailExtent(box.height, endings) + cloneBottom(endings)
        if (draft.hasContent && flowTop(trimMargin = false) + box.height - box.trimBottom + trailing > height + fitPolicy.tolerance) {
            writePage()
            if (!trimTextEdges) clearMargin()
            trailing = tailExtent(box.height, endings) + cloneBottom(endings)
        }
        advanceLeading()
        val first = !draft.hasContent
        val trim = if (first) box.trimTop else 0f
        val extent = box.height - trim
        var top = flowTop(trimMargin = first && box.trimMargin)
        if (first) top = top.coerceAtMost(maxOf(leading + cloneLeading,
            (height + fitPolicy.tolerance - extent + box.trimBottom - trailing).coerceAtLeast(0f)))
        flowPosition += top - used + extent - cloneLeading
        used = top + extent
        paintBands(top, used)
        leading = 0f
        cloneLeading = 0f
        acceptedEnds = endings.toSet()
        clearMargin()
        return top to trim
    }

    private fun flowTop(trimMargin: Boolean): Float =
        (used + leading + cloneLeading + if (trimMargin) negativeMargin else pendingMargin).coerceAtLeast(0f)

    /** 用同一作者流坐标预测真实末尾和指定高度补白；续框占位不进入该坐标。 */
    private fun tailExtent(extent: Float, endings: List<PreparedBox>): Float {
        var after = position + extent
        val before = after
        for (box in endings) {
            val active = activeBands.firstOrNull { it.box === box } ?: continue
            val measured = (after - active.start).toFloat().coerceAtLeast(0f)
            after += (box.resolveHeight(measured) - measured).coerceAtLeast(0f) + box.insetBottom
        }
        return (after - before).toFloat()
    }

    private fun cloneBottom(endings: List<PreparedBox>): Float = activeBands.sumOf { active ->
        if (active.box !in endings) active.band.container?.takeIf { it.clone }?.bottom?.toDouble() ?: 0.0 else 0.0
    }.toFloat()

    private fun paintBands(top: Float, bottom: Float) {
        if (bottom <= top && leading <= 0f && cloneLeading <= 0f) return
        var outerTop = 0f
        for (active in activeBands) {
            checkCancellation()
            val band = active.band
            val range = draft.bands[band]
            val start = if (active.continued) outerTop else (top - leading - pendingMargin + active.startLeading).coerceAtLeast(0f)
            if (range != null) draft.bands[band] = range.copy(bottom = maxOf(range.bottom, bottom))
            else if (bottom > start) draft.bands[band] = BandRange(start, bottom, !active.continued)
            if (active.continued) outerTop += band.container?.takeIf { it.clone }?.top ?: 0f
        }
    }

    /** 作者与续框上内缩分别分片；续框不推进作者高度，空白页不再次生成同一份续首。 */
    private fun advanceLeading() {
        while ((leading > 0f || cloneLeading > 0f) && flowTop(trimMargin = false) >= height) {
            checkCancellation()
            val top = flowTop(trimMargin = false)
            paintBands(top, height.toFloat())
            val consumed = (height - used - cloneLeading).coerceAtLeast(0f)
            val remainingClone = (cloneLeading - (height - used).coerceAtLeast(0f)).coerceAtLeast(0f)
            for (active in activeBands) {
                if (active.band !in draft.bands) active.startLeading -= consumed
            }
            flowPosition += consumed
            leading = (top - height - remainingClone).coerceAtLeast(0f)
            cloneLeading = 0f
            clearMargin()
            draft.bottomTrim = 0f
            writePage(repeatDecoration = false)
            cloneLeading = remainingClone
        }
    }

    private fun checkpoint() = ComposerCheckpoint(
        draft.copy(), used, flowPosition, leading, cloneLeading, acceptedEnds, positiveMargin, negativeMargin, offset, activeBands.map { it.copy() },
    )

    private fun restore(state: ComposerCheckpoint) {
        draft = state.draft.copy()
        used = state.used
        flowPosition = state.flowPosition
        leading = state.leading
        cloneLeading = state.cloneLeading
        acceptedEnds = state.acceptedEnds
        positiveMargin = state.positiveMargin
        negativeMargin = state.negativeMargin
        offset = state.offset
        activeBands.clear()
        activeBands.addAll(state.bands.map { it.copy() })
    }

    private fun addTextSlice(line: ReaderLine, origin: Offset, dy: Float) {
        // 在原生行坐标裁出当前行，逻辑行高变化后也不会重复绘制相邻行。
        val top = line.rect.top + dy
        val bottom = line.rect.bottom + dy
        val last = draft.slices.lastOrNull()
        if (last?.layout === line.textLayout && last.origin.x == origin.x &&
            abs(last.origin.y - origin.y) < 0.01f && abs(last.bottom - top) < 0.01f
        ) {
            draft.slices[draft.slices.lastIndex] = last.copy(bottom = bottom)
        } else {
            draft.slices += ReaderTextSlice(line.textLayout, origin, top, bottom)
        }
    }

    private fun clearMargin() {
        positiveMargin = 0f
        negativeMargin = 0f
    }

    private fun writePage(repeatDecoration: Boolean = true) {
        checkCancellation()
        if (draft.bottomTrim > 0f) {
            val last = draft.lines.last()
            draft.lines[draft.lines.lastIndex] = last.copy(rect = last.rect.copy(bottom = last.rect.bottom - draft.bottomTrim))
        }
        var outerBottom = 0f
        for (active in activeBands) {
            checkCancellation()
            draft.bands[active.band]?.let { range ->
                draft.bands[active.band] = range.copy(bottom = maxOf(range.top, height - outerBottom))
                active.continued = true
                outerBottom += active.band.container?.takeIf { it.clone }?.bottom ?: 0f
            }
        }
        val backgrounds = draft.bands.mapNotNull { (band, range) ->
            band.color?.let { ReaderBackground(it, band.rect(range)) }
        }
        val borders = draft.bands.mapNotNull { (band, range) ->
            band.border?.takeIf { it.horizontal + it.vertical > 0f }?.let {
                ReaderBorder(it, band.rect(range), range.starts, range.ends, band.container?.clone == true)
            }
        }
        pages += ReaderPage(
            chapter.spineIndex, chapter.path, width, height, draft.firstOffset, offset,
            draft.sourceText.toString(), draft.firstCfi, draft.endCfi, draft.lines, draft.images, backgrounds, draft.slices, borders,
            authorPageBackground,
            draft.rubies,
        )
        draft = PageDraft(offset)
        used = 0f
        acceptedEnds = emptySet()
        cloneLeading = if (repeatDecoration) activeBands.sumOf {
            if (it.continued) it.band.container?.takeIf { container -> container.clone }?.top?.toDouble() ?: 0.0 else 0.0
        }.toFloat() else 0f
    }
}

private class PageDraft(val firstOffset: Int) {
    val sourceText = StringBuilder()
    var bottomTrim = 0f
    var firstCfi: String? = null
        private set
    var endCfi: String? = null
        private set
    val lines = mutableListOf<ReaderLine>()
    val images = mutableListOf<ReaderImage>()
    val slices = mutableListOf<ReaderTextSlice>()
    val rubies = mutableListOf<ReaderRuby>()
    val bands = linkedMapOf<PageBand, BandRange>()
    val hasContent get() = lines.isNotEmpty() || images.isNotEmpty() || bands.isNotEmpty()

    fun recordAnchors(first: String?, end: String?) {
        firstCfi = firstCfi ?: first
        endCfi = end ?: endCfi
    }

    fun copy() = PageDraft(firstOffset).also { result ->
        result.sourceText.append(sourceText)
        result.bottomTrim = bottomTrim
        result.firstCfi = firstCfi
        result.endCfi = endCfi
        result.lines.addAll(lines)
        result.images.addAll(images)
        result.slices.addAll(slices)
        result.rubies.addAll(rubies)
        result.bands.putAll(bands)
    }
}

private fun PageBand.rect(range: BandRange) = Rect(left, range.top, left + width, range.bottom)

private data class ComposerCheckpoint(
    val draft: PageDraft,
    val used: Float,
    val flowPosition: Double,
    val leading: Float,
    val cloneLeading: Float,
    val acceptedEnds: Set<PreparedBox>,
    val positiveMargin: Float,
    val negativeMargin: Float,
    val offset: Int,
    val bands: List<ActiveBand>,
)
