package dev.composeepub.engine

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import okio.Path

/** 自建界面与阅读组件共用的开书参数。原文 CFI 可跨设备和排版配置恢复。 */
class EpubReadingRequest(val file: Path, val initialCfi: String? = null)

/**
 * 在调用者的界面协程中阅读。回调只收到已确认的原文位置。
 * 会话、页和弹窗资源随 [block] 结束而释放，不要将它们保存到作用域外。
 */
suspend fun <T> EpubEngine.read(
    request: EpubReadingRequest,
    onCfiChanged: (String) -> Unit = {},
    block: suspend CoroutineScope.(EpubReadingSession) -> T,
): T = withBook(
    request.file,
    initialPosition = request.initialCfi?.let { EpubPosition(it) },
    onPositionChanged = { onCfiChanged(it.cfi) },
) { session ->
    val reader = session.reading
    try {
        block(reader)
    } finally {
        reader.scrolling.flush()
    }
}

/** 阅读会话入口。导航方法在目标页就绪后返回，失败时保留已提交的位置。 */
class EpubReadingSession internal constructor(private val session: EpubSession) {
    /** 仅读取书内条目，最大 32 MiB。缺失、不可读或超出限额时返回 null。 */
    suspend fun readResource(path: String, maxBytes: Long): ByteArray? {
        require(maxBytes > 0) { "资源读取上限必须为正数" }
        return session.readResource(path, maxBytes)
    }

    val contents: EpubContents get() = session.metadata.contents
    val activeContentsPath: List<Int>? get() = session.activeTocPath
    val search = EpubTextSearch(session)
    val scrolling = EpubScrolling(session)
    val title: String get() = session.title
    val chapterCount: Int get() = session.chapterCount
    val chapterIndex: Int get() = session.currentChapterIndex
    val chapterTitle: String get() = session.currentChapterTitle
    val currentLocation: EpubLocation? get() = session.currentPosition?.location()
    val pageIndex: Int? get() = session.currentPageIndex
    /** 全书进度，取值 0 到 1，尚无可靠进度时为空。 */
    val readingProgress: Double? get() = session.readingPercent
    val currentCfi: String? get() = session.currentPosition?.cfi
    val currentPage: EpubPageView? get() = session.currentPage?.let(session::pageView)
    val footnote: StateFlow<EpubFootnotePopup?> get() = session.links.footnote

    /** 正文尺寸和可选字号使用 CSS 像素。再次调用时保留已确认的原文位置。 */
    suspend fun layout(width: Int, height: Int, fontSize: Float? = null, devicePixelRatio: Float = 1f): EpubPageView {
        require(fontSize == null || fontSize.isFinite() && fontSize > 0f) { "字号必须为正数" }
        val style = fontSize?.let { EpubReaderStyle(fontSize = it) }
        return session.pageView(session.layout(width, height, style, devicePixelRatio))
    }

    /** 自定义字体、行高、段距及对齐。沿用原分页器的重排和 CFI 恢复。 */
    suspend fun layoutWithStyle(
        width: Int, height: Int, style: EpubTextStyle, devicePixelRatio: Float = 1f,
    ): EpubPageView = session.pageView(session.layout(width, height, style.style, devicePixelRatio))

    /** 纸面边界以正文左上角为原点，单位为 CSS 像素。绘制时使用同一正文偏移。 */
    suspend fun layoutPaper(
        width: Int, height: Int, paper: Rect, style: EpubTextStyle? = null, devicePixelRatio: Float = 1f,
    ): EpubPageView = layoutForColorScheme(IntSize(width, height), false, style, devicePixelRatio, paper)

    /**
     * 用 [dark] 匹配书内 prefers-color-scheme，切换时按原文位置重排。绘制配色仍由宿主选择。
     * [viewport] 和可选的 [paper] 都以正文左上角为原点，使用 CSS 像素。
     */
    suspend fun layoutForColorScheme(
        viewport: IntSize, dark: Boolean, style: EpubTextStyle? = null, devicePixelRatio: Float = 1f, paper: Rect? = null,
    ): EpubPageView {
        if (paper != null) {
            require(paper.isFinite && paper.left <= 0f && paper.top <= 0f &&
                paper.right >= viewport.width && paper.bottom >= viewport.height) { "纸面必须包含正文区域" }
        }
        return session.pageView(session.layoutPaper(viewport, style?.style, devicePixelRatio, paper, dark))
    }

    /** 按目录中的真实锚点跳转。纯分组没有目标，返回空值且不移动阅读位置。 */
    suspend fun goToContents(item: EpubContentsEntry): EpubPageView? {
        if (item.chapterIndex == null) return null
        session.jumpToTocEntry(item.entry)
        return session.pageView(session.awaitPage())
    }

