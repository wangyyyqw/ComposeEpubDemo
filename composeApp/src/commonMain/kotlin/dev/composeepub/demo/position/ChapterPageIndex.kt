package dev.composeepub.demo.position

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderSourceMarkerKind

/** 同一页的原文范围几何；页号从零开始，矩形使用页内 CSS 像素。 */
data class ChapterPageBounds(val pageIndex: Int, val rects: List<Rect>)

/** 一次章节分页结果的原文定位桥；重排后应使用新页面重新建立。 */
class ChapterPageIndex(chapter: EpubChapter, pages: List<ReaderPage>) {
    private val cfiIndex = ChapterCfiIndex(chapter)
    private val pages = pages.toList()
    private val anchors: List<PageSourceAnchor>

    init {
        require(this.pages.all { it.spineIndex == chapter.spineIndex && it.chapterPath == chapter.path }) {
            "分页结果必须属于同一章节"
        }
        anchors = this.pages.flatMapIndexed { pageIndex, page -> page.sourceAnchors(pageIndex) }
            .sortedWith { first, last -> first.start.sourceOrder(last.start) }
    }

    /** 返回章内零基页号。无显示来源的有效点向后定位，章尾则回到最后一个来源页。 */
    fun pageForPoint(point: DocumentPoint): Int? {
        if (!isValid(point)) return null
        var first = 0
        var last = anchors.size
        while (first < last) {
            val middle = (first + last) ushr 1
            if (anchors[middle].start.sourceOrder(point) < 0) first = middle + 1 else last = middle
        }
        val next = anchors.getOrNull(first)
        if (next?.start == point) return next.pageIndex
        val previous = anchors.getOrNull(first - 1)
        if (previous != null && point.sourceOrder(previous.end) < 0) return previous.pageIndex
        return next?.pageIndex ?: previous?.pageIndex
    }

    /** 点 CFI 定位到对应页；范围 CFI 定位到起点。其他章节或无效 CFI 返回空值。 */
    fun pageForCfi(cfi: String): Int? =
        (cfiIndex.resolve(cfi) ?: cfiIndex.resolveRange(cfi)?.start)?.let(::pageForPoint)

    /** 返回该页第一个实际原文来源的点 CFI；纯图和硬换行也可作锚点，无来源页或非法页返回空值。 */
    fun cfiForPage(pageIndex: Int): String? = anchors.firstOrNull { it.pageIndex == pageIndex }?.start?.let {
        cfiIndex.pointAt(it.sourcePath, it.offset)
    }

    /** 半开原文范围覆盖的实际字形及图片框；无效、反向或空范围返回空列表。 */
    fun boundsForRange(range: DocumentRange): List<ChapterPageBounds> {
        if (!isValid(range.start) || !isValid(range.end) || range.start.sourceOrder(range.end) >= 0) return emptyList()
        return pages.mapIndexedNotNull { pageIndex, page ->
            page.boundsForDocumentRange(range).takeIf { it.isNotEmpty() }?.let { ChapterPageBounds(pageIndex, it) }
        }
    }

    fun boundsForCfiRange(cfi: String): List<ChapterPageBounds> =
        cfiIndex.resolveRange(cfi)?.let(::boundsForRange).orEmpty()

    /** 沿用页内图片优先及生成内容不命中的规则。 */
    fun hitTest(pageIndex: Int, position: Offset): ReaderPageHit? = pages.getOrNull(pageIndex)?.hitTest(position, cfiIndex)

    private fun isValid(point: DocumentPoint): Boolean = cfiIndex.pointAt(point.sourcePath, point.offset) != null
}

private data class PageSourceAnchor(val pageIndex: Int, val start: DocumentPoint, val end: DocumentPoint)

private fun ReaderPage.sourceAnchors(pageIndex: Int): List<PageSourceAnchor> = buildList {
    for (line in lines) {
        for (run in line.sourceRuns) {
            add(PageSourceAnchor(
                pageIndex, DocumentPoint(run.domPath, run.domStart), DocumentPoint(run.domPath, run.domEnd),
            ))
            for (alias in run.aliases) add(PageSourceAnchor(
                pageIndex, DocumentPoint(alias.domPath, alias.domStart), DocumentPoint(alias.domPath, alias.domEnd),
            ))
        }
        for (marker in line.sourceMarkers) {
            val path = marker.domPath ?: continue
            if (marker.kind == ReaderSourceMarkerKind.HardBreak) add(PageSourceAnchor(
                pageIndex, DocumentPoint(path, marker.domStart), DocumentPoint(path, marker.domEnd),
            ))
        }
    }
    for (image in images) {
        val point = image.domPath?.let { DocumentPoint(it, null) } ?: continue
        add(PageSourceAnchor(pageIndex, point, point))
    }
}
