package dev.composeepub.demo.position

import androidx.compose.ui.geometry.Offset
import dev.composeepub.demo.layout.expandedTo
import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.ReaderGallery
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderSourceMarkerKind
import dev.composeepub.demo.layout.ReaderVerticalGlyph
import dev.composeepub.demo.layout.ReaderSourceRun
import dev.composeepub.demo.layout.sourceBoundary
import dev.composeepub.demo.layout.isSimpleGrapheme
import dev.composeepub.demo.layout.justifyGraphemeBoundaries

/** 页内命中对应的章节 UTF-16 偏移、原文节点和实际绘制区域。 */
data class ReaderPageHit(
    val offset: Int,
    val point: DocumentPoint,
    val cfi: String?,
    val rect: Rect,
)

/** [position] 以正文区左上角为原点，单位为 CSS px。 */
fun ReaderPage.hitTest(position: Offset, index: ChapterCfiIndex): ReaderPageHit? =
    PageHitTest(this, index, position, excludedPointerPaths).find()

/** 只在候选实际重叠时比较层级。文字、图片、行内盒和图集共用前景绘制顺序。 */
private class PageHitTest(
    val page: ReaderPage, val index: ChapterCfiIndex, val position: Offset, val excluded: Set<List<Int>>,
) {
    private var best: ReaderPageHit? = null
    private var groupId: Int? = null
    private var order = 0
    private val viewport = page.viewport

    fun find(): ReaderPageHit? {
        if (viewport.contains(position)) {
            hitLines()
            if (page.inlineBoxes.isNotEmpty()) hitInlineBoxes()
            if (page.galleries.isNotEmpty()) hitGalleries()
        }
        if (page.images.isNotEmpty()) hitImages()
        return best
    }

    private fun above(group: Int?, paintOrder: Int): Boolean {
        if (best == null) return true
        if (group == groupId) return paintOrder > order
        return page.paintPlan.drawsAbove(group, paintOrder, groupId, order)
    }

    private fun select(hit: ReaderPageHit, group: Int?, paintOrder: Int) {
        best = hit
        groupId = group
        order = paintOrder
    }

    private fun hitLines() {
        for (line in page.positionLines().asReversed()) {
            val local = page.localPoint(position, line.paintGroupId)
            if (!line.rect.contains(local) || !above(line.paintGroupId, line.paintOrder)) continue
            val hit = hitLine(line, local) ?: continue
            select(hit, line.paintGroupId, line.paintOrder)
            if (page.paintGroups.isEmpty() && page.tableLines.isEmpty()) break
        }
    }

    private fun hitLine(line: ReaderLine, local: Offset): ReaderPageHit? {
        line.visitSourceGlyphs { run, delta, bounds ->
            if (!bounds.contains(local) || run.domPath in excluded) return@visitSourceGlyphs
            val point = DocumentPoint(run.domPath, run.domStart + delta)
            val rect = page.visualBounds(bounds, line.paintGroupId).intersect(viewport)
            return ReaderPageHit(run.firstOffset + delta, point, index.pointAt(point.sourcePath, point.offset), rect)
        }
        return null
    }

    private fun hitImages() {
        for (image in page.images.asReversed()) {
            val path = image.domPath ?: continue
            val clip = page.blockImageClips[image.paintOrder]
            val area = if (clip?.bleed?.any == true) viewport.expandedTo(clip.paper, clip.bleed) else viewport
            if (!area.contains(position) || !image.contentRect.contains(page.localPoint(position, image.paintGroupId))) continue
            if (path in excluded || !above(image.paintGroupId, image.paintOrder)) continue
            val rect = page.visualBounds(image.contentRect, image.paintGroupId).intersect(area)
            select(ReaderPageHit(image.anchorOffset, DocumentPoint(path, null), image.cfi, rect), image.paintGroupId, image.paintOrder)
        }
    }

    private fun hitInlineBoxes() {
        for (box in page.inlineBoxes.asReversed()) {
            val path = box.domPath ?: continue
            if (!box.rect.contains(page.localPoint(position, box.paintGroupId))) continue
            // 非空盒的背景只承接内容空隙，优先保留内部文字、图片的精确来源。
            val paintOrder = if (box.hasContent) Int.MIN_VALUE else box.paintOrder
            if (path in excluded || !above(box.paintGroupId, paintOrder)) continue
            val rect = page.visualBounds(box.rect, box.paintGroupId).intersect(viewport)
            select(ReaderPageHit(box.anchorOffset, DocumentPoint(path, null), box.cfi, rect), box.paintGroupId, paintOrder)
        }
    }

    private fun hitGalleries() {
        for (gallery in page.galleries.asReversed()) {
            val frame = gallery.visibleFrame ?: continue
            if (gallery.scale <= 0f || gallery.contentHeight <= 0f) continue
            val local = page.localPoint(position, gallery.paintGroupId)
            val clip = gallery.rect.copy(bottom = gallery.rect.top + gallery.contentHeight)
            if (!clip.contains(local) || !above(gallery.paintGroupId, gallery.paintOrder)) continue
            val left = gallery.rect.left + gallery.rect.width * (1f - gallery.scale) / 2f
            val x = gallery.rect.left + (local.x - left) / gallery.scale
            val y = (local.y - gallery.rect.top) / gallery.scale
            for ((pageIndex, child) in frame.pages.withIndex()) {
                val pageTop = frame.pageTops[pageIndex]
                val localY = y - pageTop
                if (localY !in 0f..child.viewportHeight.toFloat()) continue
                val hit = PageHitTest(child, index, Offset(x, localY), excluded).find() ?: continue
                val rect = gallery.mapFrameRect(hit.rect, pageTop).intersect(clip)
                select(hit.copy(rect = page.visualBounds(rect, gallery.paintGroupId).intersect(viewport)),
                    gallery.paintGroupId, gallery.paintOrder)
                break
            }
        }
    }
}

