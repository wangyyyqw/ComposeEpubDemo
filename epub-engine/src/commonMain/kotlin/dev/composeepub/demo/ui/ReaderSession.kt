package dev.composeepub.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.css.AuthorRules
import dev.composeepub.demo.css.ChapterStyleOptions
import dev.composeepub.demo.css.prepareStyles
import dev.composeepub.demo.css.CssStyleSheets
import dev.composeepub.demo.css.CssViewport
import dev.composeepub.demo.css.FootnoteStyleContext
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.DEFAULT_FONT_SIZE
import dev.composeepub.demo.css.DEFAULT_LINE_HEIGHT
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.prepareChapterStylesWithCancellation
import dev.composeepub.demo.css.prepareFootnotePopupWithCancellation
import dev.composeepub.demo.css.prepareDirectFootnoteFallbackWithCancellation
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.epub.ChapterDocumentIndex
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.engine.EpubLinks
import dev.composeepub.engine.EpubMetadata
import dev.composeepub.engine.EpubReadingSession
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubDocumentTarget
import dev.composeepub.demo.epub.EpubFootnote
import dev.composeepub.demo.epub.EpubExactEntryRead
import dev.composeepub.demo.epub.EpubLinkKind
import dev.composeepub.demo.epub.EpubResolvedLink
import dev.composeepub.demo.epub.EpubTocEntry
import dev.composeepub.demo.epub.decodeEpubText
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.hasPageContent
import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.ChapterResumePoint
import dev.composeepub.demo.layout.ChapterResumeRejected
import dev.composeepub.demo.layout.ChapterResumeRequest
import dev.composeepub.demo.layout.ParagraphLayoutCache
import dev.composeepub.demo.layout.ParagraphLayoutCacheStats
import dev.composeepub.demo.layout.ReaderSourceMarkerKind
import dev.composeepub.demo.layout.ScrollChapterLayout
import dev.composeepub.demo.layout.ScrollPageSegment
import dev.composeepub.demo.layout.paginateChapterCooperatively
import dev.composeepub.demo.layout.ChapterLayoutContract
import dev.composeepub.demo.layout.TextPageBreaks
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageBounds
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.ReaderPageHit
import dev.composeepub.demo.position.ReaderPageHint
import dev.composeepub.demo.position.ReaderPosition
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.search.ChapterSearchText
import dev.composeepub.demo.search.ReaderSearchHit
import dev.composeepub.demo.search.ReaderSearchSource
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import dev.composeepub.demo.navigation.ChapterTocIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.toByteString
import kotlin.coroutines.CoroutineContext
import kotlin.math.roundToInt
import kotlin.time.TimeSource

data class PageTarget(val chapterIndex: Int, val pageIndex: Int?)

private const val TurnReservePages = 4

private data class Pagination(
    val viewport: IntSize, val measurer: TextMeasurer, val readerStyle: CssReaderStyle?, val devicePixelRatio: Float,
    val layoutContract: ChapterLayoutContract, val paper: Rect?, val dark: Boolean = false,
)
private class ChapterReadFailure(cause: okio.IOException) : okio.IOException(cause.message.orEmpty(), cause)

private data class NavigationRequest(val target: ReaderNavigationTarget, val chapterIndex: Int, val ratio: Double? = null)
private data class SearchHighlightRequest(val hit: ReaderSearchHit, val cfi: String, val version: Int)
private data class ChapterPreparation(
    val chapter: EpubChapter, val styled: StyledChapter,
    val coordinates: ChapterTextCoordinates, val lease: BookFonts.ChapterLease,
)
private data class FootnoteDisplayPreparation(
    val resolved: EpubResolvedLink,
    val styled: StyledChapter?,
    val display: ReaderFootnoteDisplay? = null,
    val chapter: EpubChapter? = null,
)
private class PaginationHints(val priorityPage: Int?, val cached: CachedPageBoundaries)
private data class ChapterPageContent(
    val chapter: EpubChapter, val index: ChapterPageIndex,
    val coordinates: ChapterTextCoordinates, val tocIndex: ChapterTocIndex,
    val pageBreaks: TextPageBreaks?,
    var resumePoints: List<ChapterResumePoint> = emptyList(),
)
private data class ChapterPageBatch(
    val content: ChapterPageContent, val pages: List<ReaderPage>,
    val estimate: ChapterPayloadEstimate, val complete: Boolean, val fontDependency: String,
)
private data class ChapterPageDraft(
    val content: ChapterPageContent, val pages: List<ReaderPage>,
    val fontBytes: Map<FontSourceKey, Long>, val complete: Boolean, val fontDependency: String,
)

/** 采用每个文本节点最终计算色；透明祖先下显式恢复可见色的后代仍可定位。 */
private fun transparentTextPaths(root: StyledElement): Set<List<Int>> = buildSet {
    fun collect(node: StyledElement) {
        for (child in node.children) when (child) {
            is StyledText -> if (node.style.color?.shr(24) == 0u) child.sourcePath?.let(::add)
            is StyledElement -> collect(child)
        }
    }
    collect(root)
}

