package dev.composeepub.engine

import androidx.compose.ui.geometry.Offset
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
    val contents: EpubContents get() = session.metadata.contents
    val activeContentsPath: List<Int>? get() = session.activeTocPath
    val search = EpubTextSearch(session)
    val scrolling = EpubScrolling(session)
    val title: String get() = session.title
    val chapterCount: Int get() = session.chapterCount
    val chapterIndex: Int get() = session.currentChapterIndex
    val chapterTitle: String get() = session.currentChapterTitle
    val currentCfi: String? get() = session.currentPosition?.cfi
    val currentPage: EpubPageView? get() = session.currentPage?.let { EpubPageView(session, it) }
    val footnote: StateFlow<EpubFootnotePopup?> get() = session.links.footnote

    /** 正文尺寸和可选字号使用 CSS 像素。再次调用时保留已确认的原文位置。 */
    suspend fun layout(width: Int, height: Int, fontSize: Float? = null, devicePixelRatio: Float = 1f): EpubPageView {
        require(fontSize == null || fontSize.isFinite() && fontSize > 0f) { "字号必须为正数" }
        val style = fontSize?.let { EpubReaderStyle(fontSize = it) }
        return EpubPageView(session, session.layout(width, height, style, devicePixelRatio))
    }

    /** 自定义字体、行高、段距及对齐。沿用原分页器的重排和 CFI 恢复。 */
    suspend fun layoutWithStyle(
        width: Int, height: Int, style: EpubTextStyle, devicePixelRatio: Float = 1f,
    ): EpubPageView = EpubPageView(session, session.layout(width, height, style.style, devicePixelRatio))

    /** 按目录中的真实锚点跳转。纯分组没有目标，返回空值且不移动阅读位置。 */
    suspend fun goToContents(item: EpubContentsEntry): EpubPageView? {
        if (item.chapterIndex == null) return null
        session.jumpToTocEntry(item.entry)
        return EpubPageView(session, session.awaitPage())
    }

    /** 书首或书尾无法继续翻页时返回 false。 */
    suspend fun turnPage(forward: Boolean): Boolean = session.turnPage(forward)

    suspend fun goToChapter(index: Int): EpubPageView {
        session.jumpToChapter(index)
        return EpubPageView(session, session.awaitPage())
    }

    suspend fun goToCfi(cfi: String): EpubPageView {
        session.jumpToCfi(cfi)
        return EpubPageView(session, session.awaitPage())
    }

    fun dismissFootnote() = session.links.dismissFootnote()
}

/** 一次排版交付的正文页。绘制、点击和命中使用同一正文区的 CSS 像素坐标。 */
class EpubPageView internal constructor(private val session: EpubSession, private val page: EpubPage) {
    val width: Int get() = page.viewportWidth
    val height: Int get() = page.viewportHeight
    val sourceText: String get() = page.sourceText
    val firstCfi: String? get() = page.firstCfi
    val endCfi: String? get() = page.endCfi

    fun draw(scope: DrawScope) = scope.drawEpubPage(page)

    /** 页面已被替换、会话关闭或未命中原文时返回 null。 */
    fun cfiAt(point: Offset): String? =
        if (session.isActive && session.currentPage === page) session.hitTestCurrentPage(point)?.cfi else null

    suspend fun openLinkAt(point: Offset): EpubLinkResult = session.links.openAt(point, page)
}
