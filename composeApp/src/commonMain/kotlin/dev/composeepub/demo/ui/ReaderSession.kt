package dev.composeepub.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.position.ChapterPageIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class PageTarget(val chapterIndex: Int, val pageIndex: Int?)

private data class Pagination(val viewport: IntSize, val measurer: TextMeasurer)

private sealed interface ChapterPages {
    data object Loading : ChapterPages
    data object Failed : ChapterPages
    data class Ready(val pages: List<ReaderPage>, val index: ChapterPageIndex) : ChapterPages
}

internal class ReaderSession(
    private val book: EpubBook,
    private val decodeImage: (ByteArray) -> ImageBitmap?,
    private val fonts: BookFonts,
    fontResolver: Lazy<FontFamily.Resolver>,
    private val scope: CoroutineScope,
    initialCfi: String? = null,
    private val onPositionChanged: (String) -> Unit = {},
) {
    val title: String = book.title
    val fontResolver by fontResolver

    private val worker = Mutex()
    private val jobs = mutableMapOf<Int, Job>()
    private var pagination: Pagination? = null
    private var chapters by mutableStateOf<Map<Int, ChapterPages>>(emptyMap())
    private var chapterIndex by mutableIntStateOf(initialCfi?.let(book::chapterIndexForCfi) ?: 0)
    private var pageIndex by mutableIntStateOf(0)
    private var anchorCfi: String? = null
    private var pendingCfi: String? = initialCfi
    // 无原文来源页的空锚点也算已初始化，重排不能重新选取另一页的页首。
    private var anchorInitialized = false

    val currentPage: ReaderPage? get() = pages(chapterIndex)?.getOrNull(pageIndex)
    val currentChapterFailed: Boolean get() = chapters[chapterIndex] == ChapterPages.Failed
    /** 最近一次确认的原文位置；初次分页完成前为空，恢复失败时保留此前稳定位置。 */
    val currentCfi: String? get() = anchorCfi

    fun setViewport(viewport: IntSize, measurer: TextMeasurer) {
        val request = if (viewport.width > 0 && viewport.height > 0) Pagination(viewport, measurer) else null
        if (pagination == request) return
        pagination = request
        resetChapters()
    }

    /** 恢复任意章节的原文位置；坏包路径回书首，坏正文端点回目标章首，成功后才通知持久化。 */
    fun restoreCfi(cfi: String) {
        chapterIndex = book.chapterIndexForCfi(cfi) ?: 0
        pageIndex = 0
        pendingCfi = cfi
        anchorInitialized = false
        resetChapters()
    }

    private fun resetChapters() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        chapters = emptyMap()
        prepareChapter(chapterIndex)
    }

    fun adjacent(direction: Int): PageTarget? {
        if (direction == 0) return null
        val current = pages(chapterIndex) ?: return null
        val index = pageIndex + direction
        if (index in current.indices) return PageTarget(chapterIndex, index)
        val chapter = chapterIndex + direction
        return if (chapter in book.chapters.indices) PageTarget(chapter, if (direction > 0) 0 else null) else null
    }

    fun pageAt(target: PageTarget): ReaderPage? {
        val pages = pages(target.chapterIndex) ?: return null
        return pages.getOrNull(target.pageIndex ?: pages.lastIndex)
    }

    fun failed(target: PageTarget): Boolean = chapters[target.chapterIndex] == ChapterPages.Failed

    fun prepareTarget(target: PageTarget) {
        if (target.chapterIndex !in (chapterIndex - 1)..(chapterIndex + 1)) return
        if (failed(target)) chapters = chapters - target.chapterIndex
        prepareChapter(target.chapterIndex)
    }

    fun commit(target: PageTarget) {
        val ready = chapters[target.chapterIndex] as? ChapterPages.Ready ?: return
        val nextPage = target.pageIndex ?: ready.pages.lastIndex
        if (nextPage !in ready.pages.indices) return
        chapterIndex = target.chapterIndex
        pageIndex = nextPage
        anchorCfi = ready.index.cfiForPage(pageIndex)
        pendingCfi = null
        anchorInitialized = true
        retainNearbyChapters()
        anchorCfi?.let(onPositionChanged)
    }

    private fun pages(index: Int): List<ReaderPage>? = (chapters[index] as? ChapterPages.Ready)?.pages

    private fun prepareChapter(index: Int) {
        val request = pagination ?: return
        if (index !in book.chapters.indices || index in chapters) return
        chapters = chapters + (index to ChapterPages.Loading)
        jobs[index] = scope.launch {
            val result = try {
                paginate(index, request)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                ChapterPages.Failed
            }
            ensureActive()
            if (pagination !== request) return@launch
            var notifyPosition = false
            if (index == chapterIndex && result is ChapterPages.Ready) {
                val candidate = if (anchorInitialized) anchorCfi else pendingCfi
                val restoredPage = candidate?.let(result.index::pageForCfi)
                pageIndex = restoredPage ?: 0
                // 重排始终沿用上次确认的原文锚点，不能改用新页首而逐次向前漂移。
                if (!anchorInitialized) {
                    anchorCfi = candidate?.takeIf { restoredPage != null } ?: result.index.cfiForPage(pageIndex)
                    pendingCfi = null
                    anchorInitialized = true
                    notifyPosition = true
                }
            }
            chapters = chapters + (index to result)
            if (index == chapterIndex && result is ChapterPages.Ready) retainNearbyChapters()
            if (notifyPosition) anchorCfi?.let(onPositionChanged)
        }
    }

    private fun retainNearbyChapters() {
        val nearby = ((chapterIndex - 1)..(chapterIndex + 1)).filter { it in book.chapters.indices }
        jobs.keys.filter { it !in nearby }.forEach { jobs.remove(it)?.cancel() }
        chapters = chapters.filterKeys { it in nearby }
        nearby.forEach(::prepareChapter)
    }

    private suspend fun paginate(index: Int, request: Pagination): ChapterPages.Ready = withContext(Dispatchers.IO) {
        worker.withLock {
            ensureActive()
            val chapter = book.loadChapter(index)
            val styled = prepareChapterStyles(chapter) { path ->
                ensureActive()
                book.readResource(path)
            }
            val fontFamilyFor = fonts.chapterResolver(styled) { path ->
                ensureActive()
                book.readFont(path)
            }
            val pages = paginateChapter(
                chapter, styled.root, request.viewport.width, request.viewport.height, request.measurer,
                fontFamilyFor = fontFamilyFor,
            ) { path ->
                ensureActive()
                book.readResource(path)?.let(decodeImage)
            }.also { check(it.isNotEmpty()) { "这一章没有可阅读的页面" } }
            ChapterPages.Ready(pages, ChapterPageIndex(chapter, pages))
        }
    }
}
