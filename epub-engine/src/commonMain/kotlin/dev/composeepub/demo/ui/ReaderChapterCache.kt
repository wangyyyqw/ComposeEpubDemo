package dev.composeepub.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.composeepub.demo.layout.ChapterResumePoint
import dev.composeepub.demo.layout.ScrollChapterLayout
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ParagraphLayoutCache
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterScrollIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.navigation.ChapterTocIndex
import dev.composeepub.demo.epub.EpubChapter

internal class ScrollChapterState(ready: ChapterPages.Ready) {
    val layout = ScrollChapterLayout.fromPages(ready.chapter.spineIndex, ready.pages)
    val index = ChapterScrollIndex(ready.chapter, layout, ready.index.cfiIndex)
}

internal sealed interface ChapterPages {
    data object Loading : ChapterPages
    data object Failed : ChapterPages
    data object BudgetSkipped : ChapterPages
    data class Ready(
        val pages: List<ReaderPage>, val chapter: EpubChapter, val index: ChapterPageIndex,
        val coordinates: ChapterTextCoordinates, val tocIndex: ChapterTocIndex, val estimate: ChapterPayloadEstimate,
        val complete: Boolean, val layoutFingerprint: String?, val failed: Boolean = false,
        val verifiedPageBreaks: Int = 0, val firstPageIndex: Int = 0, val totalPages: Int? = null,
        val resumePoints: List<ChapterResumePoint> = emptyList(),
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

/** 会话章节状态、滚动布局与受管缓存预算；淘汰先给出索引，由调度层取消任务。 */
internal class ReaderChapterCache(
    private val budget: ChapterCacheBudget,
    private val contentCache: ReaderContentCache,
    private val paragraphCache: ParagraphLayoutCache,
    private val imageResources: ReaderImageResources?,
) {
    private var states by mutableStateOf<Map<Int, ChapterPages>>(emptyMap())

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
        states = states.mapValues { (index, state) ->
            if (index in rejected) ChapterPages.BudgetSkipped else state
        }
    }

    val cacheUsage: ChapterCacheUsage
        get() = budget.usage(readyEstimates(), states.filterValues { it == ChapterPages.BudgetSkipped }.keys)

    fun memoryUsage(): SessionMemoryUsage {
        val chaptersBytes = cacheUsage.estimatedBytes
        val content = contentCache.stats
        val paragraphsBytes = paragraphCache.retainedBytes
        val encoded = imageResources?.encodedImageBytes ?: 0L
        val inline = imageResources?.inlineEncodedImageBytes ?: 0L
        val bitmaps = imageResources?.imageUsage?.estimatedBitmapBytes ?: 0L
        return SessionMemoryUsage(
            chaptersBytes, content.parsedBytes, content.preparedBytes, paragraphsBytes,
            encoded, inline, bitmaps, chaptersBytes + content.parsedBytes + content.preparedBytes + paragraphsBytes + encoded + inline,
            budget.maxBytes,
        )
    }

    fun readyEstimates(): Map<Int, ChapterPayloadEstimate> = states.mapNotNull { (index, state) ->
        (state as? ChapterPages.Ready)?.let { index to it.estimate }
    }.toMap()

    /** 返回本轮需淘汰的章节索引；当前章、显式目标和导航目标由 [fixed] 保护。 */
    fun rejectedChapters(fixed: Set<Int>, current: Int, preferred: Int): Set<Int> {
        val estimates = readyEstimates()
        val retained = budget.retained(estimates, fixed, current, preferred)
        val rejected = (estimates.keys - retained).toMutableSet()
        if (budget.usage(estimates.filterKeys { it in retained }).overBudget) {
            rejected += states.filter { (index, state) -> state == ChapterPages.Loading && index !in fixed }.keys
        }
        return rejected
    }

    fun trimAuxiliaryCaches() {
        val encoded = (imageResources?.encodedImageBytes ?: 0L) + (imageResources?.inlineEncodedImageBytes ?: 0L)
        val limit = (budget.maxBytes - cacheUsage.estimatedBytes - encoded).coerceAtLeast(0L)
        while (contentCache.estimatedBytes + paragraphCache.retainedBytes > limit) {
            val evicted = if (paragraphCache.retainedBytes > contentCache.estimatedBytes) {
                paragraphCache.evictOne() || contentCache.evictOne()
            } else {
                contentCache.evictOne() || paragraphCache.evictOne()
            }
            if (!evicted) break
        }
    }
}
