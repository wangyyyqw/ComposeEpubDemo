package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlin.math.ceil

/** 连续滚动中的一页切片；内容仍是正式分页器产出的绘制和命中载荷。 */
data class ScrollPageSegment(
    val pageIndex: Int,
    val content: ReaderPage,
    val extent: Float,
)

/** 一章可直接供连续滚动列表使用的分页切片。 */
internal class ScrollChapterLayout private constructor(val spineIndex: Int) {
    private val visible = mutableListOf<ScrollPageSegment>()
    private val bottoms = mutableListOf<Float>()
    private var total = 0.0
    var pageCount = 0
        private set
    val segments: List<ScrollPageSegment> get() = visible
    val extent: Float get() = total.toFloat()

    // 物理页可能没有滚动内容。连续页直接取下标，跳过空页后按原页号二分。
    private fun locate(pageIndex: Int): Int {
        if (visible.getOrNull(pageIndex)?.pageIndex == pageIndex) return pageIndex
        return visible.binarySearchBy(pageIndex) { it.pageIndex }
    }

    fun segmentAt(pageIndex: Int): ScrollPageSegment? = visible.getOrNull(locate(pageIndex))

    fun offsetOfPage(pageIndex: Int): Float {
        val index = locate(pageIndex)
        val before = if (index < 0) index.inv() else index
        return bottoms.getOrNull(before - 1) ?: 0f
    }

    fun pageAtOffset(offset: Float): Int {
        if (visible.isEmpty()) return 0
        var low = 0
        var high = visible.lastIndex
        while (low < high) {
            val mid = (low + high) ushr 1
            if (offset < bottoms[mid]) high = mid else low = mid + 1
        }
        return visible[low].pageIndex
    }

    /** 同一次分页只追加稳定页。返回首个变化的切片下标，供定位索引同步更新。 */
    fun appendPublished(pages: List<ReaderPage>): Int {
        val start = pageCount
        pageCount = pages.size
        var last = pages.lastIndex
        while (last >= start && !pages[last].hasScrollContent()) last--
        if (last < start) return visible.size

        // 原末页变为中间页时，只有裁过页尾的切片需要补回行距。
        val tail = visible.lastOrNull()?.takeIf { pages[it.pageIndex].tailTextTrim != 0f }
        if (tail != null) {
            visible.removeAt(visible.lastIndex)
            bottoms.removeAt(bottoms.lastIndex)
            total -= tail.extent
        }
        val changed = visible.size
        if (tail != null) append(pages[tail.pageIndex], tail.pageIndex, false)
        for (i in start..last) {
            if (i == last || pages[i].hasScrollContent()) append(pages[i], i, i == last)
        }
        return changed
    }

    private fun append(page: ReaderPage, index: Int, last: Boolean) {
        val segment = compactPage(page, index, first = visible.isEmpty(), last = last)
        visible.add(segment)
        // 页顶沿用逐页 Float 相加的取整，整章高度沿用 Double 求和。
        bottoms.add((bottoms.lastOrNull() ?: 0f) + segment.extent)
        total += segment.extent
    }

    companion object {
        fun fromPages(spineIndex: Int, pages: List<ReaderPage>): ScrollChapterLayout =
            ScrollChapterLayout(spineIndex).also { it.appendPublished(pages) }

        private fun compactPage(page: ReaderPage, pageIndex: Int, first: Boolean, last: Boolean): ScrollPageSegment {
            // 固定页、画廊和特殊文字仍保留原视口；绘制组效果不改变分页切片的排版高度。
            if (page.requiresConservativeScrollExtent()) {
                val extent = maxOf(page.viewportHeight.toFloat(), page.flowHeight())
                return ScrollPageSegment(pageIndex, page.copyForScroll(extent, 0f, 0f), extent)
            }

            val topTrim = if (first) 0f else page.lines.firstOrNull()?.textTopTrim ?: 0f
            val tailTrim = page.tailTextTrim
            val bottomRestore = if (!last) tailTrim else 0f
            // 分页流高尚未扣页尾裁边；接缝只补回一次，章尾保留已裁后的高度。
            val measured = page.flowExtent.takeIf { it.isFinite() && it >= 0f } ?: 0f
            val flow = maxOf((measured - tailTrim).coerceAtLeast(0f), page.scrollGeometryExtent())
            val extent = (flow + topTrim + bottomRestore).coerceAtLeast(1f)
            return ScrollPageSegment(
                pageIndex,
                page.copyForScroll(extent, topTrim, bottomRestore),
                extent,
            )
        }
    }
}

