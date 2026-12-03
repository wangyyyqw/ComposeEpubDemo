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
        val top = place(line.rect.height)
        val delta = Offset(left, top - line.rect.top)
        val origin = line.layoutOrigin + delta
        draft.lines += line.copy(
            rect = line.rect.translate(delta), baseline = line.baseline + delta.y, layoutOrigin = origin,
        )
        val imageDelta = Offset(origin.x, delta.y)
        for (image in measured.images) draft.images += image.copy(rect = image.rect.translate(imageDelta))
        addTextSlice(line, origin, top)
        draft.sourceText.append(measured.sourceText)
        draft.recordAnchors(line.firstCfi, line.endCfi)
        offset = line.endOffset
    }

    fun image(node: StyledElement, image: ResolvedImage, box: FlowBox) {
        if (image.size.width <= 0f || image.size.height <= 0f) return
        val top = place(image.size.height)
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

    private fun place(extent: Float): Float {
        var top = (used + leading + pendingMargin).coerceAtLeast(0f)
        if (top + extent > height && draft.hasContent) {
            writePage()
            top = leading.coerceAtLeast(0f)
        }
        if (!draft.hasContent) top = top.coerceAtMost((height - extent).coerceAtLeast(0f))
        used = top + extent
        paintBands((top - maxOf(leading, 0f)).coerceAtLeast(0f), used)
        leading = 0f
        clearMargin()
        return top
    }

    private fun paintBands(top: Float, bottom: Float) {
        if (bottom <= top) return
        for (band in activeBands) {
            val range = draft.bands[band]
            draft.bands[band] = if (range == null) top to bottom else range.first to maxOf(range.second, bottom)
        }
    }

    private fun addTextSlice(line: ReaderLine, origin: Offset, top: Float) {
        val last = draft.slices.lastOrNull()
        if (last?.layout === line.textLayout && last.origin.x == origin.x &&
            abs(last.origin.y - origin.y) < 0.01f && abs(last.bottom - top) < 0.01f
        ) {
            draft.slices[draft.slices.lastIndex] = last.copy(bottom = used)
        } else {
            draft.slices += ReaderTextSlice(line.textLayout, origin, top, used)
        }
    }

    private fun clearMargin() {
        positiveMargin = 0f
        negativeMargin = 0f
    }

    private fun writePage() {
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
