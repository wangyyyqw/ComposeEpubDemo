package dev.composeepub.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.composeepub.demo.library.LibraryStore
import dev.composeepub.demo.library.ReaderBookmark
import dev.composeepub.demo.library.ReaderBookmarkException
import dev.composeepub.demo.library.readerBookmarkOrder
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.navigation.readerTocRows
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

private sealed interface BookmarkCommand {
    data object Load : BookmarkCommand
    data class Add(val cfi: String, val chapterIndex: Int, val label: String) : BookmarkCommand
    data class Remove(val ids: List<String>) : BookmarkCommand
}

/** 每个阅读会话独立绑定一本书；不复用 Picker 的开书任务，也不持有书籍 DOM。 */
internal class ReaderBookmarkController(
    private val library: LibraryStore,
    val bookId: String,
    private val reader: ReaderSession,
    parentScope: CoroutineScope,
) {
    private val lifetime = Job(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + lifetime)
    private var closed = false
    private var loaded by mutableStateOf(false)
    private var pendingIds by mutableStateOf<Set<String>>(emptySet())
    private var failedCommand: BookmarkCommand? = null
    var bookmarks by mutableStateOf<List<ReaderBookmark>>(emptyList())
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    val state: ReaderBookmarkPanelState get() = if (!loaded) {
        error?.let { ReaderBookmarkPanelState.Failed(it) } ?: ReaderBookmarkPanelState.Loading
    } else ReaderBookmarkPanelState.Ready(bookmarks, pendingIds, error)

    val currentPageBookmarks: List<ReaderBookmark> get() = bookmarks.filter {
        reader.isCfiOnCurrentPage(it.cfi)
    }

    val canToggle: Boolean get() = !closed && lifetime.isActive && loaded && !busy && reader.currentPage != null &&
        reader.currentCfi != null && reader.navigationState !is ReaderNavigationState.Loading

    fun load() = execute(BookmarkCommand.Load)
    fun retry() = execute(failedCommand ?: BookmarkCommand.Load)

    /** 捕获点击瞬间的稳定锚点；同页多条书签全部取消，重排内点也通过正式索引命中。 */
    fun toggleCurrentPage() {
        if (!canToggle) return
        reader.flushScrollPosition()
        if (!canToggle) return
        val hits = currentPageBookmarks
        if (hits.isNotEmpty()) execute(BookmarkCommand.Remove(hits.map { it.id }))
        else {
            val cfi = reader.currentCfi ?: return
            val page = reader.currentPageIndex ?: return
            val chapter = reader.currentChapterIndex
            val titles = readerTocRows(reader.toc).map { it.entry }.filter { it.title.isNotBlank() }
            val title = (titles.firstOrNull { it.target?.chapterIndex == chapter }
                ?: titles.filter { (it.target?.chapterIndex ?: Int.MAX_VALUE) < chapter }
                    .maxByOrNull { it.target!!.chapterIndex })?.title?.trim() ?: "第 ${chapter + 1} 章"
            val line = reader.currentLineText
            val label = "$title · 第 ${page + 1} 页" + if (line.isEmpty()) "" else " · $line"
            execute(BookmarkCommand.Add(cfi, chapter, label))
        }
    }

    fun remove(bookmark: ReaderBookmark) {
        if (bookmarks.any { it.id == bookmark.id }) execute(BookmarkCommand.Remove(listOf(bookmark.id)))
    }

    fun close() {
        closed = true
        lifetime.cancel()
    }

    private fun execute(command: BookmarkCommand) {
        if (closed || !lifetime.isActive || busy) return
        busy = true
        error = null
        failedCommand = null
        pendingIds = (command as? BookmarkCommand.Remove)?.ids?.toSet().orEmpty()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                apply(command)
                val saved = library.bookmarks(bookId)
                ensureActive()
                bookmarks = saved
                loaded = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                failedCommand = command
                error = (failure as? ReaderBookmarkException)?.message ?: when (command) {
                    BookmarkCommand.Load -> "书签读取失败，请重试。"
                    is BookmarkCommand.Add -> "书签保存失败，请检查存储空间后重试。"
                    is BookmarkCommand.Remove -> "书签删除未完成，请重试。"
                }
            } finally {
                if (!closed) {
                    busy = false
                    pendingIds = emptySet()
                }
            }
        }
    }

    private suspend fun apply(command: BookmarkCommand) {
        when (command) {
            BookmarkCommand.Load -> Unit
            is BookmarkCommand.Add -> {
                val added = library.addBookmark(bookId, command.cfi, command.chapterIndex, command.label)
                currentCoroutineContext().ensureActive()
                if (added != null) bookmarks = (bookmarks + added).sortedWith(readerBookmarkOrder)
            }
            is BookmarkCommand.Remove -> for (id in command.ids) {
                library.removeBookmark(bookId, id)
                currentCoroutineContext().ensureActive()
                // 每次删除各自原子提交；后续项失败时不把已删除的记录重新展示出来。
                bookmarks = bookmarks.filterNot { it.id == id }
            }
        }
    }
}