    /** 书首或书尾无法继续翻页时返回 false。 */
    suspend fun turnPage(forward: Boolean): Boolean = session.turnPage(forward)

    /**
     * 目标页就绪后，宿主在 [preview] 中绘制翻页过程。返回 true 提交，false 回弹。
     * 只在回调期间使用目标页。书首书尾返回 false 且不执行回调。重排或导航替换时取消提交。
     */
    suspend fun turnPageWithPreview(forward: Boolean, preview: suspend (EpubPageData) -> Boolean): Boolean =
        session.turnPageWithPreview(forward) { preview(EpubPageData(it, session.sourceIndex(it.spineIndex))) }

    suspend fun goToChapter(index: Int): EpubPageView {
        session.jumpToChapter(index)
        return session.pageView(session.awaitPage())
    }

    suspend fun goToCfi(cfi: String): EpubPageView {
        session.jumpToCfi(cfi)
        return session.pageView(session.awaitPage())
    }

    /** 从同一已排版章节的两个点构造区间。反向、空区间及无效端点返回空值。 */
    fun sourceRange(startCfi: String, endCfi: String, chapterIndex: Int = this.chapterIndex): EpubSourceRange? {
        val index = session.sourceIndex(chapterIndex) ?: return null
        val start = index.resolve(startCfi) ?: return null
        val end = index.resolve(endCfi, preferPrevious = true) ?: return null
        val cfi = index.rangeAt(start, end) ?: return null
        return index.sourceRange(cfi)
    }

    /** 重新验证已保存的范围 CFI。滚动邻章请传入切片的章节下标。 */
    fun resolveRange(cfi: String, chapterIndex: Int = this.chapterIndex): EpubSourceRange? =
        session.sourceIndex(chapterIndex)?.sourceRange(cfi)

    fun dismissFootnote() = session.links.dismissFootnote()
}

/** 一次排版交付的正文页。绘制、点击和命中使用同一正文区的 CSS 像素坐标。 */
class EpubPageView internal constructor(
    private val session: EpubSession, private val page: EpubPage, private val source: EpubPage = page,
) {
    private val current: Boolean get() = session.isActive && session.currentPage === source
    val width: Int get() = page.viewportWidth
    val height: Int get() = page.viewportHeight
    val data: EpubPageData by lazy { EpubPageData(page, session.sourceIndex(page.spineIndex)) }
    val sourceText: String get() = page.sourceText
    val firstCfi: String? get() = page.firstCfi
    val endCfi: String? get() = page.endCfi

    fun draw(scope: DrawScope) = scope.drawEpubPage(page)

    /** 返回只改变可见帧的新视图。请使用该视图绘制、命中和打开链接。 */
    fun withGalleryFrame(galleryIndex: Int, frameIndex: Int): EpubPageView =
        EpubPageView(session, page.selectGalleryFrame(galleryIndex, frameIndex), source)

    private fun hit(point: Offset): EpubPageHit? =
        if (current) session.sourceIndex(page.spineIndex)?.let { page.hitTest(point, it) } else null

    /** 页面已被替换、会话关闭或未命中原文时返回 null。 */
    fun cfiAt(point: Offset): String? = hit(point)?.cfi

    /** 用当前可见帧的正文局部坐标取得多看交互图或音视频封面对应的资源。 */
    fun mediaAt(point: Offset): EpubMedia? {
        val target = hit(point)?.point ?: return null
        if (target.offset != null) return null
        return session.loadedChapter(page.spineIndex)?.mediaAt(target.sourcePath, page)
    }

    fun hitTest(point: Offset): EpubSourceHit? = hit(point)?.let(::EpubSourceHit)

    /** 按原文节点取得当前可见的字形及对象框，使用与命中相同的局部坐标。 */
    fun boundsForRange(range: EpubSourceRange): List<Rect> =
        if (current) page.sourceBounds(session.sourceIndex(session.currentChapterIndex), range) else emptyList()

    /** 同一排版内章级 UTF-16 偏移的半开区间，跨排版请使用范围 CFI。 */
    fun boundsForRange(start: Int, end: Int): List<Rect> =
        if (current) page.boundsForRange(start, end) else emptyList()

    suspend fun openLinkAt(point: Offset): EpubLinkResult {
        if (source === page) return session.links.openAt(point, page)
        session.links.checkActive()
        if (session.currentPage !== source) return EpubLinkResult.Unavailable
        val target = session.sourceIndex(page.spineIndex)?.let { page.hitTest(point, it) }
        return session.links.openHit(target, source, page.spineIndex)
    }
}
