package dev.composeepub.demo.position

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderSourceMarkerKind

/** 同一页的原文范围几何；页号从零开始，矩形使用页内 CSS 像素。 */
data class ChapterPageBounds(val pageIndex: Int, val rects: List<Rect>)

/** 页首、页尾各自文字节点内的偏移。两个端点不一定来自同一个节点。 */
internal data class TextPageBoundary(val first: Int, val end: Int)

/** 一次章节分页结果的原文定位桥；重排后应使用新页面重新建立。 */
class ChapterPageIndex(chapter: EpubChapter, pages: List<ReaderPage>) {
    internal val cfiIndex = ChapterCfiIndex(chapter)
    private val spineIndex = chapter.spineIndex
    private val chapterPath = chapter.path
    private val pages = mutableListOf<ReaderPage>()
    private val pageCfis = mutableListOf<String?>()
    private var anchors = mutableListOf<PageSourceAnchor>()
    private var replayedStarts: MutableMap<String, Int>? = null
    private var pageOffset = 0
    internal val firstPageIndex: Int get() = pageOffset
    internal val replayedPageCount: Int get() = replayedStarts?.size ?: 0

    init { append(pages) }

    internal companion object {
        fun resumed(chapter: EpubChapter, firstPageIndex: Int): ChapterPageIndex =
            ChapterPageIndex(chapter, emptyList()).also { it.pageOffset = firstPageIndex }
    }

    /**
     * 仅回放本次真实封页已验证的普通文本来源，不复用旧字形、坐标或绘制对象。
     * 页面必须按 DOM 单调交付；任何交错、重复来源或复杂页面均交还通用索引。
     */
    internal fun replay(
        batch: List<ReaderPage>, checkpoint: (Int, ReaderPage) -> TextPageBoundary?, checkCancellation: () -> Unit,
    ): Boolean {
        if (batch.isEmpty()) return true
        val additions = mutableListOf<PageSourceAnchor>()
        val starts = mutableListOf<String>()
        for ((i, page) in batch.withIndex()) {
            checkCancellation()
            if (page.spineIndex != spineIndex || page.chapterPath != chapterPath) return false
            val number = pageOffset + pages.size + i
            val boundary = checkpoint(number, page) ?: return false
            val first = page.lines.firstOrNull()?.firstCfi ?: return false
            if (!page.appendPlainAnchors(number, boundary, additions, checkCancellation)) return false
            starts += first
        }
        val previous = anchors.lastOrNull()
        if (previous != null && previous.end.sourceOrder(additions.first().start) > 0) return false
        checkCancellation()
        // 只有单调的完整前缀可直接按页首定位；后续别名交错时通用追加路径会撤销快捷表。
        if (pages.isEmpty()) replayedStarts = mutableMapOf()
        replayedStarts?.let { lookup ->
            starts.forEachIndexed { i, cfi -> lookup.getOrPut(cfi) { pageOffset + pages.size + i } }
        }
        pages.addAll(batch)
        pageCfis.addAll(starts)
        anchors.addAll(additions)
        return true
    }

    /** 仅供同一分页任务在主 scope 追加稳定批次；不重新解析 DOM，也不替换既有页实例。 */
    internal fun append(batch: List<ReaderPage>, checkCancellation: () -> Unit = {}) {
        checkCancellation()
        val order = Comparator<PageSourceAnchor> { first, last ->
            checkCancellation()
            first.start.sourceOrder(last.start)
        }
        val visibleCfis = ArrayList<String?>(batch.size)
        val additions = batch.flatMapIndexed { index, page ->
            checkCancellation()
            require(page.spineIndex == spineIndex && page.chapterPath == chapterPath) {
                "分页结果必须属于同一章节"
            }
            val number = pageOffset + pages.size + index
            val sources = page.sourceAnchors(number, checkCancellation)
            val visible = page.visibleCfi(cfiIndex, checkCancellation)
            val background = if (sources.isEmpty() && visible == null) {
                page.backgroundPoint(number, cfiIndex, checkCancellation)
            } else null
            visibleCfis.add(visible ?: background?.let { cfiIndex.pointAt(it.sourcePath) })
            if (background == null) sources else listOf(PageSourceAnchor(number, background, background))
        }.sortedWith(order)
        val previous = anchors.lastOrNull()
        // 正常 DOM 顺序只追加；别名来源等交错情况才合并排序，不能用聚合 offset 推断。
        val merged = if (previous != null && additions.firstOrNull()?.let { order.compare(previous, it) > 0 } == true) {
            ArrayList<PageSourceAnchor>(anchors.size + additions.size).apply {
                addAll(anchors)
                addAll(additions)
                sortWith(order)
            }
        } else null
        // 取消只能发生在局部准备阶段；已交付页面和来源一起提交，不能留下半批索引。
        checkCancellation()
        replayedStarts = null
        pages.addAll(batch)
        pageCfis.addAll(visibleCfis)
        if (merged != null) anchors = merged else anchors.addAll(additions)
    }