private fun ReaderPage.hasScrollContent(): Boolean =
    (flowExtent.isFinite() && flowExtent > 0f) || hasPageContent()

/** 空段落的外边距会占据滚动高度，但不提供可阅读或可定位的内容。 */
internal fun ReaderPage.hasPageContent(): Boolean =
    authorPageBackgroundImage != null || authorPageGradient != null || authorPageBackground != null ||
    lines.isNotEmpty() || tableLines.isNotEmpty() || images.isNotEmpty() || textSlices.isNotEmpty() ||
        backgrounds.isNotEmpty() || borders.isNotEmpty() || rubies.isNotEmpty() ||
        paintGroups.isNotEmpty() || galleries.isNotEmpty() || sourceText.isNotEmpty() ||
        firstCfi != null || endCfi != null

private fun ReaderPage.requiresConservativeScrollExtent(): Boolean {
    if (preserveScrollViewport || galleries.isNotEmpty()) return true
    // 只有书页背景的空章没有文字流高，压缩到一像素会使整张背景消失。
    if (sourceText.isBlank() && images.isEmpty() &&
        (authorPageBackgroundImage != null || authorPageGradient != null || authorPageBackground != null)) return true
    fun special(line: ReaderLine) = !line.continuationSafe || line.emphasisRuns.isNotEmpty() ||
        line.verticalGlyphs.isNotEmpty() || line.verticalRubies.isNotEmpty()
    if (lines.any(::special) || tableLines.any(::special)) return true
    if (lines.isNotEmpty() || tableLines.isNotEmpty() || textSlices.isNotEmpty()) return false
    if (images.isEmpty()) return false
    val page = Rect(0f, 0f, viewportWidth.toFloat(), viewportHeight.toFloat())
    return images.any { it.rect.left <= page.left && it.rect.top <= page.top &&
        it.rect.right >= page.right && it.rect.bottom >= page.bottom }
}

private fun ReaderPage.flowHeight(): Float {
    val measured = flowExtent.takeIf { it.isFinite() && it >= 0f } ?: 0f
    return maxOf(measured, scrollGeometryExtent())
}

/** 不把分页器用来填满视口的作者背景带当作真实流高。 */
private fun ReaderPage.scrollGeometryExtent(): Float {
    // 内容盒按实际父链裁剪几何，绘制变换和滤镜不增加流占位；自然内容流高仍由 flowExtent 保留。
    val groups = if (paintGroups.any { it.descendantClip != null }) {
        paintGroups.associateBy { it.id }
    } else emptyMap()
    fun bottom(rect: Rect, groupId: Int?): Float {
        var bounds = rect
        var id = groupId
        while (id != null) {
            val group = groups[id] ?: break
            group.descendantClip?.let {
                bounds = bounds.intersect(it)
                if (bounds.isEmpty) return 0f
            }
            id = group.parentId
        }
        return bounds.bottom
    }
    fun lineBottom(line: ReaderLine): Float {
        val clip = line.verticalFragment?.clip ?: return bottom(line.rect, line.paintGroupId)
        val visible = line.rect.intersect(clip)
        return if (visible.isEmpty) 0f else bottom(visible, line.paintGroupId)
    }
    return maxOf(
        lines.maxOfOrNull(::lineBottom) ?: 0f,
        tableLines.maxOfOrNull(::lineBottom) ?: 0f,
        images.maxOfOrNull { bottom(it.rect, it.paintGroupId) } ?: 0f,
        borders.maxOfOrNull { bottom(it.scrollRect ?: it.rect, it.paintGroupId) } ?: 0f,
        rubies.maxOfOrNull {
            bottom(Rect(it.origin, Size(it.layout.size.width.toFloat(), it.layout.size.height.toFloat())), lines.getOrNull(it.lineIndex)?.paintGroupId)
        } ?: 0f,
        galleries.maxOfOrNull { bottom(it.rect, it.paintGroupId) } ?: 0f,
    ).coerceAtLeast(0f)
}

