package dev.composeepub.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.composeepub.demo.position.ChapterPageBounds
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.DocumentRange
import dev.composeepub.demo.search.ReaderSearchHit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 搜索命中在导航提交后显示三秒，期间随新发布的页面补齐范围。 */
internal class ReaderSearchHighlightController(
    private val scope: CoroutineScope,
    private val currentIndex: (chapter: Int, version: Int, cfi: String) -> ChapterPageIndex?,
) {
    private class Request(val chapter: Int, val version: Int, val cfi: String, val sources: List<DocumentRange>)
    private var pending: Request? = null
    private var active: Request? = null
    private var timer: Job? = null
    private var geometry by mutableStateOf<ReaderSearchHighlight?>(null)

    val visible: ReaderSearchHighlight? get() = geometry?.takeIf { scope.coroutineContext[Job]?.isActive != false }

    fun select(hit: ReaderSearchHit, cfi: String, version: Int, waitingForNavigation: Boolean) {
        val sources = hit.sources
        if (sources.isNullOrEmpty()) return
        val request = Request(hit.chapterIndex, version, cfi, sources)
        if (waitingForNavigation) pending = request else activate(request)
    }

    fun navigationCommitted() { pending?.let(::activate) }

    fun pagesPublished() {
        val request = active ?: return
        project(request)?.let { geometry = it }
    }

    fun clear() {
        pending = null
        active = null
        timer?.cancel()
        timer = null
        geometry = null
    }

    private fun activate(request: Request) {
        pending = null
        geometry = project(request) ?: return
        active = request
        timer?.cancel()
        timer = scope.launch {
            delay(3_000)
            if (active === request) {
                geometry = null
                active = null
                timer = null
            }
        }
    }

    private fun project(request: Request): ReaderSearchHighlight? {
        val index = currentIndex(request.chapter, request.version, request.cfi) ?: return null
        val pages = request.sources.flatMap(index::boundsForRange).groupBy { it.pageIndex }
            .map { (page, bounds) -> ChapterPageBounds(page, bounds.flatMap { it.rects }.distinct()) }
        return if (pages.isEmpty()) null else ReaderSearchHighlight(request.chapter, request.version, pages)
    }
}