    /** 返回章内零基页号。无显示来源的有效点向后定位；无后继来源的元素回到物理末页，文本点保留来源页。 */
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
        if (previous != null && point.sourceOrder(previous.end) < 0) {
            return coveringPage(point, first)
        }
        // 恢复片段缺失章首前缀：第一个锚点之前的来源不能吸附到后缀首屏。
        if (next != null) return if (pageOffset > 0 && first == 0) null else next.pageIndex
        return if (point.offset == null) pages.lastIndex.takeIf { it >= 0 }?.let { pageOffset + it } else previous?.pageIndex
    }

    /** 点 CFI 定位到对应页；范围 CFI 定位到起点。其他章节或无效 CFI 返回空值。 */
    fun pageForCfi(cfi: String): Int? =
        replayedStarts?.get(cfi) ?: (cfiIndex.resolve(cfi) ?: cfiIndex.resolveRange(cfi)?.start)?.let(::pageForPoint)

    /** 只命中实际已交付来源。文字区间半开，纯图/硬换行的零长度点仅命中自身。 */
    internal fun exactPageForCfi(cfi: String): Int? =
        replayedStarts?.get(cfi) ?: (cfiIndex.resolve(cfi) ?: cfiIndex.resolveRange(cfi)?.start)?.let { point ->
            // 元素片段可以定位其真实已显示后代，不能跨到相邻元素的正文。
            if (point.offset == null) return@let anchors.firstOrNull {
                (pageOffset == 0 || it.start.sourcePath.size == point.sourcePath.size) &&
                    it.start.sourcePath.take(point.sourcePath.size) == point.sourcePath
            }?.pageIndex
            var first = 0
            var last = anchors.size
            while (first < last) {
                val middle = (first + last) ushr 1
                if (anchors[middle].start.sourceOrder(point) <= 0) first = middle + 1 else last = middle
            }
            coveringPage(point, first)
        }

    /** 本页首个可见来源；重复表头可在多页返回同一 CFI，单独按 CFI 导航仍去首次覆盖页。 */
    fun cfiForPage(pageIndex: Int): String? = pageCfis.getOrNull(pageIndex - pageOffset)

    /** 指定页必须真实覆盖此来源；页号提示不能借相邻来源或章尾回退消歧。 */
    fun containsCfi(pageIndex: Int, cfi: String): Boolean {
        if (replayedStarts?.get(cfi) == pageIndex) return true
        val point = cfiIndex.resolve(cfi) ?: cfiIndex.resolveRange(cfi)?.start ?: return false
        return anchors.any { anchor ->
            anchor.pageIndex == pageIndex && if (point.offset == null) {
                anchor.start.sourcePath.take(point.sourcePath.size) == point.sourcePath
            } else anchor.start.sourcePath == point.sourcePath &&
                (anchor.start == point || point.sourceOrder(anchor.start) >= 0 && point.sourceOrder(anchor.end) < 0)
        }
    }

    private fun coveringPage(point: DocumentPoint, before: Int): Int? {
        var index = before - 1
        var found: Int? = null
        while (index >= 0) {
            val anchor = anchors[index--]
            if (anchor.start.sourcePath != point.sourcePath) break
            if (anchor.start == point || point.sourceOrder(anchor.end) < 0) {
                found = minOf(found ?: anchor.pageIndex, anchor.pageIndex)
            }
        }
        return found
    }

    /** 半开原文范围覆盖的实际字形及图片框；无效、反向或空范围返回空列表。 */
    fun boundsForRange(range: DocumentRange): List<ChapterPageBounds> {
        if (!isValid(range.start) || !isValid(range.end) || range.start.sourceOrder(range.end) >= 0) return emptyList()
        return pages.mapIndexedNotNull { pageIndex, page ->
            page.boundsForDocumentRange(range).takeIf { it.isNotEmpty() }?.let { ChapterPageBounds(pageOffset + pageIndex, it) }
        }
    }

    fun boundsForCfiRange(cfi: String): List<ChapterPageBounds> =
        cfiIndex.resolveRange(cfi)?.let(::boundsForRange).orEmpty()

    /** 沿用页内图片优先及生成内容不命中的规则。 */
    fun hitTest(pageIndex: Int, position: Offset): ReaderPageHit? = pages.getOrNull(pageIndex - pageOffset)?.hitTest(position, cfiIndex)

    private fun isValid(point: DocumentPoint): Boolean = cfiIndex.pointAt(point.sourcePath, point.offset) != null
}

