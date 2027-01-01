package dev.composeepub.engine

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.AnnotatedString
import dev.composeepub.demo.epub.EpubFootnote
import dev.composeepub.demo.epub.EpubLinkKind
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import dev.composeepub.demo.ui.ReaderFootnoteFonts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

typealias EpubScrollPage = dev.composeepub.demo.ui.ReaderScrollPage
typealias EpubLayoutMode = dev.composeepub.demo.ui.ReadingLayoutMode

/** 普通点击及外链交回宿主。书内跳转成功时页面已就绪，脚注打开时图片可能仍在加载。 */
enum class EpubLinkResult { Unhandled, Navigated, Footnote, Unavailable }

/** 图片按原书顺序排列。加载结束后 bitmap 为空表示该图不可用。 */
class EpubFootnoteImage internal constructor(
    val path: String,
    val bitmap: ImageBitmap? = null,
    val loading: Boolean = true,
)

/** 当前弹窗的显示快照。只在弹窗可见期间使用其中的字体和图片。 */
class EpubFootnotePopup internal constructor(
    val label: String,
    val isEndnote: Boolean,
    val styledText: AnnotatedString,
    val images: List<EpubFootnoteImage>,
) {
    val text: String get() = styledText.text

    internal fun withImage(path: String, bitmap: ImageBitmap?) = EpubFootnotePopup(
        label, isEndnote, styledText,
        images.map { if (it.path == path) EpubFootnoteImage(path, bitmap, loading = false) else it },
    )
}

/** 自建界面的书内交互。与会话在同一界面线程使用，弹窗由宿主展示。 */
class EpubLinks internal constructor(private val reader: EpubSession, private val scope: CoroutineScope) {
    private val popup = MutableStateFlow<EpubFootnotePopup?>(null)
    val footnote: StateFlow<EpubFootnotePopup?> = popup.asStateFlow()
    private var preparing: Job? = null
    private var images: Job? = null
    private var fonts: ReaderFootnoteFonts? = null

    /**
     * 处理正文区 CSS 像素坐标。可传入绘制时的页面，过期点击不会作用于新页面。
     * 书内链接沿用目录导航的锚点回退规则。被替换的异步请求传播协程取消。
     */
    suspend fun openAt(position: Offset, page: EpubPage? = reader.currentPage): EpubLinkResult {
        checkActive()
        if (page == null || page !== reader.currentPage) return EpubLinkResult.Unavailable
        return openHit(reader.hitTestCurrentPage(position), page, reader.currentChapterIndex)
    }

    /** 连续滚动时传入正在显示的切片及其局部坐标。相邻章节也按切片自身的原文解析。 */
    suspend fun openAt(position: Offset, page: EpubScrollPage): EpubLinkResult {
        checkActive()
        val source = reader.sourcePageForScroll(page) ?: return EpubLinkResult.Unavailable
        val hit = reader.hitTestScrollPage(page.chapterIndex, page.pageIndex, position)
        return openHit(hit, source, page.chapterIndex)
    }

    internal suspend fun checkActive() {
        currentCoroutineContext().ensureActive()
        check(reader.isActive) { "阅读会话已关闭" }
    }

    internal suspend fun openHit(hit: EpubPageHit?, page: EpubPage, chapter: Int): EpubLinkResult {
        if (reader.navigationState is ReaderNavigationState.Loading) return EpubLinkResult.Unavailable
        dismissFootnote()
        if (hit == null) return EpubLinkResult.Unhandled
        if (reader.isFootnoteHit(hit, chapter)) return openFootnote(hit, page, chapter)
        val target = reader.documentTargetFromHit(hit, chapter) ?: return EpubLinkResult.Unhandled
        reader.navigate(ReaderNavigationTarget.Document(target))
        reader.awaitPage()
        return EpubLinkResult.Navigated
    }

    /** 关闭弹窗或取消仍在准备的脚注。重复调用无副作用。 */
    fun dismissFootnote() {
        preparing?.cancel()
        preparing = null
        images?.cancel()
        images = null
        fonts?.close()
        fonts = null
        popup.value = null
    }

    private suspend fun openFootnote(hit: EpubPageHit, page: EpubPage, chapter: Int): EpubLinkResult = coroutineScope {
        val version = reader.navigationVersion
        val request = coroutineContext.job
        preparing = request
        var acquired: ReaderFootnoteFonts? = null
        try {
            val prepared = reader.prepareFootnoteFromHit(hit, page, chapter, version) { acquired = it }
            ensureActive()
            val note = prepared?.resolved?.footnote ?: return@coroutineScope EpubLinkResult.Unavailable
            val content = EpubFootnotePopup(
                prepared.resolved.reference.label, note.kind == EpubLinkKind.Endnote,
                prepared.fonts?.text ?: AnnotatedString(note.displayText ?: note.text),
                note.imagePaths.distinct().map { EpubFootnoteImage(it) },
            )
            fonts = acquired
            acquired = null
            preparing = null
            if (content.images.isNotEmpty()) loadImages(note, page, chapter, version)
            popup.value = content
            images?.start()
            EpubLinkResult.Footnote
        } finally {
            if (preparing === request) preparing = null
            acquired?.close()
        }
    }

    private fun loadImages(note: EpubFootnote, page: EpubPage, chapter: Int, version: Int) {
        images = scope.launch(start = CoroutineStart.LAZY) {
            val owner = reader.footnoteImageLease()
            try {
                reader.footnoteImageUpdates(note, page, chapter, version, owner).collect { image ->
                    ensureActive()
                    popup.value = popup.value?.withImage(image.path, image.bitmap)
                }
                // 图片全部到达后继续保护正在显示的位图，直到弹窗关闭。
                awaitCancellation()
            } finally {
                owner?.close()
            }
        }
    }
}