/** 取得章内 UTF-16 半开区间覆盖的字形和行内图片框，按原文顺序返回。 */
fun ReaderPage.boundsForRange(start: Int, end: Int): List<Rect> {
    if (start >= end) return emptyList()
    val viewport = viewport
    val sourceLines = positionLines()
    val ordered = mutableListOf<Pair<Int, Rect>>()
    for (line in sourceLines) {
        line.visitSourceGlyphs(start, end) { run, delta, bounds ->
            ordered += run.firstOffset + delta to visualBounds(bounds, line.paintGroupId)
        }
    }
    if (images.isNotEmpty()) {
        val imagePaths = sourceLines.asSequence().flatMap { it.sourceMarkers.asSequence() }
            .filter { it.kind == ReaderSourceMarkerKind.Image && it.firstOffset in start until end && it.endOffset > it.firstOffset }
            .mapNotNull { it.domPath }.toSet()
        for (image in images) if (image.domPath in imagePaths) {
            ordered += image.anchorOffset to visualBounds(image.contentRect, image.paintGroupId)
        }
    }
    for (gallery in galleries) {
        if (gallery.startOffset >= end || gallery.endOffset <= start) continue
        for (bounds in gallery.visibleBounds { it.boundsForRange(start, end) }) {
            ordered += gallery.startOffset to visualBounds(bounds, gallery.paintGroupId)
        }
    }
    ordered.sortBy { it.first }
    return ordered.mapNotNull { (_, bounds) ->
        bounds.intersect(viewport).takeUnless(Rect::isEmpty)
    }
}