private fun ReaderPage.copyForScroll(
    extent: Float,
    topShift: Float,
    bottomRestore: Float,
): ReaderPage {
    val lastTrimmedLine = lines.lastOrNull()?.takeIf { tailTextTrim > 0f }
    val lastTrimmedBottom = lastTrimmedLine?.rect?.bottom
    val shift = Offset(0f, topShift)
    return ReaderPage(
        spineIndex = spineIndex,
        chapterPath = chapterPath,
        viewportWidth = viewportWidth,
        viewportHeight = ceil(extent.coerceAtLeast(1f)).toInt(),
        firstOffset = firstOffset,
        endOffset = endOffset,
        sourceText = sourceText,
        firstCfi = firstCfi,
        endCfi = endCfi,
        lines = lines.mapIndexed { index, line ->
            line.translatedForScroll(shift, bottomRestore.takeIf { index == lines.lastIndex } ?: 0f)
        },
        images = images.map { image -> image.withGeometry(
            rect = image.rect.translate(shift), drawRect = image.drawRect?.translate(shift),
        ) },
        backgrounds = backgrounds.map { it.copy(
            decorationClip = it.decorationClip?.translate(shift),
            rect = (it.scrollRect ?: it.rect).translate(shift), scrollRect = it.scrollRect?.translate(shift),
        ) },
        textSlices = textSlices.map { it.translatedForScroll(shift) },
        borders = borders.map { it.copy(
            clipBottom = it.clipBottom?.plus(shift.y), decorationClip = it.decorationClip?.translate(shift),
            rect = (it.scrollRect ?: it.rect).translate(shift), scrollRect = it.scrollRect?.translate(shift),
        ) },
        authorPageBackground = authorPageBackground,
        authorPageGradient = authorPageGradient,
        canvasBackground = canvasBackground,
        authorPageBackgroundImage = authorPageBackgroundImage,
        rubies = rubies.map { it.copy(origin = it.origin + shift) },
        tableLines = tableLines.map { it.translatedForScroll(shift, 0f) },
        paintGroups = paintGroups.map { it.copy(
            borderBox = (it.scrollRect ?: it.borderBox).translate(shift), scrollRect = it.scrollRect?.translate(shift),
            contentClip = it.contentClip?.translate(shift),
        ) },
        authorPageOpacity = authorPageOpacity,
        galleries = galleries.map { it.copy(rect = it.rect.translate(shift)) },
        flowExtent = extent,
        tailTextTrim = tailTextTrim,
        preserveScrollViewport = preserveScrollViewport,
        blockImageClips = blockImageClips,
    ).withPointerExclusions(excludedPointerPaths).withInlineBoxes(inlineBoxes.map { it.copy(rect = it.rect.translate(shift)) })
        .withScrollSlice()
        .withTableFlowLines(tableFlowLines.map { flow ->
            flow.copy(bottom = flow.bottom + topShift, cells = flow.cells.map { it.copy(rect = it.rect.translate(shift)) })
        })
}

private fun ReaderLine.translatedForScroll(
    shift: Offset,
    bottomRestore: Float,
): ReaderLine {
    val rect = rect.translate(shift)
    return copy(
        rect = if (bottomRestore > 0f) rect.copy(bottom = rect.bottom + bottomRestore) else rect,
        baseline = baseline + shift.y,
        layoutOrigin = layoutOrigin + shift,
        verticalGlyphs = verticalGlyphs.map { it.translated(shift) },
        verticalRubies = verticalRubies.map { ruby -> ruby.copy(glyphs = ruby.glyphs.map { it.translated(shift) }) },
    ).withVerticalFragment(verticalFragment?.let { it.copy(clip = it.clip.translate(shift)) })
}

private fun ReaderTextSlice.translatedForScroll(shift: Offset): ReaderTextSlice = copy(
    origin = origin + shift,
    top = top + shift.y,
    bottom = bottom + shift.y,
)

private fun ReaderVerticalGlyph.translated(delta: Offset): ReaderVerticalGlyph = copy(
    rect = rect.translate(delta), origin = origin + delta,
)
