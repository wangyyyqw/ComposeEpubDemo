package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.position.ChapterCfiIndex
import kotlin.math.abs

internal class PageBand(val color: Color, val left: Float, val width: Float)

internal class PageComposer(
    private val chapter: EpubChapter,
    private val width: Int,
    private val height: Int,
    private val cfi: ChapterCfiIndex,
    private val trimTextEdges: Boolean,
) {
    private val pages = mutableListOf<ReaderPage>()
    private val activeBands = mutableListOf<PageBand>()
    private var draft = PageDraft(0)
    private var used = 0f
    private var leading = 0f
    private var positiveMargin = 0f
    private var negativeMargin = 0f
    private val pendingMargin get() = positiveMargin + negativeMargin
    var offset = 0
        private set
    val position get() = pages.size.toDouble() * height + used + leading + pendingMargin

    fun beginBlock(band: PageBand?, paddingTop: Float) {
        if (band != null) activeBands += band
        if (paddingTop > 0f) {
            leading += pendingMargin + paddingTop
            clearMargin()
        }
    }

    fun endBlock(band: PageBand?, start: Double, minimumHeight: Float, paddingBottom: Float) {
        val remainingHeight = (minimumHeight - (position - start)).toFloat().coerceIn(0f, height.toFloat())
        val trailing = remainingHeight + paddingBottom
        if (trailing > 0f) {
            val top = (used + leading + pendingMargin).coerceAtLeast(0f)
            used = (top + trailing).coerceAtMost(height.toFloat())
            paintBands(top, used)
            draft.bottomTrim = 0f
            leading = 0f
            clearMargin()
        }
        if (band != null) activeBands.removeLast()
    }

    fun margin(value: Float) {
        positiveMargin = maxOf(positiveMargin, value)
        negativeMargin = minOf(negativeMargin, value)
    }

    fun line(measured: MeasuredLine, left: Float) {
        val line = measured.line
        val box = measured.box
        val (top, topTrim) = place(box)
        val baseline = top + box.ascent - topTrim
        val delta = Offset(left, baseline - line.baseline)
        val origin = line.layoutOrigin + delta
        val rect = line.rect.copy(left = line.rect.left + left, top = top, right = line.rect.right + left, bottom = used)
        draft.lines += line.copy(rect = rect, baseline = baseline, layoutOrigin = origin)
        draft.bottomTrim = box.trimBottom
        val imageDelta = Offset(origin.x, delta.y)
        for (image in measured.images) draft.images += image.copy(rect = image.rect.translate(imageDelta))
        addTextSlice(line, origin, delta.y)
        draft.sourceText.append(measured.sourceText)
        draft.recordAnchors(line.firstCfi, line.endCfi)
        offset = line.endOffset
    }

    fun image(node: StyledElement, image: ResolvedImage, box: FlowBox) {
        if (image.size.width <= 0f || image.size.height <= 0f) return
        val (top) = place(LineBox(0f, image.size.height))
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
    }

    fun breakPage() {
        if (draft.hasContent) writePage()
        clearMargin()
    }

    fun finish(): List<ReaderPage> {
        if (draft.hasContent || pages.isEmpty()) writePage()
        return pages
    }

    private fun place(box: LineBox): Pair<Float, Float> {
        if (draft.hasContent && flowTop(trimMargin = false) + box.height - box.trimBottom > height) {
            writePage()
            if (!trimTextEdges) clearMargin()
        }
        val first = !draft.hasContent
        val trim = if (first) box.trimTop else 0f
        val extent = box.height - trim
        var top = flowTop(trimMargin = first && box.trimMargin)
        if (first) top = top.coerceAtMost((height - extent + box.trimBottom).coerceAtLeast(0f))
        used = top + extent
        paintBands((top - maxOf(leading, 0f)).coerceAtLeast(0f), used)
        leading = 0f
        clearMargin()
        return top to trim
    }

    private fun flowTop(trimMargin: Boolean): Float =
        (used + leading + if (trimMargin) negativeMargin else pendingMargin).coerceAtLeast(0f)

    private fun paintBands(top: Float, bottom: Float) {
        if (bottom <= top) return
        for (band in activeBands) {
            val range = draft.bands[band]
            draft.bands[band] = if (range == null) top to bottom else range.first to maxOf(range.second, bottom)
        }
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
        if (draft.bottomTrim > 0f) {
            val last = draft.lines.last()
            draft.lines[draft.lines.lastIndex] = last.copy(rect = last.rect.copy(bottom = last.rect.bottom - draft.bottomTrim))
        }
        val backgrounds = draft.bands.map { (band, range) ->
            ReaderBackground(band.color, Rect(band.left, range.first, band.left + band.width, range.second))
        }
        pages += ReaderPage(
            chapter.spineIndex, chapter.path, width, height, draft.firstOffset, offset,
            draft.sourceText.toString(), draft.firstCfi, draft.endCfi, draft.lines, draft.images, backgrounds, draft.slices,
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
    val bands = linkedMapOf<PageBand, Pair<Float, Float>>()
    val hasContent get() = lines.isNotEmpty() || images.isNotEmpty() || bands.isNotEmpty()

    fun recordAnchors(first: String?, end: String?) {
        firstCfi = firstCfi ?: first
        endCfi = end ?: endCfi
    }
}
