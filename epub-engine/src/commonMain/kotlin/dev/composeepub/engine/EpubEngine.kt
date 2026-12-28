package dev.composeepub.engine

import androidx.compose.ui.graphics.ImageBitmap
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.position.ReaderPosition
import dev.composeepub.demo.ui.ReaderFontPlatform
import dev.composeepub.demo.ui.ReaderImageDecodePlan
import dev.composeepub.demo.ui.ReaderImagePolicy
import dev.composeepub.demo.ui.ReaderImageResources
import dev.composeepub.demo.ui.ReaderSession
import dev.composeepub.demo.ui.ChapterPaginationStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import dev.composeepub.demo.css.AuthorStyleCache
import okio.Path

/** 宿主提供专用图片缓存目录。引擎不创建书库，不持久化阅读位置。 */
class EpubEngine(
    private val fonts: ReaderFontPlatform,
    private val imageCache: Path,
    private val decodeImage: (ByteArray) -> ImageBitmap?,
    private val sampleImage: ((ByteArray, Int) -> ImageBitmap?)? = null,
    private val planImageDecode: ((ByteArray, Int?) -> ReaderImageDecodePlan?)? = null,
    private val sampleFullPage: ((ByteArray, Int) -> ImageBitmap?)? = null,
) {
    // 保留原构造器和默认参数签名，配置只在新实例交付前绑定。
    private val authorStyles = AuthorStyleCache()
    private var imageOptions: EpubImageOptions? = null
    private var paginationStore: ChapterPaginationStore? = null

    /** 使用新图片配置打开后续会话，不改变原引擎和已打开的书。 */
    fun withImages(options: EpubImageOptions): EpubEngine = configured(fonts, options)

    /** 为后续会话启用磁盘页界索引。仅使用宿主显式传入的非空内容版本。 */
    fun withPaginationCache(options: EpubPaginationCacheOptions): EpubEngine =
        configured(fonts, imageOptions).also {
            it.paginationStore = if (options.maxBytes == 0L) null else ChapterPaginationStore(options)
        }

    private fun configured(platform: ReaderFontPlatform, options: EpubImageOptions?) =
        EpubEngine(platform, imageCache, decodeImage, sampleImage, planImageDecode, sampleFullPage)
            .also { it.imageOptions = options; it.paginationStore = paginationStore }

    /** 返回使用指定宿主字体集的新引擎。空列表恢复平台默认，原引擎和已打开的会话不变。 */
    fun withFonts(fonts: List<EpubFont>): EpubEngine {
        val supply = fonts.takeIf { it.isNotEmpty() }?.asFontSupply()
        return configured(this.fonts.withApplicationFonts(supply), imageOptions)
    }

    private fun imageResources(): ReaderImageResources {
        val options = imageOptions
        val directory = options?.cache?.directory ?: imageCache
        val policy = options?.let(::ReaderImagePolicy) ?: ReaderImagePolicy()
        val decoder = options?.decoder ?: return ReaderImageResources(directory, decodeImage, policy,
            sampleImage = sampleImage, planImageDecode = planImageDecode, sampleFullPage = sampleFullPage)
        return ReaderImageResources(directory, decoder.decode, policy,
            sampleImage = decoder.sample, sampleFullPage = decoder.sampleFullPage,
            planImageDecode = decoder.plan?.let { plan -> { bytes, width -> plan(bytes, width)?.asReaderPlan() } })
    }

    /**
     * 在调用者的协程上下文中使用一本书。请在同一界面线程访问会话。
     * 返回、异常或取消都会终止分页任务并释放资源。不要将会话带出 [read]。
     * 只有 [contentRevision] 与保存的版本一致时才使用页码提示，其他情况按原文 CFI 恢复。
     */
    suspend fun <T> withBook(
        file: Path,
        initialPosition: EpubPosition? = null,
        contentRevision: String? = null,
        onPositionChanged: (EpubPosition) -> Unit = {},
        read: suspend CoroutineScope.(EpubSession) -> T,
    ): T {
        val resolver = lazy(fonts.createResolver)
        val bookFonts = fonts.bookFonts(resolver)
        val images = imageResources()
        var opened: EpubBook? = null
        var session: ReaderSession? = null
        try {
            val book = withContext(Dispatchers.IO) { EpubBook.openForReading(file).also { opened = it } }
            check(book.chapters.isNotEmpty()) { "书中没有可阅读的章节" }
            return coroutineScope {
                val reader = ReaderSession(book, imageOptions?.decoder?.decode ?: decodeImage, bookFonts, resolver, this,
                    initialCfi = initialPosition?.cfi, initialPageHint = initialPosition?.pageHint,
                    authorRules = authorStyles.forBook(file, contentRevision),
                    contentRevision = contentRevision, onReadingPositionChanged = onPositionChanged,
                    imageResources = images, paginationCache = paginationStore?.forBook(file, contentRevision, fonts))
                session = reader
                try {
                    read(reader)
                } finally {
                    reader.links.dismissFootnote()
                    coroutineContext.cancelChildren()
                }
            }
        } finally {
            images.close()
            withContext(NonCancellable + Dispatchers.IO) {
                try {
                    try { images.awaitClosed() } finally { session?.closeFontResources() ?: bookFonts.close() }
                } finally {
                    opened?.close()
                }
            }
        }
    }
}

/** 可在自建界面与阅读组件之间共用的活动会话。 */
typealias EpubSession = ReaderSession

/** 保存原文 CFI 和可选的同版本页码提示。 */
typealias EpubPosition = ReaderPosition
