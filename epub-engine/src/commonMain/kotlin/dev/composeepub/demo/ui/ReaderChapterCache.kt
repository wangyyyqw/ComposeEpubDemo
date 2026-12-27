package dev.composeepub.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.composeepub.demo.layout.ScrollChapterLayout
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ParagraphLayoutCache
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterScrollIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.navigation.ChapterTocIndex
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.engine.EpubPageView
import dev.composeepub.engine.EpubScrollSlice

internal class ScrollChapterState(ready: ChapterPages.Ready) {
    val layout = ScrollChapterLayout.fromPages(ready.chapter.spineIndex, ready.pages)
    val index = ChapterScrollIndex(ready.chapter, layout, ready.index.cfiIndex)
}

internal sealed interface ChapterPages {
    data object Loading : ChapterPages
    data object Failed : ChapterPages
    data class BudgetSkipped(val limit: Long) : ChapterPages
    data class Ready(
        val pages: List<ReaderPage>, val chapter: EpubChapter, val index: ChapterPageIndex,
        val coordinates: ChapterTextCoordinates, val tocIndex: ChapterTocIndex, val estimate: ChapterPayloadEstimate,
        val complete: Boolean, val layoutFingerprint: String?, val failed: Boolean = false,
        val verifiedPageBreaks: Int = 0, val firstPageIndex: Int = 0, val totalPages: Int? = null,
    ) : ChapterPages {
        val lastPageIndex: Int get() = firstPageIndex + pages.lastIndex
        val pageCount: Int get() = totalPages ?: (firstPageIndex + pages.size)
        fun containsPage(pageIndex: Int): Boolean = pageIndex >= firstPageIndex && pageIndex - firstPageIndex in pages.indices
        fun localPage(pageIndex: Int): ReaderPage? = pages.getOrNull(pageIndex - firstPageIndex)
    }
}

internal fun ChapterPages?.hasFailed(): Boolean =
    this == ChapterPages.Failed || this is ChapterPages.Ready && failed

internal fun ChapterPages.Ready.pageForCfi(cfi: String): Int? =
    if (complete) index.pageForCfi(cfi) else index.exactPageForCfi(cfi)

/** 视图只跟随当前批次的章节，替换或淘汰章节时不再额外持有旧的排版和图片。 */
internal data class PublishedChapters(val states: Map<Int, ChapterPages>) {
    private var current: Pair<ReaderPage, EpubPageView>? = null
    private var window: SliceWindow? = null

    fun view(session: ReaderSession, page: ReaderPage): EpubPageView {
        current?.let { if (it.first === page) return it.second }
        return EpubPageView(session, page).also { current = page to it }
    }

    fun clearWindow() {
        window = null
    }

    fun slices(session: ReaderSession): List<EpubScrollSlice> {
        val center = session.currentChapterIndex
        val version = session.navigationVersion
        window?.let { if (it.center == center && it.version == version) return it }
        return SliceWindow(session, center, version).also { window = it }
    }
}

/** 列表在交付时固定片段和导航代次，宿主按下标访问时才创建切片。 */
private class SliceWindow(
    private val session: ReaderSession, val center: Int, val version: Int,
) : AbstractList<EpubScrollSlice>() {
    private val segments = session.snapshotScrollSegments()
    private val slices = arrayOfNulls<EpubScrollSlice>(segments.size)
    override val size: Int get() = segments.size

    override fun get(index: Int): EpubScrollSlice {
        slices[index]?.let { return it }
        val segment = segments[index]
        val page = ReaderScrollPage(segment.content.spineIndex, segment.pageIndex, segment)
        return EpubScrollSlice(session, page, version = version).also { slices[index] = it }
    }
}

