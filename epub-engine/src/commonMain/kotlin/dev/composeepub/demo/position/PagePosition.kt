package dev.composeepub.demo.position

import androidx.compose.ui.geometry.Offset
import dev.composeepub.demo.layout.expandedTo
import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.ReaderGallery
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderSourceAlias
import dev.composeepub.demo.layout.ReaderSourceMarkerKind
import dev.composeepub.demo.layout.ReaderVerticalGlyph
import dev.composeepub.demo.layout.ReaderSourceRun
import dev.composeepub.demo.layout.sourceBoundary
import dev.composeepub.demo.layout.justifyGraphemeBoundaries

/** 页内命中对应的章节 UTF-16 偏移、原文节点和实际绘制区域。 */
data class ReaderPageHit(
    val offset: Int,
    val point: DocumentPoint,
    val cfi: String?,
    val rect: Rect,
)

/** [position] 以正文区左上角为原点，单位为 CSS px。 */
fun ReaderPage.hitTest(position: Offset, index: ChapterCfiIndex): ReaderPageHit? {
    hitImage(position)?.let { return it }
    if (!viewport.contains(position)) return null
    hitInlineBox(position, hasContent = false)?.let { return it }
    hitGallery(position, index)?.let { return it }
    for (line in positionLines().asReversed()) {
        val local = localPoint(position, line.paintGroupId)
        if (!line.rect.contains(local)) continue
        val glyph = line.sourceGlyphs(Int.MIN_VALUE, Int.MAX_VALUE).firstOrNull { it.rect.contains(local) } ?: continue
        val rect = visualBounds(glyph.rect, line.paintGroupId).intersect(viewport)
        return ReaderPageHit(glyph.offset, glyph.point, index.pointAt(glyph.point.sourcePath, glyph.point.offset), rect)
    }
    return hitInlineBox(position, hasContent = true)
}

private fun ReaderPage.hitImage(position: Offset): ReaderPageHit? {
    // 透明度只影响合成，保留透明内容的 CFI 命中。显式层级才改变图片的文档顺序。
    val ordered = if (images.size > 1 && paintGroups.any { it.zIndex != 0 }) {
        paintPlan.imagesInPaintOrder() + images.filter { it.fullPagePaint != null }
    } else images
    for (image in ordered.asReversed()) {
        val path = image.domPath ?: continue
        val clip = blockImageClips[image.paintOrder]
        val area = if (clip?.bleed?.any == true) viewport.expandedTo(clip.paper, clip.bleed) else viewport
        if (!area.contains(position) || !image.contentRect.contains(localPoint(position, image.paintGroupId))) continue
        val rect = visualBounds(image.contentRect, image.paintGroupId).intersect(area)
        return ReaderPageHit(image.anchorOffset, DocumentPoint(path, null), image.cfi, rect)
    }
    return null
}

private fun ReaderPage.hitInlineBox(position: Offset, hasContent: Boolean): ReaderPageHit? {
    for (box in inlineBoxes.asReversed()) {
        if (box.hasContent != hasContent) continue
        val path = box.domPath ?: continue
        if (!box.rect.contains(localPoint(position, box.paintGroupId))) continue
        val rect = visualBounds(box.rect, box.paintGroupId).intersect(viewport)
        return ReaderPageHit(box.anchorOffset, DocumentPoint(path, null), box.cfi, rect)
    }
    return null
}

private fun ReaderPage.hitGallery(position: Offset, index: ChapterCfiIndex): ReaderPageHit? {
    for (gallery in galleries.asReversed()) {
        val frame = gallery.visibleFrame ?: continue
        if (gallery.scale <= 0f || gallery.contentHeight <= 0f) continue
        val local = localPoint(position, gallery.paintGroupId)
        val clip = gallery.rect.copy(bottom = gallery.rect.top + gallery.contentHeight)
        if (!clip.contains(local)) continue
        val left = gallery.rect.left + gallery.rect.width * (1f - gallery.scale) / 2f
        val x = gallery.rect.left + (local.x - left) / gallery.scale
        val y = (local.y - gallery.rect.top) / gallery.scale
        for ((pageIndex, page) in frame.pages.withIndex()) {
            val pageTop = frame.pageTops[pageIndex]
            val localY = y - pageTop
            if (localY !in 0f..page.viewportHeight.toFloat()) continue
            val hit = page.hitTest(Offset(x, localY), index) ?: continue
            val rect = gallery.mapFrameRect(hit.rect, pageTop).intersect(clip)
            return hit.copy(rect = visualBounds(rect, gallery.paintGroupId).intersect(viewport))
        }
    }
    return null
}

