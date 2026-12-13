package dev.composeepub.engine

import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.navigation.ReaderNavigationState

/** 原书搜索结果。上下文内的命中起点使用 UTF-16 偏移，不能直接当作阅读位置。 */
class EpubMatch internal constructor(internal val hit: EpubSearchHit, internal val owner: Any) {
    val chapterIndex: Int get() = hit.chapterIndex
    val chapterTitle: String get() = hit.chapterTitle
    val query: String get() = hit.query
    val context: String get() = hit.context
    val contextMatchStart: Int get() = hit.contextMatchStart
    val charOffset: Int get() = hit.charOffset
}

class EpubSearchUpdate internal constructor(val results: List<EpubMatch>, val scanned: Int, val total: Int)

/** 与当前会话绑定的全文搜索。新查询开始时由宿主取消旧扫描协程。 */
class EpubTextSearch internal constructor(private val session: EpubSession) {
    private val owner = Any()

    /** 按阅读顺序扫描，逐章回调累计结果。只需要最终结果时可以省略回调。 */
    suspend fun scan(query: String, onProgress: (EpubSearchUpdate) -> Unit = {}): List<EpubMatch> {
        check(session.isActive) { "阅读会话已关闭" }
        val matches = mutableListOf<EpubMatch>()
        EpubSearch(session).scan(query) { progress ->
            for (index in matches.size until progress.results.size) {
                matches += EpubMatch(progress.results[index], owner)
            }
            onProgress(EpubSearchUpdate(matches.toList(), progress.scanned, progress.total))
        }
        return matches
    }

    /** 重新核验原文来源。跨会话、隐藏、无法定位或已被新导航替换的结果返回空值。 */
    suspend fun goTo(match: EpubMatch): EpubPageView? {
        check(session.isActive) { "阅读会话已关闭" }
        if (match.owner !== owner || session.navigationState is ReaderNavigationState.Loading) return null
        val page = session.currentPage ?: return null
        val version = session.navigationVersion
        val position = session.readingCfi
        val cfi = session.resolveSearchHit(match.hit) ?: return null
        if (session.navigationVersion != version || session.currentPage !== page || session.readingCfi != position) return null
        session.jumpToCfi(cfi)
        session.highlightSearchHit(match.hit, cfi)
        return EpubPageView(session, session.awaitPage())
    }

    /** 当前分页中命中范围的正文区矩形，供宿主绘制高亮。 */
    val highlightRects: List<Rect> get() = session.searchHighlightRects
    fun clearHighlight() = session.clearSearchHighlight()
}