/** 会话章节状态、滚动布局与受管缓存预算；淘汰先给出索引，由调度层取消任务。 */
internal class ReaderChapterCache(
    private val budget: ChapterCacheBudget,
    private val contentCache: ReaderContentCache,
    private val paragraphCache: ParagraphLayoutCache,
    private val imageResources: ReaderImageResources?,
) {
    // 翻页提交与重绘可能相隔一帧。按窗口身份归属交接纸面，重排和外部导航另开窗口。
    var turnWindow = Any()
    var published by mutableStateOf(PublishedChapters(emptyMap()))
        private set
    private var states: Map<Int, ChapterPages>
        get() = published.states
        set(value) { published = PublishedChapters(value) }

    val chapters: Map<Int, ChapterPages> get() = states

    val scrollLayouts = mutableMapOf<Int, ScrollChapterState>()

    fun clearChapters() {
        states = emptyMap()
    }

    fun putChapter(index: Int, state: ChapterPages) {
        states = states + (index to state)
    }

    fun removeChapter(index: Int) {
        states = states - index
    }

    fun retainChapters(keep: (Int, ChapterPages) -> Boolean) {
        states = states.filter { (index, state) -> keep(index, state) }
    }

    fun skipChapters(rejected: Set<Int>) {
        if (rejected.isEmpty()) return
        val skipped = ChapterPages.BudgetSkipped(chapterLimit)
        states = states.mapValues { (index, state) ->
            if (index in rejected) skipped else state
        }
    }

    val cacheUsage: ChapterCacheUsage
        get() = budget.usage(readyEstimates(), states.filterValues { it is ChapterPages.BudgetSkipped }.keys)

    /** 翻页窗口独立计量，最多使用章节额度的一半（默认 32 MiB）。超出部分和旧纸面仍占用章节额度。 */
    private fun separateLayers(layers: Collection<ReaderImageOwnership.PresentedLayer>): Long =
        layers.asSequence().filter { it.turnWindow === turnWindow }.take(3).toList().let { window ->
            val bytes = window.sumOf { it.bytes }
            if (bytes <= budget.maxBytes / 2) bytes else window.take(2).sumOf { it.bytes }.coerceAtMost(budget.maxBytes / 2)
        }

    private val chapterLimit: Long get() {
        val images = imageResources ?: return budget.maxBytes
        return remainingChapterBytes(images, images.presentedLayers).coerceAtLeast(0L)
    }

    private fun remainingChapterBytes(images: ReaderImageResources, layers: Collection<ReaderImageOwnership.PresentedLayer>): Long {
        val shared = layers.sumOf { it.bytes } - separateLayers(layers)
        return budget.maxBytes - shared - images.encodedImageBytes - images.inlineEncodedImageBytes
    }

    fun scrollLayerOverBudget(): Boolean {
        val images = imageResources ?: return false
        val layers = images.presentedLayers
        if (layers.none { it.turnWindow == null && it.bytes > 0L }) return false
        return budget.usage(readyEstimates()).estimatedBytes > remainingChapterBytes(images, layers)
    }

    fun admitPrefetch(index: Int): Boolean {
        val limit = chapterLimit
        if (cacheUsage.estimatedBytes < limit) return true
        putChapter(index, ChapterPages.BudgetSkipped(limit))
        return false
    }

    /** 临时占用下降才重试，避免每次翻页都重新排版同一个放不下的大章。 */
    fun retryIfBudgetRecovered(index: Int): Boolean {
        val skipped = states[index] as? ChapterPages.BudgetSkipped ?: return false
        val limit = chapterLimit
        if (limit <= skipped.limit || cacheUsage.estimatedBytes >= limit) return false
        removeChapter(index)
        return true
    }

    fun memoryUsage(): SessionMemoryUsage {
        val chaptersBytes = cacheUsage.estimatedBytes
        val ready = states.values.filterIsInstance<ChapterPages.Ready>()
        val (parsed, prepared) = contentCache.exclusiveBytes(ready)
        val layouts = ready.pageLayouts()
        val paragraphsBytes = paragraphCache.exclusiveBytes { Identity(it) in layouts }
        val encoded = imageResources?.encodedImageBytes ?: 0L
        val inline = imageResources?.inlineEncodedImageBytes ?: 0L
        val images = imageResources?.imageUsage
        val layers = images?.presentedLayerBytes ?: 0L
        return SessionMemoryUsage(
            chaptersBytes, parsed, prepared, paragraphsBytes, encoded, inline, images?.estimatedBitmapBytes ?: 0L, layers,
            chaptersBytes + parsed + prepared + paragraphsBytes + encoded + inline + layers,
            budget.maxBytes + separateLayers(imageResources?.presentedLayers.orEmpty()),
        )
    }

    private fun List<ChapterPages.Ready>.pageLayouts() = buildSet {
        for (chapter in this@pageLayouts) for (page in chapter.pages) {
            page.lines.forEach { add(Identity(it.textLayout)) }
            page.tableLines.forEach { add(Identity(it.textLayout)) }
            page.textSlices.forEach { add(Identity(it.layout)) }
        }
    }

    fun readyEstimates(): Map<Int, ChapterPayloadEstimate> = states.mapNotNull { (index, state) ->
        (state as? ChapterPages.Ready)?.let { index to it.estimate }
    }.toMap()

    /** 先按各章独占全部字体和位图估算上界。只有可能超限时才按引用去重并计算淘汰顺序。 */
    fun mayExceedBudget(): Boolean {
        var remaining = chapterLimit - contentCache.estimatedBytes - paragraphCache.retainedBytes
        for (state in states.values) {
            if (state !is ChapterPages.Ready) continue
            // 章节字节已含位图，字体单列。同一资源跨章重复计费只会使上界偏大。
            if (remaining < state.estimate.bytes) return true
            remaining -= state.estimate.bytes
            remaining -= state.estimate.fontBytes.values.sum()
        }
        return remaining < 0L
    }

    /** 返回本轮需淘汰的章节索引；当前章、显式目标和导航目标由 [fixed] 保护。 */
    fun rejectedChapters(fixed: Set<Int>, current: Int, preferred: Int): Set<Int> {
        val estimates = readyEstimates()
        val limit = chapterLimit
        val available = if (limit == budget.maxBytes) budget else ChapterCacheBudget(limit)
        val retained = available.retained(estimates, fixed, current, preferred)
        val rejected = (estimates.keys - retained).toMutableSet()
        if (available.usage(estimates.filterKeys { it in retained }).overBudget) {
            rejected += states.filter { (index, state) -> state == ChapterPages.Loading && index !in fixed }.keys
        }
        return rejected
    }

    fun trimAuxiliaryCaches() {
        val limit = chapterLimit - cacheUsage.estimatedBytes
        // 未超出上界时不遍历页面。压力下按实际独占字节选择淘汰对象，整轮只收集一次布局引用。
        if (contentCache.estimatedBytes + paragraphCache.retainedBytes <= limit) return
        if (limit <= 0) {
            contentCache.clear()
            paragraphCache.clear()
            return
        }
        val ready = states.values.filterIsInstance<ChapterPages.Ready>()
        val layouts = ready.pageLayouts()
        while (true) {
            val (parsed, prepared) = contentCache.exclusiveBytes(ready)
            val paragraphs = paragraphCache.exclusiveBytes { Identity(it) in layouts }
            if (parsed + prepared + paragraphs <= limit) break
            val evicted = if (paragraphs > parsed + prepared) {
                paragraphCache.evictOne() || contentCache.evictOne()
            } else {
                contentCache.evictOne() || paragraphCache.evictOne()
            }
            if (!evicted) break
        }
    }
}
