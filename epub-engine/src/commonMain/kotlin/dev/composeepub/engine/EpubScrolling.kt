package dev.composeepub.engine

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import androidx.compose.ui.graphics.drawscope.DrawScope
import dev.composeepub.demo.ui.ReaderScrollViewport
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** 连续滚动窗口。切换模式不重新分页，按原文位置建立待恢复的视口。 */
class EpubScrolling internal constructor(private val session: EpubSession) {
    var enabled: Boolean
        get() = session.readingLayoutMode == EpubLayoutMode.ContinuousScroll
        set(value) {
            check(session.isActive) { "阅读会话已关闭" }
            session.setReadingLayoutMode(if (value) EpubLayoutMode.ContinuousScroll else EpubLayoutMode.Paged)
        }

    /** 当前章和已准备好的相邻章节。使用章节下标与页下标共同标识列表项。 */
    val slices: List<EpubScrollSlice> get() =
        if (!enabled || !session.isActive) emptyList()
        else session.scrollPages.map { EpubScrollSlice(session, it) }

    /** 订阅时先返回当前窗口，随章节增量排版继续发布。请在会话的界面协程中收集。 */
    val updates: Flow<List<EpubScrollSlice>> = session.pagePublications.map { slices }

    val pendingRestore: EpubScrollRestore? get() =
        session.scrollRestorePosition?.let { EpubScrollRestore(session, it) }

    /** 接近列表边缘时请求准备相邻章节。 */
    fun prepareChapter(index: Int) {
        if (enabled && session.isActive) session.prepareScrollChapter(index)
    }

    /** 滚动停止时合并通知宿主，退出 read 作用域也会提交最后一次暂存。 */
    fun flush() = session.flushScrollPosition()
}

/** 实际绘制的滚动切片，坐标和高度均为 CSS 像素。导航或重排后应重新取得切片。 */
class EpubScrollSlice internal constructor(
    private val session: EpubSession, private val page: EpubScrollPage,
    private val content: EpubPage = page.segment.content, private val version: Int = session.navigationVersion,
) {
    val chapterIndex: Int get() = page.chapterIndex
    val pageIndex: Int get() = page.pageIndex
    val extent: Float get() = page.segment.extent
    val data: EpubPageData by lazy { EpubPageData(content, session.sourceIndex(chapterIndex)) }
    val sourceText: String get() = page.segment.content.sourceText
    private val current: Boolean get() = session.isActive && session.navigationVersion == version &&
        session.sourcePageForScroll(page) != null

    fun draw(scope: DrawScope) = scope.drawEpubPage(content)

    /** 返回保留原切片位置和有效期的新视图，不重排章节。 */
    fun withGalleryFrame(galleryIndex: Int, frameIndex: Int): EpubScrollSlice =
        EpubScrollSlice(session, page, content.selectGalleryFrame(galleryIndex, frameIndex), version)

    private fun hit(point: Offset): EpubPageHit? =
        if (current) session.sourceIndex(chapterIndex)?.let { content.hitTest(point, it) } else null

    fun cfiAt(point: Offset): String? = hit(point)?.cfi

    /** 用当前可见帧的正文局部坐标取得多看交互图或音视频封面对应的资源。 */
    fun mediaAt(point: Offset): EpubMedia? {
        val target = hit(point)?.point ?: return null
        if (target.offset != null) return null
        return session.loadedChapter(chapterIndex)?.mediaAt(target.sourcePath)
    }

    fun hitTest(point: Offset): EpubSourceHit? = hit(point)?.let(::EpubSourceHit)

    /** 按原文节点取得当前可见的字形及对象框，使用与命中相同的局部坐标。 */
    fun boundsForRange(range: EpubSourceRange): List<Rect> =
        if (current) content.sourceBounds(session.sourceIndex(chapterIndex), range) else emptyList()

    /** 同一排版内章级 UTF-16 偏移的半开区间，跨排版请使用范围 CFI。 */
    fun boundsForRange(start: Int, end: Int): List<Rect> =
        if (current) content.boundsForRange(start, end) else emptyList()

    suspend fun openLinkAt(point: Offset): EpubLinkResult {
        if (!session.isActive || session.navigationVersion != version) return EpubLinkResult.Unavailable
        if (content === page.segment.content) return session.links.openAt(point, page)
        session.links.checkActive()
        val source = session.sourcePageForScroll(page) ?: return EpubLinkResult.Unavailable
        val target = session.sourceIndex(chapterIndex)?.let { content.hitTest(point, it) }
        return session.links.openHit(target, source, chapterIndex)
    }

    /** 用户滚动时暂存首个可见切片和已滚过的高度。忽略旧切片。 */
    fun stagePosition(offset: Float) {
        if (current) session.stageScrollPosition(chapterIndex, pageIndex, offset, version)
    }

    internal fun viewport(reader: EpubSession, offset: Float): ReaderScrollViewport? =
        if (reader === session && current) ReaderScrollViewport(chapterIndex, pageIndex, offset, version) else null
}

/** 程序化回位目标。列表完成滚动后用实际首个可见切片确认，保留原文锚点。 */
class EpubScrollRestore internal constructor(
    private val session: EpubSession,
    private val target: ReaderScrollViewport,
) {
    val chapterIndex: Int get() = target.chapterIndex
    val pageIndex: Int get() = target.pageIndex
    val offset: Float get() = target.offset

    fun acknowledge(firstVisible: EpubScrollSlice, actualOffset: Float): Boolean {
        val actual = firstVisible.viewport(session, actualOffset) ?: return false
        return session.acknowledgeScrollRestore(actual, target)
    }
}
