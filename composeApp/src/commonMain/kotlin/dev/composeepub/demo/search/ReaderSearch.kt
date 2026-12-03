package dev.composeepub.demo.search

import dev.composeepub.demo.position.DocumentRange
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield

/** 扫描偏移仅供重验及排序；导航只使用点击时重新验证的 DOM 来源。命中不持有章节 DOM。 */
internal data class ReaderSearchHit(
    val chapterIndex: Int,
    val chapterTitle: String,
    val charOffset: Int,
    val query: String,
    val context: String,
    val contextMatchStart: Int,
    val sources: List<DocumentRange>?,
)

internal data class ReaderSearchProgress(val results: List<ReaderSearchHit>, val scanned: Int, val total: Int)

internal interface ReaderSearchSource {
    val searchChapterCount: Int
    val searchNavigationVersion: Int
    suspend fun searchChapter(index: Int, query: String): List<ReaderSearchHit>
    suspend fun resolveSearchHit(hit: ReaderSearchHit): String?
    fun highlightSearchHit(hit: ReaderSearchHit, cfi: String) {}
    fun clearSearchHighlight() {}
}

/** 顺序扫描并逐章发布累计快照；章节内容由同一阅读会话按需取得，不在此缓存全文。 */
internal class ReaderSearch(private val source: ReaderSearchSource) {
    suspend fun scan(query: String, publish: (ReaderSearchProgress) -> Unit) {
        val value = query.trim()
        if (value.isEmpty()) { publish(ReaderSearchProgress(emptyList(), 0, 0)); return }
        val total = source.searchChapterCount
        val results = mutableListOf<ReaderSearchHit>()
        for (index in 0 until total) {
            currentCoroutineContext().ensureActive()
            results += source.searchChapter(index, value)
            currentCoroutineContext().ensureActive()
            publish(ReaderSearchProgress(results.toList(), index + 1, total))
            yield()
        }
    }
}
