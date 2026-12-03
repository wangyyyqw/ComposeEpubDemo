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
    data class Ready(val pages: List<ReaderPage>) : ChapterPages
}

internal class ReaderSession(
    private val book: EpubBook,
    private val decodeImage: (ByteArray) -> ImageBitmap?,
    private val fonts: BookFonts,
    fontResolver: Lazy<FontFamily.Resolver>,
    private val scope: CoroutineScope,
) {
    val title: String = book.title
    val fontResolver by fontResolver

    private val worker = Mutex()
    private val jobs = mutableMapOf<Int, Job>()
    private var pagination: Pagination? = null
    private var chapters by mutableStateOf<Map<Int, ChapterPages>>(emptyMap())
    private var chapterIndex by mutableIntStateOf(0)
    private var pageIndex by mutableIntStateOf(0)
    private var anchorOffset: Int? = null

    val currentPage: ReaderPage? get() = pages(chapterIndex)?.getOrNull(pageIndex)
    val currentChapterFailed: Boolean get() = chapters[chapterIndex] == ChapterPages.Failed

    fun setViewport(viewport: IntSize, measurer: TextMeasurer) {
        val request = if (viewport.width > 0 && viewport.height > 0) Pagination(viewport, measurer) else null
        if (pagination == request) return
        pagination = request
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
        if (failed(target)) chapters = chapters - target.chapterIndex
        prepareChapter(target.chapterIndex)
    }

    fun commit(target: PageTarget) {
        val pages = pages(target.chapterIndex) ?: return
        chapterIndex = target.chapterIndex
        pageIndex = target.pageIndex ?: pages.lastIndex
        anchorOffset = pages[pageIndex].firstOffset
        retainNearbyChapters()
    }

    private fun pages(index: Int): List<ReaderPage>? = (chapters[index] as? ChapterPages.Ready)?.pages

    private fun prepareChapter(index: Int) {
        val request = pagination ?: return
        if (index in chapters) return
        chapters = chapters + (index to ChapterPages.Loading)
        jobs[index] = scope.launch {
            val result = try {
                ChapterPages.Ready(paginate(index, request))
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                ChapterPages.Failed
            }
            ensureActive()
            if (pagination !== request) return@launch
            if (index == chapterIndex && result is ChapterPages.Ready) {
                pageIndex = result.pages.pageIndexAt(anchorOffset)
                if (anchorOffset == null) anchorOffset = result.pages[pageIndex].firstOffset
            }
            chapters = chapters + (index to result)
            if (index == chapterIndex && result is ChapterPages.Ready) retainNearbyChapters()
        }
    }

    private fun retainNearbyChapters() {
        val nearby = ((chapterIndex - 1)..(chapterIndex + 1)).filter { it in book.chapters.indices }
        jobs.keys.filter { it !in nearby }.forEach { jobs.remove(it)?.cancel() }
        chapters = chapters.filterKeys { it in nearby }
        nearby.forEach(::prepareChapter)
    }

    private suspend fun paginate(index: Int, request: Pagination): List<ReaderPage> = withContext(Dispatchers.IO) {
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
            paginateChapter(
                chapter, styled.root, request.viewport.width, request.viewport.height, request.measurer,
                fontFamilyFor = fontFamilyFor,
            ) { path ->
                ensureActive()
                book.readResource(path)?.let(decodeImage)
            }.also { check(it.isNotEmpty()) { "这一章没有可阅读的页面" } }
        }
    }
}

private fun List<ReaderPage>.pageIndexAt(offset: Int?): Int {
    // 重排沿用同一个原文偏移，直到下一次成功翻页。
    if (offset == null) return 0
    val containing = indexOfFirst { offset >= it.firstOffset && offset < it.endOffset }
    return if (containing >= 0) containing else indexOfLast { it.firstOffset <= offset }.coerceAtLeast(0)
}
