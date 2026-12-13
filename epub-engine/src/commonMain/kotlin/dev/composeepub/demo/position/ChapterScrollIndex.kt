package dev.composeepub.demo.position

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.layout.ReaderGallery
import dev.composeepub.demo.layout.ReaderImage
import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderSourceMarkerKind
import dev.composeepub.demo.layout.ScrollChapterLayout
import dev.composeepub.demo.layout.ScrollPageSegment

/** 页内连续滚动位置；offset 是该页切片内的 CSS px 纵坐标。 */
internal data class ScrollPosition(val pageIndex: Int, val offset: Float, val extent: Float)

/** 从滚动切片中的真实原文来源建立 CFI 与可见行之间的定位索引。 */
internal class ChapterScrollIndex(
    chapter: EpubChapter,
    layout: ScrollChapterLayout,
) {
    private val cfiIndex = ChapterCfiIndex(chapter)
    private val anchors = buildList {
        for (segment in layout.segments) addPageAnchors(chapter, segment)
    }.sortedWith { first, last ->
        val source = first.start.sourceOrder(last.start)
        if (source != 0) source else first.pageIndex.compareTo(last.pageIndex)
    }

    // 先按原文稳定排序，再按页分组。同高度的重复表头与正文仍按原顺序消歧。
    private val byPage = anchors.groupBy(ScrollSourceAnchor::pageIndex)

    fun positionForCfi(cfi: String, allowNearest: Boolean = true): ScrollPosition? {
        val point = cfiIndex.resolve(cfi) ?: cfiIndex.resolveRange(cfi)?.start ?: return null
        val selected = anchorFor(point, allowNearest) ?: return null
        return ScrollPosition(selected.pageIndex, selected.offset, selected.height)
    }

    private fun anchorFor(point: DocumentPoint, allowNearest: Boolean): ScrollSourceAnchor? {
        val normalized = point.normalizeSurrogate(chapterRoot = cfiIndexChapterRoot)
        val exact = anchors.firstOrNull { anchor ->
            if (normalized.offset == null) {
                anchor.start.sourcePath.size >= normalized.sourcePath.size &&
                    normalized.sourcePath.indices.all { anchor.start.sourcePath[it] == normalized.sourcePath[it] }
            } else {
                val start = anchor.start.offset ?: 0
                val end = anchor.end.offset ?: start
                anchor.start.sourcePath == normalized.sourcePath && normalized.offset >= start &&
                    (normalized.offset < end || start == end && normalized.offset == start)
            }
        }
        if (!allowNearest) return exact
        val next = exact ?: anchors.firstOrNull { it.start.sourceOrder(normalized) >= 0 }
        return next ?: anchors.lastOrNull { it.start.sourceOrder(normalized) <= 0 }
    }

    /** 返回该页在 [offset] 处首个可见来源的 CFI；页内空隙继续寻找下一行，不跳回页首。 */
    fun cfiAt(pageIndex: Int, offset: Float): String? {
        if (!offset.isFinite()) return null
        val page = byPage[pageIndex] ?: return null
        val selected = page.asSequence().filter { it.offset + it.height > offset }
            .minByOrNull(ScrollSourceAnchor::offset) ?: page.maxByOrNull(ScrollSourceAnchor::offset) ?: return null
        val point = selected.start.normalizeSurrogate(chapterRoot = cfiIndexChapterRoot)
        return cfiIndex.pointAt(point.sourcePath, point.offset)
    }

    // 保留原始章节 DOM，仅用于 UTF-16 代理对边界归一化。
    private val cfiIndexChapterRoot = chapter.root

    private data class ScrollSourceAnchor(
        val pageIndex: Int,
        val start: DocumentPoint,
        val end: DocumentPoint,
        val offset: Float,
        val height: Float,
    )

    private fun MutableList<ScrollSourceAnchor>.addPageAnchors(
        chapter: EpubChapter,
        segment: ScrollPageSegment,
    ) {
        addPageAnchors(chapter, segment.content, segment.pageIndex, originY = 0f, scale = 1f)
    }

    private fun MutableList<ScrollSourceAnchor>.addPageAnchors(
        chapter: EpubChapter,
        page: ReaderPage,
        pageIndex: Int,
        originY: Float,
        scale: Float,
    ) {
        for (line in page.positionLines()) addLineAnchors(chapter.root, line, pageIndex, originY, scale)
        for (image in page.images) addImageAnchor(image, pageIndex, originY, scale)
        for (gallery in page.galleries) addGalleryAnchors(chapter, gallery, pageIndex, originY, scale)
    }

    private fun MutableList<ScrollSourceAnchor>.addLineAnchors(
        chapterRoot: EpubElement,
        line: ReaderLine,
        pageIndex: Int,
        originY: Float,
        scale: Float,
    ) {
        val top = originY + line.rect.top * scale
        val height = (line.rect.height * scale).coerceAtLeast(0f)
        for (run in line.sourceRuns) {
            add(ScrollSourceAnchor(
                pageIndex,
                DocumentPoint(run.domPath, run.domStart).normalizeSurrogate(chapterRoot),
                DocumentPoint(run.domPath, run.domEnd),
                top,
                height,
            ))
            for (alias in run.aliases) add(ScrollSourceAnchor(
                pageIndex,
                DocumentPoint(alias.domPath, alias.domStart).normalizeSurrogate(chapterRoot),
                DocumentPoint(alias.domPath, alias.domEnd),
                top,
                height,
            ))
        }
        for (marker in line.sourceMarkers) {
            val path = marker.domPath ?: continue
            if (marker.kind != ReaderSourceMarkerKind.HardBreak && marker.kind != ReaderSourceMarkerKind.InlineBox) continue
            val start = marker.domStart
            val end = marker.domEnd
            val first = if (start != null) DocumentPoint(path, start).normalizeSurrogate(chapterRoot)
            else DocumentPoint(path, null)
            val last = if (end != null) DocumentPoint(path, end) else first
            add(ScrollSourceAnchor(pageIndex, first, last, top, height))
        }
    }

    private fun MutableList<ScrollSourceAnchor>.addImageAnchor(
        image: ReaderImage,
        pageIndex: Int,
        originY: Float,
        scale: Float,
    ) {
        val path = image.domPath ?: return
        add(ScrollSourceAnchor(
            pageIndex, DocumentPoint(path, null), DocumentPoint(path, null),
            originY + image.rect.top * scale, (image.rect.height * scale).coerceAtLeast(0f),
        ))
    }

    private fun MutableList<ScrollSourceAnchor>.addGalleryAnchors(
        chapter: EpubChapter,
        gallery: ReaderGallery,
        pageIndex: Int,
        originY: Float,
        scale: Float,
    ) {
        val frame = gallery.frames.firstOrNull() ?: return
        val scaleIn = gallery.scale * scale
        for ((index, child) in frame.pages.withIndex()) {
            val top = originY + (gallery.rect.top + frame.pageTops.getOrElse(index) { 0f } * gallery.scale) * scale
            addPageAnchors(chapter, child, pageIndex, top, scaleIn)
        }
        add(ScrollSourceAnchor(
            pageIndex,
            DocumentPoint(gallery.sourcePath, null),
            DocumentPoint(gallery.sourcePath, null),
            originY + gallery.rect.top * scale,
            (gallery.rect.height * scale).coerceAtLeast(0f),
        ))
    }
}

private fun DocumentPoint.normalizeSurrogate(chapterRoot: EpubElement): DocumentPoint {
    val offset = offset ?: return this
    val text = chapterRoot.nodeAt(sourcePath) as? EpubText ?: return this
    if (offset <= 0 || offset >= text.text.length || !text.text[offset].isLowSurrogate()) return this
    return copy(offset = offset - 1)
}

private fun EpubElement.nodeAt(path: List<Int>): EpubNode? {
    var node: EpubNode = this
    for (index in path) {
        node = (node as? EpubElement)?.children?.getOrNull(index) ?: return null
    }
    return node
}
