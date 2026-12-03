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

internal class PageBand(val color: Color?, val left: Float, val width: Float, val border: CssBorders?)

private data class ActiveBand(val band: PageBand, var startLeading: Float, var continued: Boolean = false)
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
    private var positiveMargin = 0f
    private var negativeMargin = 0f
    private var probing = false
    private val rollbackFloors = mutableListOf<Int>()
    private var publishedCount = 0
    private val pendingMargin get() = positiveMargin + negativeMargin
    var offset = 0
        private set
    private val position get() = flowPosition + leading + pendingMargin

    fun beginBlock(band: PageBand, insetTop: Float): Double {
        checkCancellation()
        activeBands += ActiveBand(band, leading + pendingMargin)
        if (insetTop > 0f) {
            leading += pendingMargin + insetTop
            clearMargin()
        }
        return position
    }

    fun endBlock(band: PageBand, start: Double, resolveHeight: (Float) -> Float, insetBottom: Float) {
        checkCancellation()
        val measured = (position - start).toFloat().coerceAtLeast(0f)
        val difference = resolveHeight(measured) - measured
        val active = activeBands.last()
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
        val trailing = difference.coerceAtLeast(0f) + insetBottom
        if (trailing > 0f || leading > 0f) space(trailing)
        draft.bands[band]?.let { range ->
            draft.bands[band] = range.copy(bottom = maxOf(range.top, used), ends = true)
        }
        activeBands.removeLast()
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

    private fun space(extent: Float) {
        var remaining = extent
        advanceLeading()
        do {
            checkCancellation()
            val top = flowTop(trimMargin = false)
            if (top >= height && draft.hasContent) {
                writePage()
                clearMargin()
                continue
            }
            val part = minOf(remaining, (height - top).coerceAtLeast(0f))
            paintBands(top, top + part)
            flowPosition += top - used + part
            used = top + part
            remaining -= part
            draft.bottomTrim = 0f
            leading = 0f
            clearMargin()
            if (remaining > 0f) writePage()
        } while (remaining > 0f)
    }

    fun margin(value: Float) {
        positiveMargin = maxOf(positiveMargin, value)
        negativeMargin = minOf(negativeMargin, value)
    }

    fun line(measured: MeasuredLine, left: Float, trailing: Float = 0f) {
        checkCancellation()
        val line = measured.line
        val box = measured.box
        val (top, topTrim) = place(box, trailing)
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

    fun image(node: StyledElement, image: ResolvedImage, box: FlowBox, trailing: Float = 0f) {
        checkCancellation()
        if (image.size.width <= 0f || image.size.height <= 0f) return
        val (top) = place(LineBox(0f, image.size.height), trailing)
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

    private fun place(box: LineBox, trailing: Float): Pair<Float, Float> {
        if (draft.hasContent && flowTop(trimMargin = false) + box.height - box.trimBottom + trailing > height) {
            writePage()
            if (!trimTextEdges) clearMargin()
        }
        advanceLeading()
        val first = !draft.hasContent
        val trim = if (first) box.trimTop else 0f
        val extent = box.height - trim
        var top = flowTop(trimMargin = first && box.trimMargin)
        if (first) top = top.coerceAtMost((height - extent + box.trimBottom - trailing).coerceAtLeast(0f))
        flowPosition += top - used + extent
        used = top + extent
        paintBands(top, used)
        leading = 0f
        clearMargin()
        return top to trim
    }

    private fun flowTop(trimMargin: Boolean): Float =
        (used + leading + if (trimMargin) negativeMargin else pendingMargin).coerceAtLeast(0f)

    private fun paintBands(top: Float, bottom: Float) {
        if (bottom <= top && leading <= 0f) return
        for (active in activeBands) {
            checkCancellation()
            val band = active.band
            val range = draft.bands[band]
            val start = if (active.continued) 0f else (top - leading - pendingMargin + active.startLeading).coerceAtLeast(0f)
            if (range != null) draft.bands[band] = range.copy(bottom = maxOf(range.bottom, bottom))
            else if (bottom > start) draft.bands[band] = BandRange(start, bottom, !active.continued)
        }
    }

    /** 超过整页的上内缩本身也参与分片，不能挤掉原文或静默丢弃多出的 padding。 */
    private fun advanceLeading() {
        while (leading > 0f && flowTop(trimMargin = false) >= height) {
            checkCancellation()
            val top = flowTop(trimMargin = false)
            paintBands(top, height.toFloat())
            val consumed = height - used
            for (active in activeBands) {
                if (active.band !in draft.bands) active.startLeading -= consumed
            }
            flowPosition += consumed
            leading = top - height
            clearMargin()
            draft.bottomTrim = 0f
            writePage()
        }
    }

    private fun checkpoint() = ComposerCheckpoint(
        draft.copy(), used, flowPosition, leading, positiveMargin, negativeMargin, offset, activeBands.map { it.copy() },
    )

    private fun restore(state: ComposerCheckpoint) {
        draft = state.draft.copy()
        used = state.used
        flowPosition = state.flowPosition
        leading = state.leading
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

    private fun writePage() {
        checkCancellation()
        if (draft.bottomTrim > 0f) {
            val last = draft.lines.last()
            draft.lines[draft.lines.lastIndex] = last.copy(rect = last.rect.copy(bottom = last.rect.bottom - draft.bottomTrim))
        }
        for (active in activeBands) {
            checkCancellation()
            draft.bands[active.band]?.let { range ->
                draft.bands[active.band] = range.copy(bottom = height.toFloat())
                active.continued = true
            }
        }
        val backgrounds = draft.bands.mapNotNull { (band, range) ->
            band.color?.let { ReaderBackground(it, band.rect(range)) }
        }
        val borders = draft.bands.mapNotNull { (band, range) ->
            band.border?.takeIf { it.horizontal + it.vertical > 0f }?.let {
                ReaderBorder(it, band.rect(range), range.starts, range.ends)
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
    val positiveMargin: Float,
    val negativeMargin: Float,
    val offset: Int,
    val bands: List<ActiveBand>,
)