/** 原文区间按节点相交，图片使用元素锚点；换行没有可绘制字形，不虚构矩形。 */
internal fun ReaderPage.boundsForDocumentRange(range: DocumentRange): List<Rect> {
    val viewport = viewport
    val ordered = mutableListOf<Pair<DocumentPoint, Rect>>()
    for (line in positionLines()) {
        line.visitSourceGlyphs(range = range) { run, delta, bounds ->
            ordered += DocumentPoint(run.domPath, run.domStart + delta) to visualBounds(bounds, line.paintGroupId)
        }
    }
    for (image in images) {
        val point = DocumentPoint(image.domPath ?: continue, null)
        if (range.start.sourceOrder(point) <= 0 && point.sourceOrder(range.end) < 0) {
            ordered += point to visualBounds(image.contentRect, image.paintGroupId)
        }
    }
    for (box in inlineBoxes) {
        if (box.hasContent) continue
        val point = DocumentPoint(box.domPath ?: continue, null)
        if (range.start.sourceOrder(point) <= 0 && point.sourceOrder(range.end) < 0) {
            ordered += point to visualBounds(box.rect, box.paintGroupId)
        }
    }
    for (gallery in galleries) {
        val point = DocumentPoint(gallery.sourcePath, null)
        for (bounds in gallery.visibleBounds { it.boundsForDocumentRange(range) }) {
            ordered += point to visualBounds(bounds, gallery.paintGroupId)
        }
    }
    ordered.sortWith { first, last -> first.first.sourceOrder(last.first) }
    return ordered.mapNotNull { (_, bounds) -> bounds.intersect(viewport).takeUnless(Rect::isEmpty) }
}

private inline fun ReaderGallery.visibleBounds(bounds: (ReaderPage) -> List<Rect>): List<Rect> {
    val frame = visibleFrame ?: return emptyList()
    val clip = rect.copy(bottom = rect.top + contentHeight)
    return buildList {
        for ((index, page) in frame.pages.withIndex()) {
            for (local in bounds(page)) {
                val mapped = mapFrameRect(local, frame.pageTops[index]).intersect(clip)
                if (!mapped.isEmpty) add(mapped)
            }
        }
    }
}

internal fun ReaderGallery.mapFrameRect(rect: Rect, pageTop: Float): Rect {
    val left = this.rect.left + this.rect.width * (1f - scale) / 2f
    return Rect(
        left + (rect.left - this.rect.left) * scale,
        this.rect.top + (pageTop + rect.top) * scale,
        left + (rect.right - this.rect.left) * scale,
        this.rect.top + (pageTop + rect.bottom) * scale,
    )
}

/** 元素位置位于其子树之前；文本偏移仍按原文 UTF-16 计数。 */
internal fun DocumentPoint.sourceOrder(other: DocumentPoint): Int = sourceOrder(other.sourcePath, other.offset ?: 0)

private fun DocumentPoint.sourceOrder(path: List<Int>, at: Int): Int {
    for (index in 0 until minOf(sourcePath.size, path.size)) {
        val order = sourcePath[index].compareTo(path[index])
        if (order != 0) return order
    }
    val depth = sourcePath.size.compareTo(path.size)
    return if (depth != 0) depth else (offset ?: 0).compareTo(at)
}

private val ReaderPage.viewport: Rect get() = Rect(0f, 0f, viewportWidth.toFloat(), viewportHeight.toFloat())

/** 先排除无关来源，再取字形框。跨节点折叠的空格按各自片段判交，不能包含中间隐藏的节点。 */
private fun DocumentRange.intersects(run: ReaderSourceRun): Boolean =
    intersects(run.domPath, run.domStart, run.domEnd) || run.aliases.any { intersects(it.domPath, it.domStart, it.domEnd) }

private fun DocumentRange.intersects(run: ReaderSourceRun, layout: Int, startDelta: Int, endDelta: Int): Boolean {
    val until = if (endDelta == run.endOffset - run.firstOffset) run.domEnd else run.domStart + endDelta
    if (intersects(run.domPath, run.domStart + startDelta, until)) return true
    return run.aliases.any {
        it.layoutOffset == layout && intersects(it.domPath, it.domStart, it.domEnd)
    }
}

private fun DocumentRange.intersects(path: List<Int>, first: Int, last: Int): Boolean =
    end.sourceOrder(path, first) > 0 && start.sourceOrder(path, last) < 0