private data class PageSourceAnchor(
    val pageIndex: Int,
    val start: DocumentPoint,
    val end: DocumentPoint,
)

private fun ReaderPage.appendPlainAnchors(
    number: Int, boundary: TextPageBoundary, target: MutableList<PageSourceAnchor>, checkCancellation: () -> Unit,
): Boolean {
    if (images.isNotEmpty() || galleries.isNotEmpty() || tableLines.isNotEmpty() ||
        textSlices.any { it.tableSources.isNotEmpty() }) return false
    val first = lines.first().sourceRuns.firstOrNull() ?: return false
    val last = lines.last().sourceRuns.lastOrNull() ?: return false
    if (first.domStart != boundary.first || last.domEnd != boundary.end) return false
    for (line in lines) {
        if (line.writingMode != CssWritingMode.HorizontalTb || line.sourceMarkers.isNotEmpty() ||
            line.sourceRuns.isEmpty() || line.paintOrder < lines.first().paintOrder) return false
        for (run in line.sourceRuns) {
            checkCancellation()
            if (run.aliases.isNotEmpty() || run.domEnd <= run.domStart) return false
            val start = DocumentPoint(run.domPath, if (run === first) boundary.first else run.domStart)
            val end = DocumentPoint(run.domPath, if (run === last) boundary.end else run.domEnd)
            if ((target.lastOrNull()?.end?.sourceOrder(start) ?: 0) > 0) return false
            target += PageSourceAnchor(number, start, end)
        }
    }
    return true
}

/** 背景图只为没有正文来源的章首页提供定位，不覆盖普通文字、插图和画廊。 */
internal fun ReaderPage.backgroundPoint(
    pageIndex: Int, index: ChapterCfiIndex, checkCancellation: () -> Unit = {},
): DocumentPoint? {
    if (pageIndex != 0 || authorPageBackgroundImage == null || firstCfi != null || sourceText.isNotEmpty() ||
        images.isNotEmpty() || galleries.isNotEmpty()) return null
    return index.bodyPoint(checkCancellation)
}

private fun ReaderPage.visibleCfi(index: ChapterCfiIndex, checkCancellation: () -> Unit): String? = buildList {
    for (line in positionLines(checkCancellation)) {
        checkCancellation()
        val cfi = line.firstCfi ?: line.sourceMarkers.firstNotNullOfOrNull { marker ->
            checkCancellation()
            marker.domPath?.let { index.pointAt(it, marker.domStart) }
        }
        cfi?.let { add(line.paintOrder to it) }
    }
    for (image in images) {
        checkCancellation()
        image.cfi?.let { add(image.paintOrder to it) }
    }
    for (gallery in galleries) {
        checkCancellation()
        gallery.firstCfi?.let { add(gallery.paintOrder to it) }
    }
}.minByOrNull { it.first }?.second

private fun ReaderPage.sourceAnchors(pageIndex: Int, checkCancellation: () -> Unit): List<PageSourceAnchor> = buildList {
    for (line in positionLines(checkCancellation)) {
        checkCancellation()
        for (run in line.sourceRuns) {
            checkCancellation()
            add(PageSourceAnchor(
                pageIndex, DocumentPoint(run.domPath, run.domStart), DocumentPoint(run.domPath, run.domEnd),
            ))
            for (alias in run.aliases) {
                checkCancellation()
                add(PageSourceAnchor(
                    pageIndex, DocumentPoint(alias.domPath, alias.domStart), DocumentPoint(alias.domPath, alias.domEnd),
                ))
            }
        }
        for (marker in line.sourceMarkers) {
            checkCancellation()
            val path = marker.domPath ?: continue
            if (marker.kind == ReaderSourceMarkerKind.HardBreak || marker.kind == ReaderSourceMarkerKind.InlineBox) add(PageSourceAnchor(
                pageIndex, DocumentPoint(path, marker.domStart), DocumentPoint(path, marker.domEnd),
            ))
        }
    }
    for (image in images) {
        checkCancellation()
        val point = image.domPath?.let { DocumentPoint(it, null) } ?: continue
        add(PageSourceAnchor(pageIndex, point, point))
    }
    for (gallery in galleries) {
        checkCancellation()
        for (frame in gallery.frames) {
            checkCancellation()
            val point = DocumentPoint(frame.sourcePath, null)
            add(PageSourceAnchor(pageIndex, point, point))
            for (framePage in frame.pages) {
                checkCancellation()
                addAll(framePage.sourceAnchors(pageIndex, checkCancellation))
            }
        }
    }
}