/** 取得章内 UTF-16 半开区间覆盖的字形和行内图片框，按原文顺序返回。 */
fun ReaderPage.boundsForRange(start: Int, end: Int): List<Rect> {
    if (start >= end) return emptyList()
    val viewport = viewport
    val sourceLines = positionLines()
    val text = sourceLines.asSequence().filter { line -> line.sourceRuns.any { it.firstOffset < end && it.endOffset > start } }
        .flatMap { line -> line.sourceGlyphs(start, end).map { it.offset to visualBounds(it.rect, line.paintGroupId) } }
    val imageOffsets = sourceLines.asSequence().flatMap { it.sourceMarkers.asSequence() }
        .filter { it.kind == ReaderSourceMarkerKind.Image && it.firstOffset in start until end && it.endOffset > it.firstOffset }
        .mapNotNull { it.domPath }.toSet()
    val objects = images.asSequence().filter { it.domPath in imageOffsets }
        .map { it.anchorOffset to visualBounds(it.contentRect, it.paintGroupId) }
    val frameBounds = galleries.asSequence().filter { it.startOffset < end && it.endOffset > start }.flatMap { gallery ->
        gallery.visibleBounds { it.boundsForRange(start, end) }.map { gallery.startOffset to visualBounds(it, gallery.paintGroupId) }
    }
    return (text + objects + frameBounds).sortedBy { it.first }.mapNotNull { (_, bounds) ->
        bounds.intersect(viewport).takeUnless(Rect::isEmpty)
    }.toList()
}