private inline fun ReaderLine.visitSourceGlyphs(
    start: Int = Int.MIN_VALUE, end: Int = Int.MAX_VALUE, range: DocumentRange? = null,
    visit: (ReaderSourceRun, Int, Rect) -> Unit,
) {
    var cursor: GlyphCursor? = null
    for (run in sourceRuns) {
        if (run.firstOffset >= end || run.endOffset <= start) continue
        if (range != null && !range.intersects(run)) continue
        val glyphs = cursor ?: GlyphCursor(this).also { cursor = it }
        val first = maxOf(start, run.firstOffset) - run.firstOffset
        val last = minOf(end, run.endOffset) - run.firstOffset
        glyphs.visitRun(run, first, last, range, visit)
    }
}

private inline fun GlyphCursor.visitRun(
    run: ReaderSourceRun, first: Int, last: Int, range: DocumentRange?,
    visit: (ReaderSourceRun, Int, Rect) -> Unit,
) {
    // 扩展 tab 可能跨行共享原文码元，插入断点则没有来源。只对恒等映射直接截取排版区间。
    val from = if (run.textMap == null) run.layoutStart + first else run.layoutStart
    val until = if (run.textMap == null) run.layoutStart + last else run.layoutEnd
    var layout = startAt(from, run.layoutStart)
    while (layout < until) {
        val next = minOf(run.layoutEnd, nextAfter(layout))
        val delta = run.sourceBoundary(layout)
        val limit = run.sourceBoundary(next, ceiling = true)
        if (delta < limit && delta < last && limit > first &&
            (range == null || range.intersects(run, layout, delta, limit))) {
            val bounds = bounds(layout)
            if (!bounds.isEmpty) visit(run, delta, bounds)
        }
        layout = next
    }
}

/** 每行只切分一次。复杂字簇从选区起点顺序推进，避免逐字从行首查找边界。 */
private class GlyphCursor(private val line: ReaderLine) {
    private val text = line.textLayout.layoutInput.text.text
    private val horizontal = line.writingMode == CssWritingMode.HorizontalTb
    private val clusters = if (horizontal && (line.layoutStart until line.layoutEnd).any { !text[it].isSimpleGrapheme() }) {
        justifyGraphemeBoundaries(text.substring(line.layoutStart, line.layoutEnd)) {}
    } else null
    private var cluster = 0
    private var verticalIndex = 0

    fun startAt(offset: Int, minimum: Int): Int {
        if (clusters == null) {
            return if (!horizontal && offset > minimum && text[offset].isLowSurrogate()) offset - 1 else offset
        }
        val found = clusters.binarySearch(offset - line.layoutStart)
        cluster = if (found < 0) -found - 2 else found
        return maxOf(minimum, line.layoutStart + clusters[cluster])
    }

    fun nextAfter(offset: Int): Int {
        if (clusters != null) return line.layoutStart + clusters[++cluster]
        val pair = !horizontal && text[offset].isHighSurrogate() && text.getOrNull(offset + 1)?.isLowSurrogate() == true
        return offset + if (pair) 2 else 1
    }

    fun bounds(offset: Int): Rect {
        if (horizontal) return line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin).intersect(line.rect)
        val glyphs = line.verticalGlyphs
        while (verticalIndex < glyphs.size && glyphs[verticalIndex].layoutEnd <= offset) verticalIndex++
        val glyph = glyphs.getOrNull(verticalIndex) ?: return Rect.Zero
        if (offset < glyph.layoutStart) return Rect.Zero
        return glyph.verticalPositionRect(offset, text).intersect(line.rect)
    }
}

/** 合并数字共用一个 advance cell；内部按码点等分纵向位置，代理对始终占完整一格。 */
internal fun ReaderVerticalGlyph.verticalPositionRect(offset: Int, text: String): Rect {
    var cursor = layoutStart
    var count = 0
    var ordinal = 0
    while (cursor < layoutEnd) {
        if (cursor <= offset) ordinal = count
        cursor += if (text[cursor].isHighSurrogate() && text.getOrNull(cursor + 1)?.isLowSurrogate() == true) 2 else 1
        count++
    }
    if (count == 1) return rect
    return Rect(rect.left, rect.top + rect.height * ordinal / count, rect.right, rect.top + rect.height * (ordinal + 1) / count)
}