class ReaderSession internal constructor(
    private val book: EpubBook,
    private val decodeImage: (ByteArray) -> ImageBitmap?,
    private val fonts: BookFonts,
    fontResolver: Lazy<FontFamily.Resolver>,
    private val scope: CoroutineScope,
    initialCfi: String? = null,
    private val onPositionChanged: (String) -> Unit = {},
    private val cacheBudget: ChapterCacheBudget = ChapterCacheBudget(),
    private val imageResources: ReaderImageResources? = null,
    initialPageHint: ReaderPageHint? = null,
    private val contentRevision: String? = null,
    private val paginationCache: BookPaginationCache? = null,
    private val authorRules: AuthorRules = AuthorRules(),
    private val onReadingPositionChanged: (ReaderPosition) -> Unit = {},
) : ReaderSearchSource {
    /** 复用当前归档的书架信息，不额外加载封面。 */
    val metadata = EpubMetadata(book)
    val links = EpubLinks(this, scope)
    /** 供完整会话与阅读组件共用，避免为目录和搜索另开一本书。 */
    val reading: EpubReadingSession by lazy { EpubReadingSession(this) }
    internal fun pageView(page: ReaderPage) = chapterCache.published.view(this, page)
    internal val scrollSlices get() = chapterCache.published.slices(this)
    val title: String = metadata.title
    val fontResolver by fontResolver

    private val events = ReaderSessionEvents { links.dismissFootnote() }
    private val tasks = ReaderSessionTasks()
    private val worker = Mutex()
    private val rendering = PaginationScheduler()
    private val contentCache = ReaderContentCache()
    private val paragraphCache = ParagraphLayoutCache()
    private val chapterCache = ReaderChapterCache(cacheBudget, contentCache, paragraphCache, imageResources)
    private var fontResourcesClosed = false
    private var pagination: Pagination? = null
    private val chapters: Map<Int, ChapterPages> get() = chapterCache.chapters
    private val scrollLayouts: MutableMap<Int, ScrollChapterState> get() = chapterCache.scrollLayouts
    private val positions = ReaderPositionTracker(
        initialChapter = initialCfi?.let(book::chapterIndexForCfi) ?: 0,
        initialCfi = initialCfi,
        initialPageHint = initialPageHint?.takeIf {
            initialCfi != null && contentRevision != null && it.contentRevision == contentRevision &&
                it.pageIndex >= 0
        }?.let {
            it.copy(scrollOffset = it.scrollOffset?.takeIf { offset -> offset.isFinite() && offset >= 0f })
        },
        contentRevision = contentRevision,
        onPositionChanged = onPositionChanged,
        onReadingPositionChanged = onReadingPositionChanged,
    )
    private var chapterIndex: Int
        get() = positions.chapterIndex
        set(value) { positions.chapterIndex = value }
    private var pageIndex: Int
        get() = positions.pageIndex
        set(value) { positions.pageIndex = value }
    private var anchorCfi: String?
        get() = positions.anchorCfi
        set(value) { positions.anchorCfi = value }
    private var pendingCfi: String?
        get() = positions.pendingCfi
        set(value) { positions.pendingCfi = value }
    private var pendingPageHint: ReaderPageHint?
        get() = positions.pendingPageHint
        set(value) { positions.pendingPageHint = value }
    // 无原文来源页的空锚点也算已初始化，重排不能重新选取另一页的页首。
    private var anchorInitialized: Boolean
        get() = positions.anchorInitialized
        set(value) { positions.anchorInitialized = value }
    private var positionReady: Boolean
        get() = positions.positionReady
        set(value) { positions.positionReady = value }
    private var explicitChapter: Int? = null
    private var idleRetry: Job? = null
    private var readingDirection: Int
        get() = positions.readingDirection
        set(value) { positions.readingDirection = value }
    private var navigation: NavigationRequest? = null
    private var pendingSearchHighlight: SearchHighlightRequest? = null
    private var activeSearchHighlight: SearchHighlightRequest? = null
    private var highlightTimer: Job? = null
    private var searchHighlightState by mutableStateOf<ReaderSearchHighlight?>(null)
    private var stagedScroll by mutableStateOf<ReaderScrollViewport?>(null)
    // 程序恢复的目标与实际钳制视口分开；ack 不能逐次改写已保存的精确偏移。
    private var confirmedScroll: ReaderScrollViewport? = null
    private var scrollPositionDirty = false
    private var pendingScrollNotification: String? = null
    private var viewportSnapshotProvider: (() -> ReaderScrollViewport?)? = null
    private var scrollRestore by mutableStateOf<ReaderScrollViewport?>(null)
    private var scrollRestorePending = true
    var navigationState: ReaderNavigationState by mutableStateOf(ReaderNavigationState.Idle)
        private set
    /** UI 在发起菜单跳转时应重置已有翻页手势；等待期间 commit 不接收旧翻页结果。 */
    var navigationVersion: Int
        get() = events.navigationVersion
        private set(value) { events.navigationVersion = value }
    private var layoutMode by mutableStateOf(ReadingLayoutMode.Paged)
    val readingLayoutMode: ReadingLayoutMode get() = layoutMode
    val currentChapterIndex: Int get() = chapterIndex
    /** 当前已提交物理页的零基序号；连续模式书签也使用真实页号。 */
    val currentPageIndex: Int? get() = currentPage?.let { pageIndex }
    val chapterCount: Int get() = book.chapters.size
    /** 当前及邻章已发布的滚动片段；窗口范围与分页会话的章节缓存一致。 */
    val scrollPages: List<ReaderScrollPage>
        get() = buildList {
            forEachScrollChapter { index, segments ->
                for (segment in segments) add(ReaderScrollPage(index, segment.pageIndex, segment))
            }
        }

    internal fun snapshotScrollSegments(): List<ScrollPageSegment> = buildList {
        forEachScrollChapter { _, segments -> addAll(segments) }
    }

    /** 已完整排版章节的连续滚动高度；章节仍在增量发布时返回 null。 */
    fun completeScrollChapterExtent(chapterIndex: Int): Float? {
        val ready = (chapters[chapterIndex] as? ChapterPages.Ready)?.takeIf { it.complete } ?: return null
        return scrollState(chapterIndex, ready).layout.extent
    }

    private inline fun forEachScrollChapter(visit: (Int, List<ScrollPageSegment>) -> Unit) {
        for (index in nearbyChapterIndices()) {
            val ready = chapters[index] as? ChapterPages.Ready ?: continue
            // 前章只在真实章尾就绪时接入，避免将正在补排的章首拼到本章前面。
            if (index < chapterIndex && !ready.complete) continue
            if (ready.firstPageIndex == 0) visit(index, scrollState(index, ready).layout.segments)
        }
    }

    /** 仅由程序化导航、重排和模式切换设置；用户 stage 不产生新的回位目标。 */
    val scrollRestorePosition: ReaderScrollViewport? get() = scrollRestore?.takeIf {
        readingLayoutMode == ReadingLayoutMode.ContinuousScroll && navigation == null && currentPage != null &&
            it.navigationVersion == navigationVersion
    }
    /** 当前已提交页在本章 Session 实际页序中的一基序号；加载中不显示估算值。 */
    val currentChapterPageNumber: Int? get() = currentPage?.let { pageIndex + 1 }
        ?.takeIf { readingLayoutMode != ReadingLayoutMode.ContinuousScroll }
    /** 只在整章封页成功后显示总页数，部分发布期间不把当前批次数当作总数。 */
    val currentChapterPageCount: Int? get() = if (currentPage == null) null else
        (chapters[chapterIndex] as? ChapterPages.Ready)?.takeIf { it.complete && !it.failed }?.pageCount
    val currentChapterTitle: String
        get() = book.chapters.getOrNull(chapterIndex)?.title?.takeIf(String::isNotBlank) ?: "第 ${chapterIndex + 1} 章"
    val toc: List<EpubTocEntry> get() = book.toc
    val activeTocPath: List<Int>? get() = (chapters[chapterIndex] as? ChapterPages.Ready)?.tocIndex?.activePath(currentCfi)
    /** 最近已提交位置的全书比例，分页和未完成导航不会改写这个值。 */
    var readingPercent: Double?
        get() = positions.readingPercent
        private set(value) { positions.updateProgress(value) }

    /** 将配置映射到当前稳定会话值；进度只读真实 readingPercent，不推算章节权重。 */
    fun cornerValue(content: ReaderCornerContent): String? {
        if (currentPage == null) return null
        return when (content) {
            ReaderCornerContent.Hidden -> null
            ReaderCornerContent.ChapterTitle -> currentChapterTitle
            ReaderCornerContent.BookTitle -> title
            ReaderCornerContent.ChapterPage -> currentChapterPageNumber?.let { "第 $it 页" }
            ReaderCornerContent.Progress -> readingPercent
                ?.takeIf { it.isFinite() && it in 0.0..1.0 }
                ?.let { "${(it * 100).roundToInt()}%" }
        }
    }

    /** 已交付页面在取消后仍可读取；交互必须另行检查会话任务是否存活。 */
    val isActive: Boolean get() = scope.coroutineContext[Job]?.isActive != false
    val currentPage: ReaderPage? get() = if (positionReady) {
        (chapters[chapterIndex] as? ChapterPages.Ready)?.localPage(pageIndex)
    } else null
    val currentChapterFailed: Boolean get() = chapters[chapterIndex].hasFailed()
    /** 当前章仍有分页请求但尚未交付首批页时也算待完成，不能把 Loading 误报为空闲。 */
    val currentChapterPending: Boolean get() = when (val state = chapters[chapterIndex]) {
        ChapterPages.Loading -> true
        is ChapterPages.Ready -> !state.complete && !state.failed
        else -> false
    }
    /** 当前视口的首个可见来源，供书签、目录等纸面定位使用。 */
    val currentCfi: String?
        get() {
            if (currentPage == null) return null
            if (readingLayoutMode == ReadingLayoutMode.ContinuousScroll) {
                val viewport = stagedScroll?.takeIf { it.navigationVersion == navigationVersion }
                    ?: scrollRestore?.takeIf { it.navigationVersion == navigationVersion }
                if (viewport != null) {
                    val ready = chapters[viewport.chapterIndex] as? ChapterPages.Ready ?: return null
                    return scrollState(viewport.chapterIndex, ready).index.cfiAt(viewport.pageIndex, viewport.offset)
                }
            }
            return (chapters[chapterIndex] as? ChapterPages.Ready)?.index?.cfiForPage(pageIndex)
        }
    /** 直接 CFI 导航和重排保留的逻辑阅读锚点，可以位于可见行内部。 */
    val readingCfi: String? get() = anchorCfi ?: currentCfi
    /** 可见位置的显式别名；与逻辑阅读锚点分开。 */
    val visibleCfi: String? get() = currentCfi
    /** 当前视口命中行的显示文字；图片和表格外层的空显示行保持为空。 */
    val currentLineText: String
        get() {
            val committed = currentPage ?: return ""
            val viewport = if (readingLayoutMode == ReadingLayoutMode.ContinuousScroll) {
                stagedScroll?.takeIf { it.navigationVersion == navigationVersion }
                    ?: scrollRestore?.takeIf { it.navigationVersion == navigationVersion }
            } else null
            val index = viewport?.chapterIndex ?: chapterIndex
            val ready = chapters[index] as? ChapterPages.Ready ?: return ""
            val page = if (viewport != null) {
                scrollState(index, ready).layout.segmentAt(viewport.pageIndex)?.content
                    ?: return ""
            } else committed
            return page.lineTextAt(viewport?.offset, ready.chapter.root)
        }
    /** 最后已确认的完整快照；关书取消分页后仍可保存，不临时拼接未就绪的页号。 */
    val currentPosition: ReaderPosition? get() = positions.currentPosition
    override val searchChapterCount: Int get() = chapterCount
    override val searchNavigationVersion: Int get() = navigationVersion
    val searchHighlight: ReaderSearchHighlight? get() = searchHighlightState?.takeIf {
        scope.coroutineContext[Job]?.isActive != false && it.chapterIndex == chapterIndex && it.navigationVersion == navigationVersion
    }
    val searchHighlightRects get() = searchHighlight?.rectsForPage(pageIndex).orEmpty()

    internal fun loadedChapter(index: Int): EpubChapter? = (chapters[index] as? ChapterPages.Ready)?.chapter

    internal suspend fun readResource(path: String, maxBytes: Long): ByteArray? {
        check(isActive) { "阅读会话已关闭" }
        return withContext(Dispatchers.IO) { book.readResource(path, maxBytes) }
    }

    internal fun sourceIndex(index: Int): ChapterCfiIndex? =
        if (isActive) (chapters[index] as? ChapterPages.Ready)?.index?.cfiIndex else null

    /** 用当前正式页索引命中正文；调用者传入的坐标以页内 CSS px 为单位。 */
    fun hitTestCurrentPage(position: Offset): ReaderPageHit? =
        (chapters[chapterIndex] as? ChapterPages.Ready)?.index?.hitTest(pageIndex, position)

    /** 连续滚动命中指定片段；坐标仍是片段内容的页内 CSS 坐标。 */
    fun hitTestScrollPage(chapterIndex: Int, pageIndex: Int, position: Offset): ReaderPageHit? {
        val ready = chapters[chapterIndex] as? ChapterPages.Ready ?: return null
        val state = scrollState(chapterIndex, ready)
        val segment = state.layout.segmentAt(pageIndex) ?: return null
        return segment.content.hitTest(position, ready.index.cfiIndex)
    }

    /** 切片使用裁剪后的坐标命中，异步资源校验仍绑定产生它的原始分页。 */
    internal fun sourcePageForScroll(page: ReaderScrollPage): ReaderPage? {
        if (readingLayoutMode != ReadingLayoutMode.ContinuousScroll || page.chapterIndex !in nearbyChapterIndices()) return null
        val ready = chapters[page.chapterIndex] as? ChapterPages.Ready ?: return null
        if (scrollState(page.chapterIndex, ready).layout.segmentAt(page.pageIndex) !== page.segment) return null
        return ready.localPage(page.pageIndex)
    }

    /** 页面正文手势先同步筛选最近链接，只让真正的脚注/尾注进入异步资源路径。 */
    fun isFootnoteHit(hit: ReaderPageHit): Boolean = isFootnoteHit(hit, chapterIndex)

    /** 邻章切片命中必须沿该章 DOM 查链接，不改变当前阅读位置。 */
    fun isFootnoteHit(hit: ReaderPageHit, chapterIndex: Int): Boolean {
        val ready = chapters[chapterIndex] as? ChapterPages.Ready ?: return false
        return ready.coordinates.nearestLink(hit.point.sourcePath)?.kind in setOf(EpubLinkKind.Footnote, EpubLinkKind.Endnote)
    }

    /** 只把实际命中且可解析到 spine 文档的普通链接交给正式会话导航。 */
    fun documentTargetFromHit(hit: ReaderPageHit): EpubDocumentTarget? = documentTargetFromHit(hit, chapterIndex)

    fun documentTargetFromHit(hit: ReaderPageHit, chapterIndex: Int): EpubDocumentTarget? {
        val ready = chapters[chapterIndex] as? ChapterPages.Ready ?: return null
        val link = ready.coordinates.nearestLink(hit.point.sourcePath) ?: return null
        if (link.kind != EpubLinkKind.Link && link.kind != EpubLinkKind.Backlink) return null
        val href = link.href ?: return null
        return book.resolveDocumentTarget(ready.chapter.path, href)
    }

    /** 只沿命中 DOM 路径的祖先找最近链接，且最近链接本身必须被识别为脚注或尾注。 */
    suspend fun resolveFootnoteFromHit(
        hit: ReaderPageHit,
        expectedPage: ReaderPage,
        expectedChapterIndex: Int,
        expectedNavigationVersion: Int,
    ): EpubResolvedLink? = withFootnoteLink(hit, expectedPage, expectedChapterIndex, expectedNavigationVersion) { link, checkTraversal, _ ->
        prepareFootnoteDisplay(link, checkTraversal, dialog = false).resolved
    }

    suspend fun prepareFootnoteFromHit(
        hit: ReaderPageHit,
        expectedPage: ReaderPage,
        expectedChapterIndex: Int,
        expectedNavigationVersion: Int,
        acquired: (ReaderFootnoteFonts) -> Unit,
    ): PreparedReaderFootnote? = withFootnoteLink(hit, expectedPage, expectedChapterIndex,
        expectedNavigationVersion) { link, checkTraversal, checkRequest ->
        val prepared = prepareFootnoteDisplay(link, checkTraversal, dialog = true)
        checkRequest()
        prepareFootnoteFonts(prepared, checkRequest, acquired)
    }

    /** 与最后字体归还共用 worker；不等待仍持有不可变投影的组合。 */
    internal suspend fun closeFontResources() = withContext(NonCancellable + Dispatchers.IO) {
        worker.withLock {
            fontResourcesClosed = true
            fonts.close()
        }
        contentCache.clear()
        paragraphCache.clear()
    }

    private suspend fun <T : Any> withFootnoteLink(
        hit: ReaderPageHit,
        expectedPage: ReaderPage,
        expectedChapterIndex: Int,
        expectedNavigationVersion: Int,
        consume: (EpubResolvedLink, () -> Unit, () -> Unit) -> T,
    ): T? = withContext(Dispatchers.IO) {
        val ready = chapters[expectedChapterIndex] as? ChapterPages.Ready ?: return@withContext null
        if (!isFootnoteRequestCurrent(expectedPage, expectedChapterIndex, expectedNavigationVersion, ready)) return@withContext null
        val nearest = ready.coordinates.nearestLink(hit.point.sourcePath) ?: return@withContext null
        if (nearest.kind != EpubLinkKind.Footnote && nearest.kind != EpubLinkKind.Endnote) return@withContext null
        val context = currentCoroutineContext()
        val resolved = worker.withLock {
            if (fontResourcesClosed) return@withLock null
            val checkRequest = {
                context.ensureActive()
                if (!isFootnoteRequestCurrent(expectedPage, expectedChapterIndex, expectedNavigationVersion, ready)) {
                    throw CancellationException("脚注所属页面已改变")
                }
            }
            // 仅在 DOM 和样式遍历中分批读取页面状态，字体加载与交付仍逐次校验原页。
            var checks = 0
            val checkTraversal = {
                if (++checks == 256) {
                    checks = 0
                    checkRequest()
                } else context.ensureActive()
            }
            context.ensureActive()
            if (!isFootnoteRequestCurrent(expectedPage, expectedChapterIndex, expectedNavigationVersion, ready)) null
            else {
                val link = book.resolveLinkWithCancellation(ready.chapter, nearest, checkTraversal)
                if (link.footnote == null) null else consume(link, checkTraversal, checkRequest)
            }
        }
        context.ensureActive()
        resolved?.takeIf { isFootnoteRequestCurrent(expectedPage, expectedChapterIndex, expectedNavigationVersion, ready) }
    }

    /** 所有字体解析在 worker 内完成；跨 dispatcher 之前先登记外层 pending 所有者。 */
    private fun prepareFootnoteFonts(
        prepared: FootnoteDisplayPreparation, checkCancellation: () -> Unit, acquired: (ReaderFootnoteFonts) -> Unit,
    ): PreparedReaderFootnote {
        val note = prepared.resolved.footnote ?: return PreparedReaderFootnote(prepared.resolved, null)
        val inlineLines = prepared.display?.let { display ->
            val chapter = prepared.chapter
            if (chapter == null) emptyList() else {
                val width = pagination?.let { minOf(it.viewport.width / it.devicePixelRatio, 520f) } ?: 360f
                resolveFootnoteInlineImages(display, chapter, book, width, checkCancellation)
            }
        }.orEmpty()
        val hasInlineImages = inlineLines.any { line ->
            line.items.any { it is ReaderFootnoteProjectedImage }
        }
        if (!hasInlineImages) {
            val content = note.displayContent ?: return PreparedReaderFootnote(prepared.resolved, null)
            val root = readerFootnoteFontRoot(content, checkCancellation) ?: return PreparedReaderFootnote(prepared.resolved, null)
            val styled = checkNotNull(prepared.styled).copy(root = root)
            val lease = fonts.chapterLease(styled) { path ->
                checkCancellation()
                book.readFont(path).also { checkCancellation() }
            }
            var transferred = false
            try {
                val text = projectReaderFootnoteText(content, lease.resolve, checkCancellation)
                checkCancellation()
                val holder = ReaderFootnoteFonts(text) { releaseFootnoteFonts(lease) }
                acquired(holder)
                transferred = true
                return PreparedReaderFootnote(prepared.resolved, holder)
            } finally {
                if (!transferred) lease.close()
            }
        }
        val content = note.displayContent
        val root = content?.let { readerFootnoteFontRoot(it, checkCancellation) }
        val lease = root?.let { fontRoot ->
            val styled = checkNotNull(prepared.styled).copy(root = fontRoot)
            fonts.chapterLease(styled) { path ->
                checkCancellation()
                book.readFont(path).also { checkCancellation() }
            }
        }
        var transferred = false
        try {
            val text = projectReaderFootnoteDisplay(inlineLines, lease?.resolve ?: { null }, checkCancellation)
            checkCancellation()
            val holder = ReaderFootnoteFonts(text) { lease?.let(::releaseFootnoteFonts) }
            acquired(holder)
            transferred = true
            return PreparedReaderFootnote(prepared.resolved, holder)
        } finally {
            if (!transferred) lease?.close()
        }
    }

    private fun releaseFootnoteFonts(lease: BookFonts.ChapterLease) {
        CoroutineScope(NonCancellable + Dispatchers.IO).launch {
            worker.withLock { lease.close() }
        }
    }

    /** 链接注释沿用当前视口的章节样式；未变时直接复用分页缓存，避免每次弹窗重算整章。 */
    private fun prepareFootnoteDisplay(
        resolved: EpubResolvedLink, checkCancellation: () -> Unit, dialog: Boolean,
    ): FootnoteDisplayPreparation {
        val note = resolved.footnote ?: return FootnoteDisplayPreparation(resolved, null)
        val loadResource: (String) -> ByteArray? = { path ->
            checkCancellation()
            book.readResource(path).also { checkCancellation() }
        }
        val chapter = note.directReferenceChapter ?: note.sourceChapter ?: return FootnoteDisplayPreparation(resolved, null)
        val styles = pagination?.let { request ->
            val viewport = CssViewport(request.viewport, request.dark)
            val author = authorRules.read(chapter.styleSheets, viewport) {
                CssStyleSheets(chapter.resourcePaths, viewport, loadResource).readAuthor(chapter.styleSheets, checkCancellation)
            }
            FootnoteStyleContext(request.readerStyle, viewport, author)
        }
        if (note.directReferenceChapter != null) {
            val generated = note.directNoteText?.takeIf(String::isNotEmpty)?.let { text ->
                val popup = prepareFootnotePopupWithCancellation(chapter, resolved.reference.sourcePath,
                    styles, loadResource, checkCancellation)
                readerGeneratedFootnoteDisplay(popup?.root, text, checkCancellation, dialog)?.let { display ->
                    FootnoteDisplayPreparation(resolved.copy(footnote = note.copy(displayText = display.text,
                        displayContent = display.content)), popup, display, chapter)
                }
            }
            if (generated != null) return generated
            val styled = prepareDirectFootnoteFallbackWithCancellation(chapter,
                resolved.reference.sourcePath, styles, loadResource, checkCancellation)
            val fallback = styled?.let { readerStyledFootnoteDisplay(it.root, resolved.reference.label, checkCancellation, dialog) }
            return FootnoteDisplayPreparation(resolved.copy(footnote = note.copy(
                displayText = fallback?.text?.takeIf(String::isNotEmpty),
                displayContent = fallback?.content?.takeIf { it.text.isNotEmpty() },
            )), styled, fallback, chapter)
        }
        val styled = prepareFootnoteStyledChapter(chapter, note.definitionPath, styles, loadResource, checkCancellation)
        val display = readerFootnoteDisplay(note, styled.root, resolved.reference.label, checkCancellation, dialog)
        return FootnoteDisplayPreparation(resolved.copy(footnote = note.copy(
            displayText = display?.text?.takeIf(String::isNotEmpty),
            displayContent = display?.content?.takeIf { it.text.isNotEmpty() },
        )), styled, display, chapter)
    }

    private fun prepareFootnoteStyledChapter(
        chapter: EpubChapter, definitionPath: List<Int>?, styles: FootnoteStyleContext?,
        loadResource: (String) -> ByteArray?, checkCancellation: () -> Unit,
    ): StyledChapter {
        val readerStyle = styles?.readerStyle
        val baseFontSize = if (readerStyle == null) DEFAULT_FONT_SIZE else 16f
        val baseLineHeight = if (readerStyle == null) DEFAULT_LINE_HEIGHT else null
        if (styles == null) return prepareChapterStylesWithCancellation(
            chapter, baseFontSize, baseLineHeight, null, loadResource, checkCancellation,
        )
        val viewport = styles.viewport
        return contentCache.prepared(chapter, styles.author, viewport.size.width, viewport.size.height, viewport.dark,
            baseFontSize, baseLineHeight, readerStyle)?.styled
            ?: ChapterDocumentIndex(chapter, checkCancellation).prepareStyles(
                ChapterStyleOptions(readerStyle, viewport, styles.author), loadResource, checkCancellation,
                definitionPath = definitionPath,
            )
    }

    fun footnoteImageLease(): ReaderImageOwnership.Lease? =
        imageResources?.imageLease(ReaderImageOwnerKind.Preparing)

    /** 正式 owner 路进入共同账本；旧无 owner 调用保持20MiB直读。 */
    suspend fun loadFootnoteImages(
        footnote: EpubFootnote,
        expectedPage: ReaderPage,
        expectedChapterIndex: Int,
        expectedNavigationVersion: Int,
        owner: ReaderImageOwnership.Lease? = null,
    ): List<ReaderFootnoteImage> = withContext(Dispatchers.IO) {
        val ready = chapters[expectedChapterIndex] as? ChapterPages.Ready ?: return@withContext emptyList()
        if (!isFootnoteRequestCurrent(expectedPage, expectedChapterIndex, expectedNavigationVersion, ready)) {
            return@withContext emptyList()
        }
        val context = currentCoroutineContext()
        val imageByteLimit = imageResources?.footnoteByteLimit ?: ReaderImagePolicy().maxImageBytes
        footnote.imagePaths.distinct().map { path ->
            context.ensureActive()
            ensureFootnoteRequestCurrent(expectedPage, expectedChapterIndex, expectedNavigationVersion, ready)
            val bitmap = try {
                loadFootnoteBitmap(path, imageByteLimit, owner)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
            ensureFootnoteRequestCurrent(expectedPage, expectedChapterIndex, expectedNavigationVersion, ready)
            ReaderFootnoteImage(path, bitmap)
        }
    }

    /** 每个URL独立完成；最终批量接口仍保持原路径顺序与兼容行为。 */
    fun footnoteImageUpdates(
        footnote: EpubFootnote,
        expectedPage: ReaderPage,
        expectedChapterIndex: Int,
        expectedNavigationVersion: Int,
        owner: ReaderImageOwnership.Lease?,
    ): Flow<ReaderFootnoteImage> = channelFlow {
        val ready = chapters[expectedChapterIndex] as? ChapterPages.Ready ?: return@channelFlow
        if (!isFootnoteRequestCurrent(expectedPage, expectedChapterIndex, expectedNavigationVersion, ready)) {
            return@channelFlow
        }
        val imageByteLimit = imageResources?.footnoteByteLimit ?: ReaderImagePolicy().maxImageBytes
        footnote.imagePaths.distinct().map { path -> async {
            ensureFootnoteRequestCurrent(expectedPage, expectedChapterIndex, expectedNavigationVersion, ready)
            val bitmap = try {
                loadFootnoteBitmap(path, imageByteLimit, owner)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
            ensureFootnoteRequestCurrent(expectedPage, expectedChapterIndex, expectedNavigationVersion, ready)
            send(ReaderFootnoteImage(path, bitmap))
        } }.awaitAll()
    }.flowOn(Dispatchers.IO)

    private suspend fun loadFootnoteBitmap(
        path: String, byteLimit: Int, owner: ReaderImageOwnership.Lease?,
    ): ImageBitmap? {
        val context = currentCoroutineContext()
        val resources = imageResources
        if (resources?.allowArchive == false) return null
        for (candidate in book.footnoteImageCandidates(path)) {
            context.ensureActive()
            if (resources != null && owner != null) {
                val result = loadOwnedFootnoteCandidate(candidate, byteLimit, resources, owner)
                when (result) {
                    ReaderImageResult.Unreadable -> continue
                    is ReaderImageResult.Settled -> return result.bitmap
                }
            } else {
                val result = worker.withLock {
                    context.ensureActive()
                    book.readFootnoteImageCandidate(candidate, byteLimit.toLong())
                }
                when (result) {
                    EpubExactEntryRead.Unreadable -> continue
                    EpubExactEntryRead.Rejected -> return null
                    is EpubExactEntryRead.Bytes -> {
                        context.ensureActive()
                        val bytes = result.value
                        return if (bytes.isNotEmpty() && bytes.size <= byteLimit) {
                            decodeImage(bytes)?.takeIf { it.width > 0 && it.height > 0 }
                        } else null
                    }
                }
            }
        }
        return null
    }

    private suspend fun loadOwnedFootnoteCandidate(
        candidate: String,
        byteLimit: Int,
        resources: ReaderImageResources,
        owner: ReaderImageOwnership.Lease,
    ): ReaderImageResult {
        val metadata = worker.withLock {
            currentCoroutineContext().ensureActive()
            book.footnoteImageMetadata(candidate)
        }
        return resources.footnoteCandidateImage(candidate, owner, metadata, byteLimit) { source ->
            // 回调由共享 Task 执行，不捕获某个 popup 的取消或页面代次。
            worker.withLock {
                currentCoroutineContext().ensureActive()
                when (val read = book.readFootnoteImageCandidate(source, byteLimit.toLong())) {
                    EpubExactEntryRead.Unreadable -> ReaderImageReadResult.Unreadable
                    EpubExactEntryRead.Rejected -> ReaderImageReadResult.Rejected
                    is EpubExactEntryRead.Bytes -> ReaderImageReadResult.Bytes(read.value)
                }
            }
        }
    }

    private fun isFootnoteRequestCurrent(
        page: ReaderPage,
        expectedChapterIndex: Int,
        expectedNavigationVersion: Int,
        ready: ChapterPages.Ready,
    ): Boolean {
        if (scope.coroutineContext[Job]?.isActive == false) return false
        if (navigationVersion != expectedNavigationVersion || expectedChapterIndex !in nearbyChapterIndices() ||
            (chapters[expectedChapterIndex] as? ChapterPages.Ready) !== ready) return false
        return if (readingLayoutMode == ReadingLayoutMode.ContinuousScroll) {
            ready.pages.any { it === page }
        } else chapterIndex == expectedChapterIndex && currentPage === page
    }

    private suspend fun ensureFootnoteRequestCurrent(
        page: ReaderPage,
        expectedChapterIndex: Int,
        expectedNavigationVersion: Int,
        ready: ChapterPages.Ready,
    ) {
        currentCoroutineContext().ensureActive()
        if (!isFootnoteRequestCurrent(page, expectedChapterIndex, expectedNavigationVersion, ready)) {
            throw CancellationException("脚注所属页面已改变")
        }
    }

    /** 全文轻扫只在读取归档时占用 worker，临时 DOM 不进入分页缓存，也不取得字体或图片资源。 */
    override suspend fun searchChapter(index: Int, query: String): List<ReaderSearchHit> = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        context.ensureActive()
        val (chapter, markup, title) = worker.withLock {
            context.ensureActive()
            val loaded = book.loadChapterWithCancellation(index) { context.ensureActive() }
            Triple(loaded,
                checkNotNull(book.readResource(loaded.path)) { "无法读取搜索章节" }.decodeEpubText(),
                book.chapters[index].title ?: "第 ${index + 1} 章")
        }
        ChapterSearchText(chapter, markup).find(query, index, title) { context.ensureActive() }
    }

    /** 点击时重新核验扫描串及全部真实来源；隐藏或不可映射命中拒绝导航，不借邻文回退。 */
    override suspend fun resolveSearchHit(hit: ReaderSearchHit): String? {
        val request = pagination
        return withContext(Dispatchers.IO) {
            val context = currentCoroutineContext()
            context.ensureActive()
            val (chapter, markup) = worker.withLock {
                context.ensureActive()
                if (hit.chapterIndex !in book.chapters.indices) return@withLock null
                val loaded = book.loadChapterWithCancellation(hit.chapterIndex) { context.ensureActive() }
                val text = book.readResource(loaded.path)?.decodeEpubText() ?: return@withLock null
                loaded to text
            } ?: return@withContext null
            val sources = ChapterSearchText(chapter, markup).verifiedSources(hit) ?: return@withContext null
            val viewport = request?.let { CssViewport(it.viewport, it.dark) }
            val (styled, coordinates) = prepareDisplayChapter(chapter, ChapterStyleOptions(request?.readerStyle, viewport)) {
                context.ensureActive()
            }
            val cfi = ChapterCfiIndex(chapter)
            val transparent = transparentTextPaths(styled.root)
            for (range in sources) {
                context.ensureActive()
                if (range.start.sourcePath in transparent) return@withContext null
                val start = cfi.pointAt(range.start.sourcePath, range.start.offset) ?: return@withContext null
                val end = cfi.pointAt(range.end.sourcePath, range.end.offset) ?: return@withContext null
                if (cfi.resolve(start) != range.start || cfi.resolve(end, preferPrevious = true) != range.end ||
                    coordinates.ratioForCfi(start) == null || coordinates.ratioForCfi(end) == null) return@withContext null
            }
            context.ensureActive()
            sources.first().start.let { cfi.pointAt(it.sourcePath, it.offset) }
        }
    }

    /** 只登记已验证命中；严格导航成功且代次未变时才从正式分页索引取得范围几何。 */
    override fun highlightSearchHit(hit: ReaderSearchHit, cfi: String) {
        if (hit.sources.isNullOrEmpty()) return
        val request = SearchHighlightRequest(hit, cfi, navigationVersion)
        if (navigation?.target == ReaderNavigationTarget.Cfi(cfi)) pendingSearchHighlight = request
        else if (navigationState == ReaderNavigationState.Idle && readingCfi == cfi) publishSearchHighlight(request)
    }

    override fun clearSearchHighlight() {
        pendingSearchHighlight = null
        activeSearchHighlight = null
        highlightTimer?.cancel()
        highlightTimer = null
        searchHighlightState = null
    }

    private fun publishSearchHighlight(request: SearchHighlightRequest, startTimer: Boolean = true) {
        if (startTimer) pendingSearchHighlight = null
        if (request.version != navigationVersion || request.hit.chapterIndex != chapterIndex || readingCfi != request.cfi) return
        val ready = chapters[chapterIndex] as? ChapterPages.Ready ?: return
        val pages = checkNotNull(request.hit.sources).flatMap(ready.index::boundsForRange)
            .groupBy { it.pageIndex }.map { (page, bounds) -> ChapterPageBounds(page, bounds.flatMap { it.rects }.distinct()) }
        if (pages.isEmpty()) return
        val highlight = ReaderSearchHighlight(chapterIndex, navigationVersion, pages)
        searchHighlightState = highlight
        if (!startTimer) return
        activeSearchHighlight = request
        highlightTimer?.cancel()
        highlightTimer = scope.launch {
            delay(3_000)
            if (activeSearchHighlight === request) {
                searchHighlightState = null
                activeSearchHighlight = null
            }
        }
    }

    /** 用当前分页的正式来源索引命中整页，包含重排内点、块图及零长度硬换行。 */
    fun isCfiOnCurrentPage(cfi: String): Boolean {
        if (currentPage == null) return false
        if (readingLayoutMode == ReadingLayoutMode.ContinuousScroll) {
            val viewport = stagedScroll ?: scrollRestore ?: return false
            val height = pagination?.viewport?.height?.toFloat() ?: return false
            return isCfiVisibleInScroll(cfi, viewport.chapterIndex, viewport.pageIndex, viewport.offset, height)
        }
        if (book.chapterIndexForCfi(cfi) != chapterIndex) return false
        val ready = chapters[chapterIndex] as? ChapterPages.Ready ?: return false
        return ready.index.containsCfi(pageIndex, cfi) || ready.pageForCfi(cfi) == pageIndex
    }

    /** 滚动视口中的 CFI 可见性按真实片段偏移判断，不把整页视为可见。 */
    fun isCfiVisibleInScroll(
        cfi: String, chapterIndex: Int, pageIndex: Int, offset: Float, viewportHeight: Float,
    ): Boolean {
        if (!offset.isFinite() || offset < 0f || !viewportHeight.isFinite() || viewportHeight <= 0f) return false
        val targetChapterIndex = book.chapterIndexForCfi(cfi) ?: return false
        if (chapterIndex !in nearbyChapterIndices() || targetChapterIndex !in nearbyChapterIndices()) return false
        val viewportReady = chapters[chapterIndex] as? ChapterPages.Ready ?: return false
        val viewportState = scrollState(chapterIndex, viewportReady)
        val viewportSegment = viewportState.layout.segmentAt(pageIndex) ?: return false
        if (offset > viewportSegment.extent) return false
        val targetReady = chapters[targetChapterIndex] as? ChapterPages.Ready ?: return false
        val targetState = scrollState(targetChapterIndex, targetReady)
        val target = targetState.index.positionForCfi(cfi, allowNearest = false) ?: return false
        val targetOffset = visibleChapterOffset(targetChapterIndex, target.pageIndex, target.offset) ?: return false
        val viewportTop = visibleChapterOffset(chapterIndex, viewportSegment.pageIndex, offset) ?: return false
        return targetOffset + target.extent > viewportTop && targetOffset < viewportTop + viewportHeight
    }

    /** 切换布局不重做分页；滚动侧先合并用户位置，再以稳定 CFI 建立新代次目标。 */
    fun setReadingLayoutMode(mode: ReadingLayoutMode) {
        if (readingLayoutMode == mode) return
        if (readingLayoutMode == ReadingLayoutMode.ContinuousScroll) flushScrollPosition()
        if (positionReady || anchorInitialized) pendingPageHint = null
        layoutMode = mode
        advanceNavigation()
        if (explicitChapter != null) {
            explicitChapter = null
            applyBudget()
            preloadNeighbors()
        }
        scrollRestore = null
        confirmedScroll = null
        scrollRestorePending = true
        val hasResumedPages = chapters.values.any { it is ChapterPages.Ready && it.firstPageIndex > 0 } ||
            tasks.hasPrefixJobs()
        if (mode == ReadingLayoutMode.ContinuousScroll && hasResumedPages) {
            resetChapters()
        } else {
            if (navigation == null) readingCfi?.let { setScrollRestoreForCfi(chapterIndex, it) }
            stagedScroll = scrollRestore
            if (positionReady) confirmPosition(notifyLegacy = false)
        }
    }

    /** 为列表边缘准备邻章，失败或预算拒绝时允许下次再次尝试。 */
    fun prepareScrollChapter(index: Int) {
        if (index !in nearbyChapterIndices()) return
        if (readingLayoutMode == ReadingLayoutMode.ContinuousScroll && index == chapterIndex) return
        prepareTarget(PageTarget(index, 0))
    }

    /** 暂存滚动首可见片段；不会触发每帧持久化回调。 */
    fun stageScrollPosition(chapterIndex: Int, pageIndex: Int, offset: Float, expectedNavigationVersion: Int) =
        stageScrollPosition(chapterIndex, pageIndex, offset, expectedNavigationVersion, null)

    /** 宿主持有的旧末页可能在增量分页后补回行距，连同导航代次一起校验片段身份。 */
    internal fun stageScrollPosition(
        chapterIndex: Int, pageIndex: Int, offset: Float, expectedNavigationVersion: Int, expected: ScrollPageSegment?,
    ) {
        if (readingLayoutMode != ReadingLayoutMode.ContinuousScroll || !positionReady || !isActive) return
        if (expectedNavigationVersion != navigationVersion || navigation != null) return
        if (chapterIndex !in nearbyChapterIndices()) return
        if (!offset.isFinite() || offset < 0f) return
        val ready = chapters[chapterIndex] as? ChapterPages.Ready ?: return
        if (chapterIndex < this.chapterIndex && !ready.complete) return
        val state = scrollState(chapterIndex, ready)
        val segment = state.layout.segmentAt(pageIndex) ?: return
        if (offset > segment.extent || expected != null && expected !== segment) return
        val viewport = ReaderScrollViewport(chapterIndex, pageIndex, offset, navigationVersion)
        stagedScroll = viewport
        scrollRestore = null
        scrollRestorePending = false
        val cfi = state.index.cfiAt(pageIndex, offset) ?: return
        stageScrollAnchor(viewport, cfi, ready)
    }

    private fun stageScrollAnchor(viewport: ReaderScrollViewport, cfi: String, ready: ChapterPages.Ready) {
        val (chapterIndex, pageIndex) = viewport
        val changedChapter = this.chapterIndex != chapterIndex
        if (changedChapter || this.pageIndex != pageIndex) links.dismissFootnote()
        val changedCfi = anchorCfi != cfi
        val previousPosition = positions.currentPosition
        if (changedChapter) readingDirection = chapterIndex.compareTo(this.chapterIndex)
        this.chapterIndex = chapterIndex
        this.pageIndex = pageIndex
        anchorCfi = cfi
        pendingCfi = null
        pendingPageHint = null
        anchorInitialized = true
        positionReady = true
        confirmedScroll = viewport
        // 同一行滚动只更新像素偏移，避免反复解析相同原文位置。
        if (changedChapter || changedCfi) updateProgress(ready)
        capturePosition()
        if (positions.currentPosition != previousPosition) scrollPositionDirty = true
        if (changedCfi) {
            scrollPositionDirty = true
            pendingScrollNotification = cfi
        }
        if (changedChapter) {
            retainNearbyChapters(retrySkipped = true)
            events.publishPages()
        }
    }

    /** 程序化恢复完成后只确认列表的实际视口；不以被钳制的位置重选原文锚点。 */
    fun acknowledgeScrollRestore(actual: ReaderScrollViewport, expected: ReaderScrollViewport): Boolean {
        if (readingLayoutMode != ReadingLayoutMode.ContinuousScroll || !positionReady || navigation != null ||
            scope.coroutineContext[Job]?.isActive == false ||
            expected.navigationVersion != navigationVersion || scrollRestore !== expected ||
            actual.navigationVersion != navigationVersion || actual.offset < 0f || !actual.offset.isFinite() ||
            actual.chapterIndex !in nearbyChapterIndices()
        ) return false
        val ready = chapters[actual.chapterIndex] as? ChapterPages.Ready ?: return false
        val segment = scrollState(actual.chapterIndex, ready).layout.segmentAt(actual.pageIndex) ?: return false
        if (actual.offset > segment.extent) return false
        stagedScroll = actual
        scrollRestore = null
        scrollRestorePending = false
        return true
    }

    /** 保存前同步读取实际列表，补齐尚未进入帧合并窗口的最后一次位移。 */
    fun registerViewportSnapshotProvider(provider: () -> ReaderScrollViewport?) {
        viewportSnapshotProvider = provider
    }

    /** 旧纸面卸载只能解除自己的回调，不能删除接替它的新宿主。 */
    fun unregisterViewportSnapshotProvider(provider: () -> ReaderScrollViewport?) {
        if (viewportSnapshotProvider === provider) viewportSnapshotProvider = null
    }

    /** 先同步取得最后视口，再将当前滚动位置一次性通知宿主。 */
    fun flushScrollPosition() {
        val latest = try {
            viewportSnapshotProvider?.invoke()
        } catch (_: Exception) {
            // 视图已解绑或暂时无法采样时保留最后确认快照，继续原保存链。
            null
        }
        latest?.let { stageScrollPosition(it.chapterIndex, it.pageIndex, it.offset, it.navigationVersion) }
        if (!scrollPositionDirty) return
        val cfi = pendingScrollNotification
        scrollPositionDirty = false
        pendingScrollNotification = null
        cfi?.let(onPositionChanged)
        confirmPosition(notifyLegacy = false)
    }

    /** 仅计已准入页面及字体来源；不包含准备中、等待释放和平台缓存的瞬时峰值。 */
    internal val cacheUsage: ChapterCacheUsage get() = chapterCache.cacheUsage

    /** 统一快照：阅读页、章节解析、样式/坐标和受管图片编码字节；图片位图另列避免重复计页内图。 */
    internal val memoryUsage: SessionMemoryUsage get() = chapterCache.memoryUsage()

    private fun readyEstimates(): Map<Int, ChapterPayloadEstimate> = chapterCache.readyEstimates()

    internal val imageOwnershipUsage: ReaderImageOwnershipUsage? get() = imageResources?.imageUsage
    internal val contentCacheStats: ContentCacheStats get() = contentCache.stats
    internal val paragraphCacheStats: ParagraphLayoutCacheStats get() = paragraphCache.stats
    internal val verifiedPageBreaks: Int
        get() = (chapters[chapterIndex] as? ChapterPages.Ready)?.verifiedPageBreaks ?: 0
    internal val replayedPageCount: Int
        get() = (chapters[chapterIndex] as? ChapterPages.Ready)?.index?.replayedPageCount ?: 0
    internal val resumedPageStart: Int?
        get() = (chapters[chapterIndex] as? ChapterPages.Ready)?.takeIf { it.complete && it.firstPageIndex > 0 }?.firstPageIndex

    /** 由正式Canvas的remember持有；新的保护先取得，旧值遗忘或组合废弃时归还。 */
    fun retainPresentedPages(pages: List<ReaderPage>): ReaderImageOwnership.Lease? =
        if (pages.isEmpty()) null else imageResources?.imageLease(ReaderImageOwnerKind.Presenting)?.also {
            val window = if (readingLayoutMode == ReadingLayoutMode.Paged) chapterCache.turnWindow else null
            it.retain(pages, pagination?.devicePixelRatio ?: 1f, window)
        }

    // 自建界面不一定有 Compose 帧时钟。分页交付或导航失效时直接唤醒调用者。
    private val publications: Flow<Int> get() = events.publications
    internal val pagePublications: Flow<Int> get() = events.publications
    private val textMeasurer by lazy { TextMeasurer(this.fontResolver, Density(1f), LayoutDirection.Ltr) }

    private fun advanceNavigation() {
        resetIdleRetry()
        chapterCache.turnWindow = Any()
        chapterCache.published.clearWindow()
        events.advanceNavigation()
    }

    /** 按正文区域的 CSS 像素尺寸排版并等待当前页。重排时保留原文锚点。 */
    suspend fun layout(
        width: Int, height: Int, style: CssReaderStyle? = null, devicePixelRatio: Float = 1f,
    ): ReaderPage = layoutPaper(IntSize(width, height), style, devicePixelRatio, null, dark = false)

    internal suspend fun layoutPaper(
        viewport: IntSize, style: CssReaderStyle?, devicePixelRatio: Float, paper: Rect?, dark: Boolean,
    ): ReaderPage {
        check(isActive) { "阅读会话已关闭" }
        require(viewport.width > 0 && viewport.height > 0) { "正文区域必须为正尺寸" }
        if (navigationState is ReaderNavigationState.Failed) cancelNavigation()
        setEpubContentSize(viewport, textMeasurer, style, devicePixelRatio, paper, dark)
        return awaitPage()
    }

    /** 等待排版或导航完成。导航失败时不把上一页当成新结果。 */
    suspend fun awaitPage(): ReaderPage {
        check(isActive && pagination != null) { "请先在活动会话中设置正文尺寸" }
        val version = navigationVersion
        publications.first {
            version != navigationVersion || navigationState !is ReaderNavigationState.Loading &&
                (currentPage != null || !currentChapterPending)
        }
        if (version != navigationVersion) throw CancellationException("排版或导航已被替换")
        check(navigationState !is ReaderNavigationState.Failed) { "阅读位置无法解析" }
        return checkNotNull(currentPage) { "当前章节未能交付页面" }
    }

    /** 自建界面无动画翻页。按顺序调用，抵达书首或书尾返回 false。 */
    suspend fun turnPage(forward: Boolean): Boolean = turnPageWithPreview(forward, null)

    internal suspend fun turnPageWithPreview(forward: Boolean, preview: (suspend (ReaderPage) -> Boolean)?): Boolean {
        // 跳转错误只属于上一次请求。新翻页仍从已经提交的原页开始，不打断加载中的导航。
        if (isActive && currentPage != null && navigationState is ReaderNavigationState.Failed) cancelNavigation()
        val origin = awaitPage()
        val originChapter = chapterIndex
        val originPage = pageIndex
        val version = navigationVersion
        val direction = if (forward) 1 else -1
        fun stillOnOrigin() = currentPage === origin ||
            currentPage != null && chapterIndex == originChapter && pageIndex == originPage
        if (forward) publications.first {
            version != navigationVersion || adjacent(direction) != null || !currentChapterPending
        }
        if (version != navigationVersion || !stillOnOrigin()) throw CancellationException("翻页起点已改变")
        val target = adjacent(direction) ?: return false
        prepareTarget(target)
        try {
            publications.first { version != navigationVersion || pageAt(target) != null || failed(target) }
            if (version != navigationVersion || !stillOnOrigin()) throw CancellationException("翻页起点已改变")
            val page = checkNotNull(pageAt(target)) { "目标章节读取失败" }
            if (preview != null) {
                val lease = retainPresentedPages(listOf(origin, page))
                val accepted = try { preview(page) } finally { lease?.close() }
                currentCoroutineContext().ensureActive()
                if (!isActive || version != navigationVersion || !stillOnOrigin() || adjacent(direction) != target) {
                    throw CancellationException("预览期间阅读位置已改变")
                }
                if (!accepted) return false
            }
            commit(target)
            return true
        } finally {
            if (isActive && version == navigationVersion && explicitChapter == target.chapterIndex && stillOnOrigin()) {
                prepareTarget(PageTarget(originChapter, originPage))
            }
        }
    }

    /** 已扣边距的实测正文沿用冻结来源的80/120下限；非正尺寸仍暂停分页。 */
    fun setEpubContentSize(
        contentSize: IntSize, measurer: TextMeasurer, readerStyle: CssReaderStyle? = null, devicePixelRatio: Float = 1f,
    ) = setEpubContentSize(contentSize, measurer, readerStyle, devicePixelRatio, null)

    /** 纸面四边以正文左上角为原点，供出血图测量；普通正文仍按 contentSize 分页。 */
    fun setEpubContentSize(
        contentSize: IntSize, measurer: TextMeasurer, readerStyle: CssReaderStyle?, devicePixelRatio: Float, paper: Rect?,
    ) = setEpubContentSize(contentSize, measurer, readerStyle, devicePixelRatio, paper, dark = false)

    /** 配色条件会改变作者样式和分页。原有无主题入口保持浅色。 */
    fun setEpubContentSize(
        contentSize: IntSize, measurer: TextMeasurer, readerStyle: CssReaderStyle?, devicePixelRatio: Float,
        paper: Rect?, dark: Boolean,
    ) {
        val viewport = if (contentSize.width > 0 && contentSize.height > 0)
            IntSize(contentSize.width.coerceAtLeast(80), contentSize.height.coerceAtLeast(120)) else contentSize
        setPagination(viewport, measurer, readerStyle, devicePixelRatio,
            ChapterLayoutContract.FrozenPublication, paper, dark)
    }

    fun setViewport(
        viewport: IntSize, measurer: TextMeasurer, readerStyle: CssReaderStyle? = null, devicePixelRatio: Float = 1f,
    ) = setPagination(viewport, measurer, readerStyle, devicePixelRatio,
        ChapterLayoutContract.RawViewport)

    private fun setPagination(
        viewport: IntSize, measurer: TextMeasurer, readerStyle: CssReaderStyle?, devicePixelRatio: Float,
        layoutContract: ChapterLayoutContract, paper: Rect? = null, dark: Boolean = false,
    ) {
        require(devicePixelRatio.isFinite() && devicePixelRatio > 0f)
        val request = if (viewport.width > 0 && viewport.height > 0)
            Pagination(viewport, measurer, readerStyle, devicePixelRatio, layoutContract, paper, dark) else null
        if (pagination == request) return
        if (readingLayoutMode == ReadingLayoutMode.ContinuousScroll) flushScrollPosition()
        // 首次取得实测尺寸仍可使用磁盘提示；同会话发生实变则按稳定 CFI 重排。
        if (pagination != null || anchorInitialized) pendingPageHint = null
        clearSearchHighlight()
        pagination = request
        advanceNavigation()
        scrollRestore = null
        resetChapters()
    }

    /** 恢复任意章节的原文位置；坏包路径回书首，坏正文端点回目标章首，成功后才通知持久化。 */
    fun restoreCfi(cfi: String) {
        if (readingLayoutMode == ReadingLayoutMode.ContinuousScroll) flushScrollPosition()
        clearSearchHighlight()
        navigation = null
        navigationState = ReaderNavigationState.Idle
        advanceNavigation()
        scrollRestore = null
        chapterIndex = book.chapterIndexForCfi(cfi) ?: 0
        readingDirection = 1
        pageIndex = 0
        pendingCfi = cfi
        pendingPageHint = null
        anchorInitialized = false
        resetChapters()
    }

    private fun resetChapters() {
        tasks.cancelAll()
        chapterCache.clearChapters()
        scrollLayouts.clear()
        scrollRestore = null
        confirmedScroll = null
        scrollRestorePending = true
        stagedScroll = null
        positionReady = false
        explicitChapter = null
        prepareChapter(chapterIndex)
        navigation?.let { prepareChapter(it.chapterIndex) }
    }

    /** 菜单导航以目标章 Ready 为提交点；失败、取消和过期结果不改变旧稳定页或 CFI。 */
    fun navigate(target: ReaderNavigationTarget) {
        if (readingLayoutMode == ReadingLayoutMode.ContinuousScroll) flushScrollPosition()
        clearSearchHighlight()
        pendingPageHint = null
        advanceNavigation()
        confirmedScroll = confirmedScroll?.copy(navigationVersion = navigationVersion)
        scrollRestore = null
        scrollRestorePending = true
        stagedScroll = null
        val request = navigationRequest(target)
        navigation = request
        explicitChapter = null
        navigationState = if (request == null) ReaderNavigationState.Failed(target) else ReaderNavigationState.Loading(target)
        retainNearbyChapters()
        if (request == null) {
            if (readingLayoutMode == ReadingLayoutMode.ContinuousScroll) readingCfi?.let {
                setScrollRestoreForCfi(chapterIndex, it)
            }
            return
        }
        prepareNavigation(request)
    }

    private fun prepareNavigation(request: NavigationRequest) {
        val state = chapters[request.chapterIndex]
        if (state !is ChapterPages.Ready || !state.complete) yieldPrefetchTo(request.chapterIndex)
        if (state is ChapterPages.Ready && !state.failed && state.firstPageIndex == 0) {
            finishNavigation(request.chapterIndex, state)
        } else if (state is ChapterPages.Ready && !state.failed && state.firstPageIndex > 0) {
            startPrefixBackfill(request.chapterIndex)
        } else {
            if (state.hasFailed() || state is ChapterPages.BudgetSkipped) {
                tasks.cancelChapter(request.chapterIndex)
                chapterCache.removeChapter(request.chapterIndex)
                scrollLayouts.remove(request.chapterIndex)
            }
            prepareChapter(request.chapterIndex)
        }
    }

    fun jumpToChapter(index: Int) = navigate(ReaderNavigationTarget.Chapter(index))
    fun jumpToTocEntry(entry: EpubTocEntry) { entry.target?.let { navigate(ReaderNavigationTarget.Document(it)) } }
    fun seekToReadingPercent(percent: Double) = navigate(ReaderNavigationTarget.Progress(percent))

    fun cancelNavigation() {
        if (navigation == null && navigationState == ReaderNavigationState.Idle) return
        clearSearchHighlight()
        pendingPageHint = null
        navigation = null
        navigationState = ReaderNavigationState.Idle
        advanceNavigation()
        scrollRestore = null
        confirmedScroll = confirmedScroll?.copy(navigationVersion = navigationVersion)
        retainNearbyChapters()
        if (readingLayoutMode == ReadingLayoutMode.ContinuousScroll) readingCfi?.let {
            setScrollRestoreForCfi(chapterIndex, it)
        }
    }

    private fun navigationRequest(target: ReaderNavigationTarget): NavigationRequest? {
        val ratio = (target as? ReaderNavigationTarget.Progress)?.let { book.progressIndex.locate(it.percent) }
        val index = when (target) {
            is ReaderNavigationTarget.Chapter -> target.chapterIndex
            is ReaderNavigationTarget.Cfi -> book.chapterIndexForCfi(target.cfi)
            is ReaderNavigationTarget.Document -> target.target.chapterIndex.takeIf {
                book.chapters.getOrNull(it)?.path == target.target.path
            }
            is ReaderNavigationTarget.Progress -> ratio?.chapterIndex
        } ?: return null
        return NavigationRequest(target, index, ratio?.chapterRatio).takeIf { index in book.chapters.indices }
    }

    fun adjacent(direction: Int): PageTarget? {
        if (direction == 0 || currentPage == null) return null
        val ready = chapters[chapterIndex] as? ChapterPages.Ready ?: return null
        val index = pageIndex + direction
        if (ready.containsPage(index)) return PageTarget(chapterIndex, index)
        if (index >= 0 && ready.firstPageIndex > 0 && index < ready.firstPageIndex) return PageTarget(chapterIndex, index)
        if (direction > 0 && !ready.complete) return null
        val chapter = chapterIndex + direction
        if (chapter !in book.chapters.indices) return null
        return PageTarget(chapter, if (direction > 0) 0 else null)
    }

    fun pageAt(target: PageTarget): ReaderPage? {
        val ready = chapters[target.chapterIndex] as? ChapterPages.Ready ?: return null
        if (target.pageIndex == null && !ready.complete) return null
        val requested = target.pageIndex ?: ready.lastPageIndex
        return ready.localPage(requested)
    }

    fun failed(target: PageTarget): Boolean = chapters[target.chapterIndex].hasFailed() && pageAt(target) == null

    /** 传入已提交的当前页可撤销跨章保护，恢复普通预排和预算淘汰。 */
    fun prepareTarget(target: PageTarget) {
        if (navigation != null) return
        if (target.chapterIndex !in (chapterIndex - 1)..(chapterIndex + 1)) return
        if (target.chapterIndex !in book.chapters.indices) return
        val ready = chapters[target.chapterIndex] as? ChapterPages.Ready
        if (ready != null && target.pageIndex != null && target.pageIndex in 0 until ready.firstPageIndex) {
            startPrefixBackfill(target.chapterIndex)
            return
        }
        val requested = target.chapterIndex.takeUnless { it == chapterIndex }
        val retry = failed(target) || chapters[target.chapterIndex] is ChapterPages.BudgetSkipped
        if (!retry && explicitChapter == requested && target.chapterIndex in chapters) return
        explicitChapter = requested
        if (requested != null && pageAt(target) == null) yieldPrefetchTo(requested)
        if (retry) {
            tasks.cancelChapter(target.chapterIndex)
            chapterCache.removeChapter(target.chapterIndex)
            scrollLayouts.remove(target.chapterIndex)
        }
        applyBudget()
        prepareChapter(target.chapterIndex)
        if (requested == null) preloadNeighbors()
    }

    /** 未交付的反向任务可取消。已有稳定页的排版通过调度器让出执行权，保留已做的工作。 */
    private fun yieldPrefetchTo(target: Int) {
        if (readingLayoutMode != ReadingLayoutMode.Paged) return
        for (index in nearbyChapterIndices()) {
            if (index == chapterIndex || index == target) continue
            if (chapters[index] == ChapterPages.Loading) {
                tasks.cancelChapter(index)
                chapterCache.removeChapter(index)
                scrollLayouts.remove(index)
            }
        }
    }

    fun commit(target: PageTarget) {
        if (navigation != null) return
        val ready = chapters[target.chapterIndex] as? ChapterPages.Ready ?: return
        if (target.pageIndex == null && !ready.complete) return
        val nextPage = target.pageIndex ?: ready.lastPageIndex
        if (!ready.containsPage(nextPage)) return
        links.dismissFootnote()
        clearSearchHighlight()
        val changedChapter = chapterIndex != target.chapterIndex
        val direction = if (changedChapter) target.chapterIndex.compareTo(chapterIndex) else nextPage.compareTo(pageIndex)
        if (direction != 0) readingDirection = direction
        chapterIndex = target.chapterIndex
        pageIndex = nextPage
        confirmedScroll = null
        anchorCfi = ready.index.cfiForPage(pageIndex)
        pendingCfi = null
        pendingPageHint = null
        anchorInitialized = true
        positionReady = true
        updateProgress(ready)
        if (changedChapter) {
            resetIdleRetry()
            retainNearbyChapters(retrySkipped = true)
        } else if (direction != 0 && ready.complete) prioritizeEdge(ready.lastPageIndex, direction)
        if (readingLayoutMode == ReadingLayoutMode.ContinuousScroll) anchorCfi?.let {
            setScrollRestoreForCfi(chapterIndex, it)
        }
        confirmPosition(notifyLegacy = true)
    }

    /** 只抢占尚未完成的反向预排。向前要首页，向后要整章排完的末页。 */
    private fun prioritizeEdge(last: Int, direction: Int) {
        if (readingLayoutMode != ReadingLayoutMode.Paged || explicitChapter != null) return
        val remaining = if (direction > 0) last - pageIndex else pageIndex
        if (remaining >= TurnReservePages) return
        val next = chapterIndex + direction
        if (next !in book.chapters.indices) return
        val state = chapters[next]
        if (state is ChapterPages.Ready && (direction > 0 || state.complete || state.failed)) return
        if (state == ChapterPages.Failed) return
        if (state is ChapterPages.BudgetSkipped && !chapterCache.retryIfBudgetRecovered(next)) return
        if (remaining <= 1) yieldPrefetchTo(next)
        prepareChapter(next)
    }

    private fun scrollState(index: Int, ready: ChapterPages.Ready): ScrollChapterState {
        val state = scrollLayouts.getOrPut(index) { ScrollChapterState(ready) }
        if (state.layout.pageCount < ready.pages.size) {
            state.index.updateFrom(state.layout.appendPublished(ready.pages))
        }
        return state
    }

    private fun visibleChapterOffset(chapter: Int, page: Int, offset: Float): Float? {
        var result = 0f
        for (index in nearbyChapterIndices()) {
            val ready = chapters[index] as? ChapterPages.Ready ?: continue
            val layout = scrollState(index, ready).layout
            if (index == chapter) {
                if (layout.segmentAt(page) == null) return null
                return result + layout.offsetOfPage(page) + offset
            }
            if (index < chapter) result += layout.extent
        }
        return null
    }

    private fun setScrollRestoreForCfi(index: Int, cfi: String) {
        if (readingLayoutMode != ReadingLayoutMode.ContinuousScroll || !positionReady || navigation != null) return
        val ready = chapters[index] as? ChapterPages.Ready ?: return
        if (ready.pageForCfi(cfi) == null) return
        val state = scrollState(index, ready)
        val retained = confirmedScroll?.takeIf { viewport ->
            viewport.chapterIndex == index && viewport.navigationVersion == navigationVersion &&
                ready.index.containsCfi(viewport.pageIndex, cfi) &&
                state.layout.segmentAt(viewport.pageIndex)?.let { viewport.offset <= it.extent } == true
        }
        val position = if (retained != null) retained else {
            val target = state.index.positionForCfi(cfi) ?: return
            ReaderScrollViewport(index, target.pageIndex, target.offset, navigationVersion)
        }
        scrollRestore = position
        confirmedScroll = position
        stagedScroll = scrollRestore
        scrollRestorePending = false
    }

    private fun nearbyChapterIndices(): IntRange = (chapterIndex - 1).coerceAtLeast(0)..
        (chapterIndex + 1).coerceAtMost(book.chapters.lastIndex)

    private fun prepareChapter(index: Int) {
        val request = pagination ?: return
        if (index !in book.chapters.indices || index in chapters) return
        if (index !in fixedChapters() && !chapterCache.admitPrefetch(index)) {
            retryAfterIdle()
            return
        }
        chapterCache.putChapter(index, ChapterPages.Loading)
        val job = scope.launch {
            var lease: BookFonts.ChapterLease? = null
            var imageLease = imageResources?.imageLease(ReaderImageOwnerKind.Chapter)
            val owner = coroutineContext[Job]
            try {
                try {
                    var allowResume = true
                    while (true) {
                        try {
                            deliverChapter(index, request, imageLease, allowResume = allowResume) { lease = it }
                            break
                        } catch (rejected: ChapterResumeRejected) {
                            ensureActive()
                            if (!allowResume) throw rejected
                            val failed = lease
                            lease = null
                            tasks.closeFontLease(worker, failed)
                            imageLease?.close()
                            imageLease = imageResources?.imageLease(ReaderImageOwnerKind.Chapter)
                            allowResume = false
                            ensureActive()
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    ensureActive()
                    if (pagination === request && tasks.isChapterOwner(index, owner)) {
                        val previous = chapters[index] as? ChapterPages.Ready
                        // 仅首次打开且没有指定位置时跳过损坏的前置章节，导航失败仍保留原页。
                        if (error is ChapterReadFailure && index == chapterIndex && previous == null && !positionReady &&
                            navigation == null && pendingCfi == null && anchorCfi == null && index < book.chapters.lastIndex) {
                            chapterIndex = index + 1
                            prepareChapter(chapterIndex)
                        }
                        acceptPages(index, previous?.copy(failed = true, layoutFingerprint = null) ?: ChapterPages.Failed)
                    }
                }
                ensureActive()
                // 页面引用的字体属于这个任务；淘汰、重排和关书统一经 finally 释放。
                if (pagination === request && tasks.isChapterOwner(index, owner) && chapters[index] is ChapterPages.Ready) {
                    awaitCancellation()
                }
            } finally {
                tasks.removeChapter(index, coroutineContext[Job])
                try { tasks.closeFontLease(worker, lease) } finally { imageLease?.close() }
            }
        }
        tasks.registerChapter(index, job)
    }

    /** 回翻到恢复页前缀时在后台补齐整章；旧片段保持显示直到完整结果交接。 */
    private fun startPrefixBackfill(index: Int) {
        val request = pagination ?: return
        val ready = chapters[index] as? ChapterPages.Ready ?: return
        if (ready.firstPageIndex <= 0 || tasks.isPrefixActive(index)) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var lease: BookFonts.ChapterLease? = null
            val imageLease = imageResources?.imageLease(ReaderImageOwnerKind.Chapter)
            val owner = checkNotNull(coroutineContext[Job])
            try {
                var delivered = false
                try {
                    deliverChapter(index, request, imageLease, allowResume = false, replaceExisting = true) { lease = it }
                    delivered = true
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    ensureActive()
                    if (pagination === request && tasks.isPrefixOwner(index, owner)) {
                        val previous = chapters[index] as? ChapterPages.Ready
                        if (previous != null && previous.firstPageIndex > 0) {
                            acceptPages(index, previous.copy(failed = true, layoutFingerprint = null))
                        }
                    }
                }
                if (!delivered) return@launch
                ensureActive()
                if (pagination === request && tasks.isPrefixOwner(index, owner) && chapters[index] is ChapterPages.Ready) {
                    val previous = tasks.promotePrefix(index, owner)
                    previous?.cancel()
                    awaitCancellation()
                }
            } finally {
                tasks.removePrefix(index, coroutineContext[Job])
                tasks.removeChapter(index, coroutineContext[Job])
                try { tasks.closeFontLease(worker, lease) } finally { imageLease?.close() }
            }
        }
        tasks.registerPrefix(index, job)
        job.start()
    }

    private suspend fun deliverChapter(
        index: Int, request: Pagination, images: ReaderImageOwnership.Lease?,
        allowResume: Boolean = true, replaceExisting: Boolean = false,
        acquired: (BookFonts.ChapterLease) -> Unit,
    ) {
        val context = currentCoroutineContext()
        val lookup = paginationCache?.let { cache ->
            withContext(Dispatchers.IO) {
                cache.lookup(index, book.chapters[index].path, layoutFingerprint(request, ""))
            }
        }
        val hints = lookup?.cached?.let { PaginationHints(priorityPage(index, it), it) }
        val resumeEligible = allowResume && !replaceExisting && readingLayoutMode == ReadingLayoutMode.Paged &&
            navigation == null && !anchorInitialized && pendingCfi != null && lookup?.cached != null
        val resumeCfi = if (resumeEligible) pendingCfi else null
        val resumePoint = if (resumeEligible) {
            hints?.priorityPage?.takeIf { it > 0 }?.let { target -> lookup.cached.resumePointAt(target) }
        } else null
        val resume = resumePoint?.let { ChapterResumeRequest(it.pageIndex, it.path, it.sourceOffset) }
        val deferPublish = resumePoint != null || replaceExisting
        val delivered = mutableListOf<ReaderPage>()
        var finalBatch: ChapterPageBatch? = null
        paginate(index, request, hints.takeIf { resumePoint == null }, acquired, resume) { batch ->
            context.ensureActive()
            if (pagination !== request || !tasks.owns(index, context[Job])) throw CancellationException("分页代次已失效")
            val fingerprint = if (batch.complete && (contentRevision != null || lookup != null)) {
                layoutFingerprint(request, batch.fontDependency)
            } else null
            val layout = if (lookup != null) fingerprint?.decodeHex() else null
            val cached = lookup?.cached?.takeIf { layout == null || it.layout == layout }
            if (resumePoint != null) {
                val resumeCache = checkNotNull(lookup?.cached)
                if (!batch.content.index.replay(batch.pages, resumeCache::checkpoint) { context.ensureActive() } ||
                    batch.complete && layout != resumeCache.layout
                ) throw ChapterResumeRejected()
            } else if (cached == null || !batch.content.index.replay(batch.pages, cached::checkpoint) { context.ensureActive() }) {
                batch.content.index.append(batch.pages) { context.ensureActive() }
            }
            delivered.addAll(batch.pages)
            images?.retain(batch.pages)
            if (!deferPublish) {
                val replayed = batch.content.index.replayedPageCount
                val estimate = if (replayed == 0) batch.estimate else batch.estimate.copy(bytes = batch.estimate.bytes + replayed * 64L)
                val result = ChapterPages.Ready(delivered, batch.content.chapter, batch.content.index, batch.content.coordinates,
                    batch.content.tocIndex, estimate, batch.complete, fingerprint,
                    verifiedPageBreaks = if (batch.complete) batch.content.pageBreaks?.accepted ?: 0 else 0)
                acceptPages(index, result)
                if (lookup != null && layout != null) {
                    // 先发布，已确认的末批写入在关书时收拢；不持有资源锁或访问已关闭的字体。
                    withContext(NonCancellable + Dispatchers.IO) {
                        lookup.remember(layout, delivered, result.index, batch.content.resumePoints)
                    }
                }
            } else if (batch.complete) {
                finalBatch = batch
            }
        }
        if (deferPublish) {
            val batch = checkNotNull(finalBatch)
            val fingerprint = if (contentRevision != null || lookup != null) {
                layoutFingerprint(request, batch.fontDependency)
            } else null
            val layout = if (lookup != null) fingerprint?.decodeHex() else null
            if (resumePoint != null) {
                val resumeCache = lookup?.cached ?: throw ChapterResumeRejected()
                val expectedCfi = resumeCfi ?: throw ChapterResumeRejected()
                if (readingLayoutMode != ReadingLayoutMode.Paged || navigation != null || anchorInitialized ||
                    pendingCfi != expectedCfi || layout == null || resumeCache.layout != layout ||
                    resumePoint.pageIndex + delivered.size != resumeCache.count
                ) throw ChapterResumeRejected()
                val targetPage = batch.content.index.pageForCfi(expectedCfi)
                if (targetPage == null || targetPage !in resumePoint.pageIndex until resumePoint.pageIndex + delivered.size) {
                    throw ChapterResumeRejected()
                }
            }
            val replayed = batch.content.index.replayedPageCount
            val estimate = if (replayed == 0) batch.estimate else batch.estimate.copy(bytes = batch.estimate.bytes + replayed * 64L)
            val result = ChapterPages.Ready(delivered, batch.content.chapter, batch.content.index, batch.content.coordinates,
                batch.content.tocIndex, estimate, true, fingerprint,
                verifiedPageBreaks = if (resumePoint != null) delivered.size else batch.content.pageBreaks?.accepted ?: 0,
                firstPageIndex = resumePoint?.pageIndex ?: 0,
                totalPages = if (resumePoint != null) resumePoint.pageIndex + delivered.size else null)
            acceptPages(index, result)
            if (lookup != null && layout != null && resumePoint == null) {
                withContext(NonCancellable + Dispatchers.IO) {
                    lookup.remember(layout, delivered, result.index, batch.content.resumePoints)
                }
            }
        }
    }

    private suspend fun priorityPage(index: Int, cached: CachedPageBoundaries): Int? {
        val target = navigation?.takeIf { it.chapterIndex == index }
        val cfi = (target?.target as? ReaderNavigationTarget.Cfi)?.cfi
            ?: if (index == chapterIndex) anchorCfi ?: pendingCfi else null
        if (cfi == null && target?.ratio == null) return null
        val hint = pendingPageHint?.pageIndex
        return withContext(Dispatchers.IO) { cached.target(cfi, hint, target?.ratio) }
    }

    private fun acceptPages(index: Int, result: ChapterPages) {
        val firstBatch = chapters[index] == ChapterPages.Loading
        val notifyPosition = publish(index, result)
        if (chapterCache.mayExceedBudget()) {
            applyBudget()
            chapterCache.trimAuxiliaryCaches()
        }
        if (navigation?.chapterIndex == index) finishNavigation(index, result)
        if (scrollRestorePending && index == chapterIndex && navigation == null) {
            anchorCfi?.let { setScrollRestoreForCfi(index, it) }
        }
        if (index == chapterIndex && result is ChapterPages.Ready) {
            activeSearchHighlight?.let { publishSearchHighlight(it, startTimer = false) }
        }
        if (firstBatch) preloadNeighbors()
        if (index == chapterIndex && result is ChapterPages.Ready && positionReady && navigation == null) {
            confirmPosition(notifyLegacy = notifyPosition)
        }
        events.publishPages()
    }

    private fun publish(index: Int, result: ChapterPages): Boolean {
        var notifyPosition = false
        // 同一分页任务的稳定页只追加，滚动窗口下次读取时再同步。
        if (result !is ChapterPages.Ready || (chapters[index] as? ChapterPages.Ready)?.index !== result.index) {
            scrollLayouts.remove(index)
        }
        if (index == chapterIndex && result is ChapterPages.Ready && navigation?.chapterIndex != index) {
            val candidate = if (anchorInitialized) anchorCfi else pendingCfi
            val savedHint = pendingPageHint
            val waitingForLayout = !result.complete &&
                (savedHint?.layoutFingerprint != null || savedHint?.scrollOffset != null)
            val hint = savedHint?.takeIf { it.layoutFingerprint == null || it.layoutFingerprint == result.layoutFingerprint }
            val waitingForHint = waitingForLayout ||
                hint != null && !result.containsPage(hint.pageIndex) && !result.complete
            val restoredPage = when {
                candidate == null || waitingForHint -> null
                positionReady && result.index.containsCfi(pageIndex, candidate) -> pageIndex
                hint != null && result.index.containsCfi(hint.pageIndex, candidate) -> hint.pageIndex
                else -> result.pageForCfi(candidate)
            }
            // 未发布后文不能吸附邻文，也不能清除初始/重排待恢复锚点。
            val firstSource = candidate == null && result.index.cfiForPage(result.firstPageIndex) != null
            if ((positionReady && candidate == null || firstSource || restoredPage != null || result.complete) && result.pages.isNotEmpty()) {
                pageIndex = restoredPage ?: if (positionReady) pageIndex else result.firstPageIndex
                positionReady = true
                // 重排始终沿用上次确认的原文锚点，不能改用新页首而逐次向前漂移。
                if (!anchorInitialized) {
                    anchorCfi = candidate?.takeIf { restoredPage != null } ?: result.index.cfiForPage(pageIndex)
                    if (readingLayoutMode == ReadingLayoutMode.ContinuousScroll && result.complete &&
                        hint?.layoutFingerprint != null && hint.scrollOffset != null && restoredPage == hint.pageIndex
                    ) confirmedScroll = ReaderScrollViewport(index, hint.pageIndex, hint.scrollOffset, navigationVersion)
                    pendingCfi = null
                    pendingPageHint = null
                    anchorInitialized = true
                    notifyPosition = true
                }
                updateProgress(result)
            }
        }
        chapterCache.putChapter(index, result)
        return notifyPosition
    }

    private fun retainNearbyChapters(retrySkipped: Boolean = false) {
        val nearby = nearbyChapterIndices().toList()
        val retained = nearby.toSet() + listOfNotNull(navigation?.chapterIndex)
        tasks.cancelOutside(retained)
        chapterCache.retainChapters { index, state ->
            index in retained && (!retrySkipped || state !is ChapterPages.BudgetSkipped)
        }
        if (explicitChapter == chapterIndex || explicitChapter !in nearby) explicitChapter = null
        applyBudget()
        preloadNeighbors()
        scrollLayouts.keys.filter { it !in retained }.forEach(scrollLayouts::remove)
    }

    /** 首选邻章交付首批稳定页、失败或被预算拒绝后，再启动另一侧，避免抢占串行分页。 */
    private fun preloadNeighbors() {
        if (navigation != null || chapters[chapterIndex] !is ChapterPages.Ready) return
        val direction = explicitChapter?.compareTo(chapterIndex) ?: readingDirection
        val preferred = chapterIndex + direction
        prepareChapter(preferred)
        val state = chapters[preferred]
        if (state == ChapterPages.Loading) return
        if (explicitChapter != null && readingLayoutMode == ReadingLayoutMode.Paged && state is ChapterPages.Ready) return
        prepareChapter(chapterIndex - direction)
    }

    private fun fixedChapters(): Set<Int> = setOfNotNull(chapterIndex, explicitChapter, navigation?.chapterIndex)

    private fun resetIdleRetry() {
        idleRetry?.cancel()
        idleRetry = null
    }

    /** 旧纸面可能在下一帧才归还。每次入章或重排只检查一次，防止被拒的任务释放资源后循环重试。 */
    private fun retryAfterIdle() {
        if (idleRetry != null || readingLayoutMode != ReadingLayoutMode.Paged ||
            cacheBudget.maxBytes == 0L || navigation != null || imageResources?.presentedLayers.isNullOrEmpty()) return
        idleRetry = scope.launch {
            delay(100)
            if (explicitChapter != null || currentPage == null) return@launch
            val preferred = chapterIndex + readingDirection
            val other = chapterIndex - readingDirection
            val retryPreferred = chapterCache.retryIfBudgetRecovered(preferred)
            val retryOther = chapterCache.retryIfBudgetRecovered(other)
            if (retryPreferred || retryOther) preloadNeighbors()
        }
    }

    private fun finishNavigation(index: Int, result: ChapterPages) {
        val request = navigation?.takeIf { it.chapterIndex == index } ?: return
        if (result !is ChapterPages.Ready || result.failed) {
            failNavigation(request)
            return
        }
        val target = request.target
        val cfi = when (target) {
            is ReaderNavigationTarget.Chapter -> result.coordinates.cfiForRatio(0.0) ?: result.index.cfiForPage(0)
            is ReaderNavigationTarget.Cfi -> target.cfi.takeIf { result.pageForCfi(it) != null }
                ?.let(result.coordinates::cfiForFragment)
            is ReaderNavigationTarget.Document -> result.coordinates.cfiForFragment(target.target.fragment)
            is ReaderNavigationTarget.Progress -> result.coordinates.cfiForRatio(checkNotNull(request.ratio)) ?: result.index.cfiForPage(0)
        }
        val page = cfi?.let(result::pageForCfi)
        if (page == null) {
            if (result.complete && !skipEmptyChapter(request, result)) failNavigation(request)
            return
        }
        // 目录跳转不代表翻页沿新章号的方向，分页预排沿用最近一次真实翻页方向。
        if (readingLayoutMode == ReadingLayoutMode.ContinuousScroll) readingDirection = 1
        chapterIndex = index
        pageIndex = page
        confirmedScroll = null
        anchorCfi = cfi
        pendingCfi = null
        pendingPageHint = null
        anchorInitialized = true
        positionReady = true
        updateProgress(result)
        navigation = null
        navigationState = ReaderNavigationState.Idle
        setScrollRestoreForCfi(index, cfi)
        pendingSearchHighlight?.let { publishSearchHighlight(it) }
        retainNearbyChapters(retrySkipped = true)
        confirmPosition(notifyLegacy = true)
    }

    /** 只延续相邻切章，保持原请求版本和当前位置，直到找到可定位的章节。 */
    private fun skipEmptyChapter(request: NavigationRequest, result: ChapterPages.Ready): Boolean {
        val target = request.target as? ReaderNavigationTarget.Chapter ?: return false
        val direction = target.chapterIndex - chapterIndex
        if (direction != 1 && direction != -1) return false
        val page = result.pages.singleOrNull() ?: return false
        if (page.preserveScrollViewport || page.hasPageContent()) return false
        val next = request.chapterIndex + direction
        if (next !in book.chapters.indices) return false
        val continued = request.copy(chapterIndex = next)
        navigation = continued
        retainNearbyChapters()
        prepareNavigation(continued)
        return true
    }

    private fun failNavigation(request: NavigationRequest) {
        clearSearchHighlight()
        navigation = null
        navigationState = ReaderNavigationState.Failed(request.target)
        retainNearbyChapters()
        if (readingLayoutMode == ReadingLayoutMode.ContinuousScroll) readingCfi?.let {
            setScrollRestoreForCfi(chapterIndex, it)
        }
    }

    private fun updateProgress(ready: ChapterPages.Ready) {
        positions.updateProgress(if (book.progressIndex.totalWeight > 0) {
            anchorCfi?.let(ready.coordinates::ratioForCfi)?.let { book.progressIndex.percentOf(chapterIndex, it) }
        } else null)
    }

    private fun capturePosition(): ReaderPosition? = positions.capture(
        readingLayoutMode, navigationVersion, confirmedScroll,
    ) { index -> (chapters[index] as? ChapterPages.Ready)?.layoutFingerprint }

    /** 内容身份另由 revision 约束；颜色和动画不参与正文几何，字体使用本章实际解析依赖。 */
    private fun layoutFingerprint(request: Pagination, fontDependency: String): String =
        buildString {
            append("compose-epub-layout-v168;").append(request.layoutContract.name)
            request.paper?.let { append(";${it.left};${it.top};${it.right};${it.bottom}") }
            append(';').append(request.viewport.width).append(';').append(request.viewport.height)
            append(';').append(request.devicePixelRatio)
            if (request.dark) append(";dark")
            val style = request.readerStyle
            append(';').append(style != null)
            if (style != null) {
                for (family in style.defaultFontFamilies) append(';').append(family.length).append(':').append(family)
                append(';').append(style.fontSize).append(';').append(style.lineHeightMultiplier)
                append(';').append(style.paragraphSpacing).append(';').append(style.justifyUnspecifiedProse)
            }
            append(';').append(fontDependency)
        }.encodeToByteArray().toByteString().sha256().hex()

    private fun confirmPosition(notifyLegacy: Boolean) {
        positions.confirm(notifyLegacy, capturePosition())
    }

    private fun applyBudget() {
        val rejected = chapterCache.rejectedChapters(fixedChapters(), chapterIndex, chapterIndex + readingDirection)
        if (rejected.isEmpty()) return
        for (index in rejected) {
            tasks.cancelChapter(index)
            tasks.cancelPrefix(index)
        }
        chapterCache.skipChapters(rejected)
        retryAfterIdle()
        scrollLayouts.keys.filter { chapters[it] !is ChapterPages.Ready }.forEach(scrollLayouts::remove)
    }

    /** 一槽交付桥只持有一个已发送批次与一个合并尾批次；完成事件经 send 保证送达。 */
    private suspend fun paginate(
        index: Int,
        request: Pagination,
        hints: PaginationHints?,
        acquired: (BookFonts.ChapterLease) -> Unit,
        resume: ChapterResumeRequest? = null,
        consume: suspend (ChapterPageBatch) -> Unit,
    ) = coroutineScope {
        val imageLease = imageResources?.imageLease(ReaderImageOwnerKind.Preparing)
        val updates = Channel<ChapterPageDraft>(1)
        var images: ReaderPageImagePreparation? = null
        var producer: Job? = null
        try {
            val leaseContext = currentCoroutineContext()
            val preparation = withContext(Dispatchers.IO) {
                prepareChapterResources(index, request, acquired, leaseContext)
            }
            // 在切回调用方前登记，覆盖 withContext 返回时的及时取消丢弃结果。
            val prepared = withContext(Dispatchers.IO) {
                preparePageImages(preparation, request, imageLease).also { images = it }
            }
            val meter = ChapterPayloadMeter(preparation.chapter, preparation.coordinates.estimatedBytes)
            producer = launch(Dispatchers.IO) {
                try { producePages(hints, request, preparation, prepared?.images, updates, resume) }
                catch (error: Exception) { updates.close(error) }
                finally { updates.close() }
            }
            for (draft in updates) {
                val batch = withContext(Dispatchers.IO) {
                    ensureActive()
                    val pages = prepared?.displayBoxes?.bind(draft.pages, request.devicePixelRatio) ?: draft.pages
                    ensureActive()
                    meter.append(pages)
                    ChapterPageBatch(draft.content, pages, meter.estimate(draft.fontBytes), draft.complete, draft.fontDependency)
                }
                ensureActive()
                consume(batch)
            }
        }
        finally {
            producer?.cancel()
            updates.cancel()
            // 不持worker等待生产者真正退出，避免临时owner先于仍运行的构流释放。
            try { withContext(NonCancellable) { producer?.join() } }
            finally {
                images?.displayBoxes?.clear()
                imageLease?.close()
            }
        }
    }

    /** 网络、原图和目标宽解码均不持有 worker；准备对象只归本次分页桥。 */
    private suspend fun preparePageImages(
        preparation: ChapterPreparation, request: Pagination,
        owner: ReaderImageOwnership.Lease?,
    ): ReaderPageImagePreparation? {
        val resources = imageResources ?: return null
        return resources.prepareForDisplayBoxes(
            preparation.chapter, preparation.styled, request.viewport, owner, request.devicePixelRatio, probeArchive = { path ->
                worker.withLock {
                    val context = currentCoroutineContext()
                    context.ensureActive()
                    book.probeImageResource(path) { context.ensureActive() }
                }
            }, deferBodyRead = true) { path ->
                worker.withLock {
                    currentCoroutineContext().ensureActive()
                    book.readResource(path, resources.archiveImageByteLimit)
                }
        }
    }

    private fun renderPriority(index: Int): Int {
        val current = chapters[chapterIndex] as? ChapterPages.Ready
        val paged = readingLayoutMode == ReadingLayoutMode.Paged && positionReady
        val preferred = index == chapterIndex + readingDirection
        val first = preferred && chapters[index] == ChapterPages.Loading
        // 本章已有可读余量时，让邻章首页在稳定页边界与本章轮转，避免排完整个长章才开始。
        val buffered = paged && current != null && current.lastPageIndex - pageIndex >= TurnReservePages
        val needLast = paged && preferred && readingDirection < 0 && pageIndex < TurnReservePages
        return tasks.renderPriority(index, chapterIndex, explicitChapter, navigation?.chapterIndex,
            when {
                first && buffered -> 2
                first || needLast -> 1
                else -> 0
            })
    }

    // 分页跨章只需立即交付首页或完整末页。中间页仍按普通批次发送，排版优先级不变。
    private fun needsImmediatePages(index: Int): Boolean = index == navigation?.chapterIndex ||
        index == explicitChapter && readingLayoutMode == ReadingLayoutMode.ContinuousScroll

    private suspend fun producePages(
        hints: PaginationHints?, request: Pagination, preparation: ChapterPreparation,
        images: ReaderPreparedImages?, updates: Channel<ChapterPageDraft>, resume: ChapterResumeRequest? = null,
    ) {
        val (chapter, styled, coordinates, lease) = preparation
        val index = chapter.spineIndex
        val context = currentCoroutineContext()
        val owner = context[Job] ?: Any()
        val priority = { renderPriority(index) }
        rendering.acquire(owner, priority)
        val finalBatch = try {
            context.ensureActive()
            val priorityPage = hints?.priorityPage
            val pageBreaks = hints?.cached?.let { cached ->
                // 只在跨页候选段落已经测量后检查实际字体。依赖尚未齐全时继续走普通分页。
                var dependency: String? = null
                var matches = false
                TextPageBreaks({
                    val current = lease.layoutDependency
                    if (current != dependency) {
                        matches = layoutFingerprint(request, current).decodeHex() == cached.layout
                        dependency = current
                    }
                    matches
                }, cached::textCut)
            }
            val content = ChapterPageContent(chapter,
                if (resume != null) ChapterPageIndex.resumed(chapter, resume.pageIndex) else ChapterPageIndex(chapter, emptyList()),
                coordinates, ChapterTocIndex(chapter, book.toc, index), pageBreaks)
            val paragraphFontKey = styled.fontFaces.joinToString(";") { it.toString() } + "|" +
                request.readerStyle?.defaultFontFamilies.orEmpty().joinToString(",")
            var pending = mutableListOf<ReaderPage>()
            var lastDelivery = TimeSource.Monotonic.markNow()
            var sent = 0
            var published = false
            paginateChapterCooperatively(
                chapter, styled.root, request.viewport.width, request.viewport.height, request.measurer,
                fontFamilyFor = lease.resolve,
                checkCancellation = { context.ensureActive() },
                imageMetadataFor = { path -> images?.metadata?.get(path) },
                fullscreenVariant = images?.fullscreenVariant,
                layoutContract = request.layoutContract, paperBounds = request.paper, pageBreaks = pageBreaks,
                paragraphCache = paragraphCache, paragraphFontKey = paragraphFontKey,
                devicePixelRatio = request.devicePixelRatio,
                resume = resume, onResumePoints = if (paginationCache == null) null else { points -> content.resumePoints = points },
                checkpoint = {
                    // 只在已交付稳定页后挂起构流，等待期间归还 IO 线程。
                    if (published) {
                        published = false
                        rendering.checkpoint(owner, priority)
                        context.ensureActive()
                    }
                },
                onStablePages = { added, complete ->
                    published = !complete
                    pending.addAll(added)
                    if (complete) return@paginateChapterCooperatively
                    val atTarget = priorityPage != null && priorityPage in sent until (sent + pending.size)
                    // 首屏和定位目标立即送出；慢章不必等满八页，快章仍合并通知。
                    if (sent == 0 || atTarget || pending.size >= 8 || needsImmediatePages(index) ||
                        lastDelivery.elapsedNow().inWholeMilliseconds >= 48) {
                        // 只有完整章能生成位置指纹，增量批次不重复计算字体依赖摘要。
                        val batch = ChapterPageDraft(content, pending, lease.sourceBytes, false, "")
                        if (updates.trySend(batch).isSuccess) {
                            sent += pending.size
                            pending = mutableListOf()
                            lastDelivery = TimeSource.Monotonic.markNow()
                        }
                    }
                },
            ) { path ->
                context.ensureActive()
                if (images != null) images.bitmaps[path] else book.readResource(path)?.let(decodeImage)
            }.also { check(it.isNotEmpty()) { "这一章没有可阅读的页面" } }
            context.ensureActive()
            val dependency = if (contentRevision == null && paginationCache == null) "" else lease.layoutDependency
            ChapterPageDraft(content, pending, lease.sourceBytes, true, dependency)
        } finally {
            rendering.release(owner)
        }
        // 最终交付可能等待采样消费者；不能在等待 Channel 时占用排版执行权。
        updates.send(finalBatch)
    }

    /** 分页与搜索核验使用同一视口。只在本次计算中复用链接、定义块和章节默认配色。 */
    private fun prepareDisplayChapter(
        chapter: EpubChapter, options: ChapterStyleOptions, checkCancellation: () -> Unit,
    ): PreparedChapter {
        val document = ChapterDocumentIndex(chapter, checkCancellation)
        val styled = document.prepareStyles(options, { checkCancellation(); book.readResource(it) }, checkCancellation)
        val coordinates = ChapterTextCoordinates.prepareWithCancellation(document, styled.root, checkCancellation)
        return PreparedChapter(styled, coordinates)
    }

    private suspend fun prepareChapterResources(
        index: Int,
        request: Pagination,
        acquired: (BookFonts.ChapterLease) -> Unit,
        leaseContext: CoroutineContext,
    ): ChapterPreparation {
        val context = currentCoroutineContext()
        context.ensureActive()
        val viewportSize = request.viewport
        val dark = request.dark
        val path = book.chapters[index].path
        val chapter = worker.withLock {
            contentCache.chapter(index, path) ?: try {
                book.loadChapterWithCancellation(index) { context.ensureActive() }
            } catch (error: okio.IOException) {
                throw ChapterReadFailure(error)
            }.also(contentCache::putChapter)
        }
        val loadResource: (String) -> ByteArray? = { context.ensureActive(); book.readResource(it) }
        val viewport = CssViewport(viewportSize, dark)
        val author = worker.withLock {
            authorRules.read(chapter.styleSheets, viewport) {
                CssStyleSheets(chapter.resourcePaths, viewport, loadResource).readAuthor(chapter.styleSheets) { context.ensureActive() }
            }
        }
        // 规则和章节已脱离归档。级联、原文投影和缓存查找不持有 ZIP 及字体资源锁。
        val options = ChapterStyleOptions(request.readerStyle, viewport, author)
        val cached = if (author.cacheable) contentCache.prepared(
            chapter, author, viewportSize.width, viewportSize.height, dark, options.baseFontSize, options.baseLineHeight, options.readerStyle,
        ) else null
        val prepared = cached ?: run {
            prepareDisplayChapter(chapter, options) { context.ensureActive() }.also {
                if (author.cacheable) contentCache.putPrepared(
                    chapter, author, viewportSize.width, viewportSize.height, dark,
                    options.baseFontSize, options.baseLineHeight, options.readerStyle, it,
                )
            }
        }
        val styled = prepared.styled
        val coordinates = prepared.coordinates
        return worker.withLock {
            context.ensureActive()
            val lease = fonts.chapterLease(styled) { leaseContext.ensureActive(); book.readFont(it) }.also(acquired)
            ChapterPreparation(chapter, styled, coordinates, lease)
        }
    }
}

data class ReaderFootnoteImage(val path: String, val bitmap: ImageBitmap?)

private data class DisplayLine(val order: Int, val bottom: Float, val line: ReaderLine?)

private fun ReaderPage.lineTextAt(offset: Float?, root: EpubElement): String {
    val candidates = displayLines(root)
    val hit = if (offset == null) candidates.firstOrNull() else {
        candidates.firstOrNull { offset + 0.01f < it.bottom } ?: candidates.lastOrNull()
    }
    val line = hit?.line ?: return ""
    line.originalDisplayText?.let { return it.text.trim() }
    val text = line.textLayout.layoutInput.text.text
    val start = line.layoutStart.coerceIn(0, text.length)
    return text.substring(start, line.layoutEnd.coerceIn(start, text.length)).trim()
}

private fun ReaderPage.displayLines(root: EpubElement): List<DisplayLine> = buildList {
    var previous: ReaderLine? = null
    var verticalBottom = 0f
    for (line in lines) {
        val vertical = line.writingMode != CssWritingMode.HorizontalTb
        val continued = vertical && previous?.textLayout === line.textLayout && previous?.rect?.top == line.rect.top
        // Flutter 按列的逻辑行序累计 height，不能按竖排物理 x/y 重新排序。
        verticalBottom = if (continued) verticalBottom + line.rect.height else line.rect.bottom
        add(DisplayLine(line.paintOrder, verticalBottom, line))
        previous = line
    }
    val tableSources = textSlices.flatMap { it.tableSources }.distinct()
    for (line in tableSources) {
        // caption 是独立文字块；格行几何不能代替表格外层空行的真实流终点。
        if (line.sourceRuns.any { root.hasCaptionAncestor(it.domPath) }) {
            add(DisplayLine(line.paintOrder, line.rect.bottom, line))
        }
    }
    for (line in tableFlowLines) add(DisplayLine(line.order, line.bottom, null))
    val inlineImages = (lines + tableSources).flatMap { it.sourceMarkers }
        .filter { it.kind == ReaderSourceMarkerKind.Image }.mapNotNull { it.domPath }.toSet()
    for (image in images) if (image.domPath !in inlineImages) {
        add(DisplayLine(image.paintOrder, image.rect.bottom, null))
    }
    for (gallery in galleries) add(DisplayLine(gallery.paintOrder, gallery.rect.bottom, null))
}.sortedBy { it.order }

private fun EpubElement.hasCaptionAncestor(path: List<Int>): Boolean {
    var element = this
    for (index in path) {
        element = element.children.getOrNull(index) as? EpubElement ?: return false
        if (element.tag == "caption") return true
    }
    return false
}