/** 原文区间按节点相交，图片使用元素锚点；换行没有可绘制字形，不虚构矩形。 */
internal fun ReaderPage.boundsForDocumentRange(range: DocumentRange): List<Rect> {
    val text = positionLines().asSequence().flatMap { line ->
        line.sourceGlyphs(Int.MIN_VALUE, Int.MAX_VALUE).filter { glyph ->
            // 逐片段判交，不能用跨节点包围区间覆盖中间隐藏内容。
            (glyph.point.sourceOrder(range.end) < 0 && range.start.sourceOrder(glyph.endPoint) < 0) ||
                glyph.aliases.any { alias ->
                    DocumentPoint(alias.domPath, alias.domStart).sourceOrder(range.end) < 0 &&
                        range.start.sourceOrder(DocumentPoint(alias.domPath, alias.domEnd)) < 0
                }
        }.map { it.point to visualBounds(it.rect, line.paintGroupId) }
    }
    val objects = images.asSequence().mapNotNull { image ->
        val point = image.domPath?.let { DocumentPoint(it, null) } ?: return@mapNotNull null
        if (range.start.sourceOrder(point) > 0 || point.sourceOrder(range.end) >= 0) return@mapNotNull null
        point to visualBounds(image.contentRect, image.paintGroupId)
    }
    val atomicObjects = inlineBoxes.asSequence().mapNotNull { box ->
        if (box.hasContent) return@mapNotNull null
        val point = box.domPath?.let { DocumentPoint(it, null) } ?: return@mapNotNull null
        if (range.start.sourceOrder(point) > 0 || point.sourceOrder(range.end) >= 0) return@mapNotNull null
        point to visualBounds(box.rect, box.paintGroupId)
    }
    val galleryObjects = galleries.asSequence().flatMap { gallery ->
        gallery.visibleBounds { it.boundsForDocumentRange(range) }.map { DocumentPoint(gallery.sourcePath, null) to visualBounds(it, gallery.paintGroupId) }
    }
    return (text + objects + atomicObjects + galleryObjects).sortedWith { first, last -> first.first.sourceOrder(last.first) }
        .mapNotNull { (_, bounds) -> bounds.intersect(viewport).takeUnless(Rect::isEmpty) }.toList()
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
internal fun DocumentPoint.sourceOrder(other: DocumentPoint): Int {
    for (index in 0 until minOf(sourcePath.size, other.sourcePath.size)) {
        val order = sourcePath[index].compareTo(other.sourcePath[index])
        if (order != 0) return order
    }
    val depth = sourcePath.size.compareTo(other.sourcePath.size)
    return if (depth != 0) depth else (offset ?: 0).compareTo(other.offset ?: 0)
}

private val ReaderPage.viewport: Rect get() = Rect(0f, 0f, viewportWidth.toFloat(), viewportHeight.toFloat())

private data class SourceGlyph(
    val offset: Int,
    val point: DocumentPoint,
    val endPoint: DocumentPoint,
    val rect: Rect,
    val aliases: List<ReaderSourceAlias>,
)

private fun ReaderLine.sourceGlyphs(start: Int, end: Int): Sequence<SourceGlyph> = sequence {
    val text = textLayout.layoutInput.text.text
    val clusters = if (writingMode == CssWritingMode.HorizontalTb) {
        justifyGraphemeBoundaries(text.substring(layoutStart, layoutEnd), {}).map { it + layoutStart }
    } else null
    var verticalIndex = 0
    for (run in sourceRuns) {
        if (run.textMap != null) {
            yieldAll(mappedSourceGlyphs(run, start, end, clusters))
            continue
        }
        val first = maxOf(start, run.firstOffset)
        val last = minOf(end, run.endOffset)
        if (first >= last) continue

        val layoutEnd = run.layoutStart + last - run.firstOffset
        var layoutOffset = run.layoutStart + first - run.firstOffset
        if (clusters != null) {
            layoutOffset = maxOf(run.layoutStart, clusters.last { it <= layoutOffset })
        } else if (layoutOffset > run.layoutStart && text[layoutOffset].isLowSurrogate()) layoutOffset--
        while (layoutOffset < layoutEnd) {
            val delta = layoutOffset - run.layoutStart
            val point = DocumentPoint(run.domPath, run.domStart + delta)
            val bounds = if (writingMode == CssWritingMode.HorizontalTb) {
                textLayout.getBoundingBox(layoutOffset).translate(layoutOrigin)
            } else {
                while (verticalIndex < verticalGlyphs.size && verticalGlyphs[verticalIndex].layoutEnd <= layoutOffset) verticalIndex++
                verticalGlyphs.getOrNull(verticalIndex)?.takeIf { layoutOffset >= it.layoutStart }
                    ?.verticalPositionRect(layoutOffset, text) ?: Rect.Zero
            }.intersect(rect)
            val surrogatePair = text[layoutOffset].isHighSurrogate() &&
                text.getOrNull(layoutOffset + 1)?.isLowSurrogate() == true
            layoutOffset = clusters?.first { it > layoutOffset } ?: (layoutOffset + if (surrogatePair) 2 else 1)
            // 多个原始空白折成一个显示空格时，整个原始区间都指向该字形。
            val domEnd = if (layoutOffset >= run.layoutEnd) run.domEnd else run.domStart + layoutOffset - run.layoutStart
            if (!bounds.isEmpty) yield(SourceGlyph(
                run.firstOffset + delta, point, DocumentPoint(run.domPath, domEnd), bounds,
                if (run.aliases.isEmpty()) emptyList() else run.aliases.filter { it.layoutOffset == run.layoutStart + delta },
            ))
        }
    }
}

/** 扩展空格共用真实 tab 区间；零来源的插入断点没有字形锚点。 */
private fun ReaderLine.mappedSourceGlyphs(
    run: ReaderSourceRun, start: Int, end: Int, clusters: List<Int>?,
): Sequence<SourceGlyph> = sequence {
    val text = textLayout.layoutInput.text.text
    var layout = run.layoutStart
    while (layout < run.layoutEnd) {
        val next = minOf(run.layoutEnd, clusters?.first { it > layout } ?: (layout +
            if (text[layout].isHighSurrogate() && text.getOrNull(layout + 1)?.isLowSurrogate() == true) 2 else 1))
        val sourceStart = run.sourceBoundary(layout)
        val sourceEnd = run.sourceBoundary(next, ceiling = true)
        if (sourceStart < sourceEnd && run.firstOffset + sourceStart < end && run.firstOffset + sourceEnd > start) {
            val bounds = if (writingMode == CssWritingMode.HorizontalTb) {
                textLayout.getBoundingBox(layout).translate(layoutOrigin)
            } else verticalGlyphs.firstOrNull { layout >= it.layoutStart && layout < it.layoutEnd }
                ?.verticalPositionRect(layout, text) ?: Rect.Zero
            val clipped = bounds.intersect(rect)
            if (!clipped.isEmpty) yield(SourceGlyph(run.firstOffset + sourceStart,
                DocumentPoint(run.domPath, run.domStart + sourceStart),
                DocumentPoint(run.domPath, if (sourceEnd == run.endOffset - run.firstOffset) run.domEnd else run.domStart + sourceEnd),
                clipped, run.aliases.filter { it.layoutOffset == layout }))
        }
        layout = next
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
