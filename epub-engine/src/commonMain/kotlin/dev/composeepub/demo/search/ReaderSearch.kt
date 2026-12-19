package dev.composeepub.demo.search

import androidx.compose.runtime.mutableStateListOf
import dev.composeepub.demo.position.DocumentRange
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield

/** 扫描偏移仅供重验及排序；导航只使用点击时重新验证的 DOM 来源。命中不持有章节 DOM。 */
data class ReaderSearchHit(
    val chapterIndex: Int,
    val chapterTitle: String,
    val charOffset: Int,
    val query: String,
    val context: String,
    val contextMatchStart: Int,
    val sources: List<DocumentRange>?,
)

data class ReaderSearchProgress(val results: List<ReaderSearchHit>, val scanned: Int, val total: Int)

interface ReaderSearchSource {
    val searchChapterCount: Int
    val searchNavigationVersion: Int
    suspend fun searchChapter(index: Int, query: String): List<ReaderSearchHit>
    suspend fun resolveSearchHit(hit: ReaderSearchHit): String?
    fun highlightSearchHit(hit: ReaderSearchHit, cfi: String) {}
    fun clearSearchHighlight() {}
}

/** 顺序扫描并逐章发布累计快照；章节内容由同一阅读会话按需取得，不在此缓存全文。 */
class ReaderSearch(private val source: ReaderSearchSource) {
    suspend fun scan(query: String, publish: (ReaderSearchProgress) -> Unit) {
        scanMapped(query, { it }) { results, scanned, total ->
            publish(ReaderSearchProgress(results, scanned, total))
        }
    }

    /** 只转换本章新增命中。快照列表的 toList 共享不可变存储，后续追加不会改变已发出的结果。 */
    internal suspend fun <T> scanMapped(
        query: String,
        mapChapter: (List<ReaderSearchHit>) -> List<T>,
        publish: (List<T>, Int, Int) -> Unit,
    ): List<T> {
        val value = query.trim()
        if (value.isEmpty()) return emptyList<T>().also { publish(it, 0, 0) }
        val total = source.searchChapterCount
        val results = mutableStateListOf<T>()
        for (index in 0 until total) {
            currentCoroutineContext().ensureActive()
            val hits = source.searchChapter(index, value)
            currentCoroutineContext().ensureActive()
            if (hits.isNotEmpty()) results.addAll(mapChapter(hits))
            publish(results.toList(), index + 1, total)
            yield()
        }
        return results.toList()
    }
}
