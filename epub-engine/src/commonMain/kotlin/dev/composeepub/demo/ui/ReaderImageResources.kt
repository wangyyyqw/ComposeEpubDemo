package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.authorPageBackgroundRoot
import dev.composeepub.demo.epub.EpubImageReference
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubImageMetadata
import dev.composeepub.demo.epub.EpubLayoutType
import dev.composeepub.demo.epub.decodeEpubDataImage
import dev.composeepub.demo.epub.parseEpubDataImage
import dev.composeepub.demo.epub.resolveEpubImageForDisplay
import dev.composeepub.demo.epub.ValidatedEpubDataImage
import dev.composeepub.demo.layout.FullPageImageDecision
import dev.composeepub.demo.layout.FullPageImageDecisionMode
import dev.composeepub.demo.layout.FullscreenImageVariant
import dev.composeepub.demo.layout.acceptsCoverSize
import dev.composeepub.demo.layout.decideFullPageImage
import dev.composeepub.demo.layout.fullscreenImageVariant
import dev.composeepub.engine.EpubImageOptions
import dev.composeepub.engine.EpubImageSources
import dev.composeepub.engine.EpubRemoteImageRequest
import dev.composeepub.engine.EpubRemoteMode
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.SYSTEM

internal data class ReaderImagePolicy(
    val timeoutMillis: Long = 15_000,
    val maxImageBytes: Int = 20 * 1024 * 1024,
    val maxRedirects: Int = 5,
    val maxCacheBytes: Long = 128L * 1024 * 1024,
    val maxCacheEntries: Int = 256,
    /** Archive原字节/读取预留与受控data URI原字节分别以此值为聚合上限；两账本互不借额。 */
    val maxEncodedImageBytes: Long = 64L * 1024 * 1024,
    /** 仅有 owner、planner 的普通可靠 Archive 与 inline 新解码峰值估算；不是编码字节预算或 RSS 上限。 */
    val maxEstimatedPixelBytes: Long = DEFAULT_READER_PIXEL_BYTES,
) {
    var options: EpubImageOptions? = null
        private set

    constructor(options: EpubImageOptions) : this(
        options.limits.timeoutMillis, options.limits.maxImageBytes, options.limits.maxRedirects,
        options.cache.maxBytes, options.cache.maxEntries,
        options.limits.maxEncodedImageBytes, options.limits.maxEstimatedPixelBytes,
    ) {
        this.options = options
    }

    init {
        require(timeoutMillis > 0 && maxImageBytes > 0 && maxRedirects >= 0)
        require(maxCacheBytes >= 0 && maxCacheEntries >= 0)
        require(maxEncodedImageBytes >= 0)
        require(maxEstimatedPixelBytes >= 0)
    }
}

/** 平台只负责真实传输；失败返回 null，协程取消必须继续传播。 */
internal expect suspend fun fetchReaderImage(url: String, policy: ReaderImagePolicy): ByteArray?

/** 仅生产者分页期间持有；页面只接收 bitmap，不把此元数据映射写入章节缓存。 */
internal data class ReaderPreparedImages(
    val bitmaps: Map<String, ImageBitmap>,
    val metadata: Map<String, EpubImageMetadata>,
    val fullscreenVariant: FullscreenImageVariant?,
)

/** 只有完整载荷不可读才允许脚注尝试下一候选；已取得字节或准入拒绝均已结束。 */
internal sealed interface ReaderImageResult {
    data object Unreadable : ReaderImageResult
    data class Settled(val bitmap: ImageBitmap?) : ReaderImageResult
}

/** ZIP 字节读取状态；仅 Unreadable 允许脚注请求下一候选。 */
internal sealed interface ReaderImageReadResult {
    data object Unreadable : ReaderImageReadResult
    data object Rejected : ReaderImageReadResult
    data class Bytes(val value: ByteArray) : ReaderImageReadResult
}

/** 会话范围准备器；仅有owner的普通受控图片变体保持活跃共享，无空闲缓存。 */
internal class ReaderImageResources(
    directory: Path,
    private val decodeImage: (ByteArray) -> ImageBitmap?,
    private val policy: ReaderImagePolicy = ReaderImagePolicy(),
    files: FileSystem = FileSystem.SYSTEM,
    private val sampleImage: ((ByteArray, Int) -> ImageBitmap?)? = null,
    private val planImageDecode: ((ByteArray, Int?) -> ReaderImageDecodePlan?)? = null,
    private val sampleFullPage: ((ByteArray, Int) -> ImageBitmap?)? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = Mutex()
    private val permits = Semaphore(4)
    private val flights = mutableMapOf<ImageDecodeKey, ImageFlight>()
    private val completionJobs = MutableStateFlow<Set<Job>>(emptySet())
    private val sources = policy.options?.sources ?: EpubImageSources()
    private val cache = if (policy.maxCacheBytes > 0 && policy.maxCacheEntries > 0)
        ReaderImageDiskCache(directory, files, policy) else null
    private val nativeSampling = usesNativeImageSampling(planImageDecode)
    private val ownership = ReaderImageOwnership(policy.maxEstimatedPixelBytes)
    private val archiveEncodedBudget = ReaderEncodedImageBudget(policy.maxEncodedImageBytes)
    /** 同资源实例普通data URI retained及在途原字节总额；不含至多一个256KiB头部探测暂存。 */
    private val inlineEncodedBudget = ReaderEncodedImageBudget(policy.maxEncodedImageBytes)
    /** 聚合encoded额度拒绝后的头部探测串行化，不占解码许可、像素预算或Archive账本。 */
    private val inlineHeaderProbePermit = Semaphore(1)

    // 旧资源实例的脚注限额独立于正文。仅主包显式配置可同时收紧脚注限额。
    val footnoteByteLimit: Int? get() = policy.options?.limits?.maxImageBytes
    val allowArchive: Boolean get() = sources.allowArchive

    private fun allowed(reference: EpubImageReference): Boolean = when (reference) {
        is EpubImageReference.Archive -> sources.allowArchive
        is EpubImageReference.Inline -> sources.allowInline
        is EpubImageReference.Remote -> sources.remote != EpubRemoteMode.Disabled
    }

    val archiveImageByteLimit: Long get() = policy.maxImageBytes.toLong()

    val imageUsage: ReaderImageOwnershipUsage get() = ownership.usage
    internal val presentedLayers get() = ownership.presentedLayers

    /** 保持 Archive 原字节及读取预留的既有统计口径。 */
    internal val encodedImageBytes: Long get() = archiveEncodedBudget.usedBytes

    /** 受控 inline 留存载荷；不含 URI 文本或载荷转换的瞬时分配。 */
    internal val inlineEncodedImageBytes: Long get() = inlineEncodedBudget.usedBytes

    fun imageLease(kind: ReaderImageOwnerKind): ReaderImageOwnership.Lease = ownership.lease(kind)

    /** ZIP 回调仅读取单个包内资源；调用方在回调内短期持有 worker，网络与内嵌图不经过它。 */
    suspend fun prepare(
        chapterPath: String,
        chapter: StyledChapter,
        readArchive: suspend (String) -> ByteArray?,
    ): Map<String, ImageBitmap> = prepare(chapterPath, chapter, null, readArchive)

    private data class FullPageTarget(val key: String, val decision: FullPageImageDecision, val width: Int?)

    private suspend fun prepare(
        chapterPath: String,
        chapter: StyledChapter,
        target: FullPageTarget?,
        readArchive: suspend (String) -> ByteArray?,
    ): Map<String, ImageBitmap> = coroutineScope {
        val context = currentCoroutineContext()
        val references = imageReferences(chapterPath, chapter, context)
        val tasks = ArrayList<Deferred<Pair<String, ImageBitmap>?>>(references.size)
        for (reference in references) {
            context.ensureActive()
            if (!allowed(reference)) continue
            val width = target?.takeIf { it.key == reference.key }?.width
            tasks.add(async { image(reference, readArchive, width)?.let { reference.key to it } })
            context.ensureActive()
        }
        val images = tasks.awaitAll()
        val prepared = linkedMapOf<String, ImageBitmap>()
        for (image in images) {
            context.ensureActive()
            if (image != null) prepared[image.first] = image.second
        }
        context.ensureActive()
        scope.coroutineContext.ensureActive()
        prepared
    }

    /** 正式会话入口；旧 prepare 与共享解码槽保持兼容，候选只由本次整页决策产生。 */
    suspend fun prepareWithMetadata(
        chapter: EpubChapter,
        styled: StyledChapter,
        viewport: IntSize,
        devicePixelRatio: Float = 1f,
        probeArchive: suspend (String) -> EpubImageMetadata,
        paper: Rect? = null,
        readArchive: suspend (String) -> ByteArray?,
    ): ReaderPreparedImages {
        val context = currentCoroutineContext()
        val metadata = linkedMapOf<String, EpubImageMetadata>()
        for (reference in imageReferences(chapter.path, styled, context)) {
            context.ensureActive()
            if (sources.allowArchive && reference is EpubImageReference.Archive) {
                val facts = probeArchive(reference.key)
                metadata[reference.key] = facts
                if (facts.entryExists == true) metadata[facts.sourceKey] = facts
            }
        }
        val target = fullPageTarget(chapter, styled, viewport, devicePixelRatio, paper)
        val variant = target?.let { fullscreenVariant(chapter, it, viewport, metadata, paper) }
        for (path in variant?.candidates.orEmpty()) {
            context.ensureActive()
            metadata[path] = probeArchive(path)
        }
        val selected = variant?.select { metadata[it]?.takeIf { facts -> facts.matchesArchiveKey(it) }?.intrinsicSize }
            ?.takeUnless { it == variant.originalPath }
        val prepared = prepare(chapter.path, styled, target, readArchive)
        val bitmaps = linkedMapOf<String, ImageBitmap>()
        for ((key, bitmap) in prepared) {
            context.ensureActive()
            bitmaps[key] = bitmap
            val facts = metadata[key]
            if (facts?.entryExists == true) bitmaps[facts.sourceKey] = bitmap
        }
        val accepted = if (variant != null && selected != null) {
            val bitmap = bitmaps[selected] ?: image(EpubImageReference.Archive(selected), readArchive, target.width)
            val original = bitmaps[variant.originalPath]
            // 自动推断的窄版须与封面相符，作者显式指定的全屏页仍按声明选择。
            val rejected = variant.preferSlim && !chapter.spineProperties.fullScreen &&
                original != null && bitmap != null && !sameCoverArtwork(original, bitmap)
            if (!rejected && bitmap != null) bitmaps[selected] = bitmap
            variant.takeUnless { rejected }
        } else variant
        context.ensureActive()
        scope.coroutineContext.ensureActive()
        return ReaderPreparedImages(bitmaps, metadata, accepted)
    }

    private fun fullPageTarget(
        chapter: EpubChapter, styled: StyledChapter, viewport: IntSize, devicePixelRatio: Float, paper: Rect?,
    ): FullPageTarget? {
        if (!sources.allowArchive) return null
        val decision = decideFullPageImage(chapter, styled.root, viewport.width) ?: return null
        val attrs = decision.image.attributes
        val path = attrs["src"] ?: attrs["xlink:href"] ?: attrs["href"] ?: attrs["data"] ?: return null
        val archive = resolveEpubImageForDisplay(chapter.path, path, chapter.resourcePaths)
            as? EpubImageReference.Archive ?: return null
        val paperWidth = paper?.width?.takeIf { decision.mode.standalone }
        val width = sampleFullPage?.let {
            ceil((paperWidth ?: viewport.width.toFloat()) * devicePixelRatio).toInt().coerceAtLeast(1)
        }
        return FullPageTarget(archive.key, decision, width)
    }

    /** 普通正文按显示框延迟解码，整页图在分页前准备，避免把待解码图片误判为缺图。 */
    suspend fun prepareForDisplayBoxes(
        chapter: EpubChapter,
        styled: StyledChapter,
        viewport: IntSize,
        owner: ReaderImageOwnership.Lease? = null,
        devicePixelRatio: Float = 1f,
        probeArchive: suspend (String) -> EpubImageMetadata,
        deferBodyRead: Boolean = false,
        paper: Rect? = null,
        readArchive: suspend (String) -> ByteArray?,
    ): ReaderPageImagePreparation {
        val context = currentCoroutineContext()
        val sampler = sampleImage
        val planned = owner != null && policy.options?.decoder?.plan != null
        if (sampler == null && !planned) return ReaderPageImagePreparation(
            prepareWithMetadata(chapter, styled, viewport, devicePixelRatio, probeArchive, paper, readArchive))
        val ordinary = chapter.layoutExtension.layout == EpubLayoutType.Reflow &&
            !chapter.spineProperties.fullScreen && !chapter.spineProperties.fitWindow &&
            decideFullPageImage(chapter, styled.root, viewport.width) == null
        val usages = if (ordinary) displayBoxImageUsages(
            chapter.path, styled.root, context, styled.resourcePaths, sampleGalleries = owner != null && planImageDecode != null,
        )?.filter { allowed(it.reference) } else null
        if (usages == null) return ReaderPageImagePreparation(
            prepareWithMetadata(chapter, styled, viewport, devicePixelRatio, probeArchive, paper, readArchive))
        val metadata = linkedMapOf<String, EpubImageMetadata>()
        for (usage in usages) {
            context.ensureActive()
            if (usage.reference is EpubImageReference.Archive) {
                val facts = probeArchive(usage.reference.key)
                metadata[usage.reference.key] = facts
                if (facts.entryExists == true) metadata[facts.sourceKey] = facts
            }
        }
        val prepared = prepareDisplaySources(usages, metadata, owner, readArchive, deferBodyRead)
        for (source in prepared) source.intrinsicMetadata?.let { metadata[it.sourceKey] = it }
        var delivered = false
        try {
            val originals = linkedMapOf<String, ImageBitmap>()
            for (source in prepared) for (key in source.keys) source.bitmap?.let { originals[key] = it }
            context.ensureActive()
            scope.coroutineContext.ensureActive()
            val binding = ReaderDisplayBoxImages(prepared.mapNotNull { it.body }, ownership::availablePixelBytes, nativeSampling) { source, width ->
                val controlled = owner != null && planImageDecode != null
                val request = if (controlled) readerImageDecodeRequest(source.intrinsicSize, width, nativeSampling) else null
                if (source.encoded == null || controlled && request == null) null else {
                    sharedImage(ImageDecodeKey(source.key, width, controlled), owner, source.encoded,
                        decodeRequest = request) { pin, task ->
                        pin?.bytes?.let { bytes ->
                            if (request == null) decode(bytes, targetWidth = width) { sampler?.invoke(it, width) }
                            else decodePlanned(bytes, width, request, task)
                        }
                    }
                }
            }
            return ReaderPageImagePreparation(ReaderPreparedImages(originals, metadata, null), binding).also { delivered = true }
        } finally {
            if (!delivered) for (source in prepared) source.body?.encoded?.close()
        }
    }

    private suspend fun prepareDisplaySources(
        usages: List<ReaderImageUsage>,
        metadata: Map<String, EpubImageMetadata>,
        owner: ReaderImageOwnership.Lease?,
        readArchive: suspend (String) -> ByteArray?,
        deferBodyRead: Boolean,
    ): List<DisplaySource> {
        val completed = MutableStateFlow<List<DisplaySource>>(emptyList())
        var delivered = false
        try {
            val result = coroutineScope {
                val context = currentCoroutineContext()
                val groups = linkedMapOf<String, MutableList<ReaderImageUsage>>()
                for (usage in usages) {
                    context.ensureActive()
                    val facts = metadata[usage.reference.key]
                    val key = facts?.takeIf { it.entryExists == true }?.sourceKey ?: usage.reference.key
                    groups.getOrPut(key) { mutableListOf() }.add(usage)
                }
                groups.map { (key, group) ->
                    context.ensureActive()
                    async {
                        prepareDisplaySource(key, group, metadata, owner, readArchive, deferBodyRead).also { source ->
                            completed.update { it + source }
                        }
                    }
                }.awaitAll().also { context.ensureActive() }
            }
            delivered = true
            return result
        } finally {
            // 等结构化子任务退出后，归还成功但未交付的同胞，不能依赖结果列表或 GC。
            if (!delivered) for (source in completed.value) source.body?.encoded?.close()
        }
    }

    private suspend fun prepareDisplaySource(
        key: String,
        usages: List<ReaderImageUsage>,
        metadata: Map<String, EpubImageMetadata>,
        owner: ReaderImageOwnership.Lease?,
        readArchive: suspend (String) -> ByteArray?,
        deferBodyRead: Boolean,
    ): DisplaySource {
        val context = currentCoroutineContext()
        context.ensureActive()
        val reference = usages.first().reference
        val keys = (usages.map { it.reference.key } + key).distinct()
        val facts = metadata[reference.key]
        val intrinsic = facts?.takeIf { it.entryExists == true && it.headerReadable == true }?.intrinsicSize
            ?.takeIf { it.width > 0 && it.height > 0 }
        if (reference is EpubImageReference.Inline && owner != null && planImageDecode != null) {
            return prepareInlineDisplaySource(key, keys, usages, owner)
        }
        if (reference !is EpubImageReference.Archive) {
            return DisplaySource(keys, image(reference, readArchive), null)
        }
        val controlled = owner != null && planImageDecode != null
        if (intrinsic == null) {
            if (!controlled) return DisplaySource(keys, image(reference, readArchive), null)
            return prepareUnknownArchiveDisplaySource(key, keys, usages, facts, checkNotNull(owner), readArchive)
        }
        val request = if (controlled) readerImageDecodeRequest(intrinsic, null) else null
        if (usages.none { it.body }) {
            if (controlled && request == null) return DisplaySource(keys, null, null)
            val bitmap = sharedImage(ImageDecodeKey(if (owner == null) reference.key else key, pixelPlanned = controlled), owner,
                reserveEncoded = { reserveEncodedArchive(facts?.uncompressedBytes) }, decodeRequest = request) { pin, task ->
                val bytes = readArchive(key)
                if (bytes == null || pin?.accept(bytes) != true) null
                else if (request == null) decode(bytes) else decodePlanned(bytes, null, request, task)
            }
            return DisplaySource(keys, bitmap, null)
        }
        if (deferBodyRead && usages.none { it.decoration }) {
            return DisplaySource(keys, null, ReaderDisplayBoxSource(key, keys, null, intrinsic, null) {
                readEncodedArchive(key, facts?.uncompressedBytes, readArchive)
            })
        }
        // 同章规范源只读取一次；正文采样与原图装饰复用这份字节，不复用尺寸身份。
        val encoded = readEncodedArchive(key, facts?.uncompressedBytes, readArchive)
        var delivered = false
        try {
            context.ensureActive()
            val original = if (encoded != null && usages.any { it.decoration } && (!controlled || request != null)) {
                sharedImage(ImageDecodeKey(key, pixelPlanned = controlled), owner, encoded, decodeRequest = request) { pin, task ->
                    pin?.bytes?.let { if (request == null) decode(it) else decodePlanned(it, null, request, task) }
                }
            } else null
            return DisplaySource(keys, original, ReaderDisplayBoxSource(key, keys, encoded, intrinsic, original))
                .also { delivered = true }
        } finally { if (!delivered) encoded?.close() }
    }

    /** 受控显示盒图片若 EPUB 头信息不可用，也须先取得 planner bounds 再申请像素预算。 */
    private suspend fun prepareUnknownArchiveDisplaySource(
        key: String,
        keys: List<String>,
        usages: List<ReaderImageUsage>,
        facts: EpubImageMetadata?,
        owner: ReaderImageOwnership.Lease,
        readArchive: suspend (String) -> ByteArray?,
    ): DisplaySource {
        val encoded = readEncodedArchive(key, facts?.uncompressedBytes, readArchive)
            ?: return DisplaySource(keys, null, null)
        var delivered = false
        try {
            val bytes = encoded.bytes ?: return DisplaySource(keys, null, null)
            val bounds = try {
                planImage(bytes, null)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            } ?: return DisplaySource(keys, null, null)
            currentCoroutineContext().ensureActive()
            val request = readerImageDecodeRequest(bounds.sourceSize, null) ?: return DisplaySource(keys, null, null)
            if (bounds.outputSize != request.outputSize || bounds.peakEstimatedPixelBytes !in 1L..request.peakEstimatedPixelBytes) {
                return DisplaySource(keys, null, null)
            }
            val intrinsic = bounds.sourceSize
            val intrinsicMetadata = facts?.copy(headerReadable = true, intrinsicSize = intrinsic)
                ?: EpubImageMetadata(key, entryExists = true, headerReadable = true, intrinsicSize = intrinsic)
            if (usages.none { it.body }) {
                val bitmap = sharedImage(ImageDecodeKey(key, pixelPlanned = true), owner, encoded, decodeRequest = request) { pin, task ->
                    pin?.bytes?.let { decodePlanned(it, null, request, task) }
                }
                return DisplaySource(keys, bitmap, null, intrinsicMetadata)
            }
            val original = if (usages.any { it.decoration }) {
                sharedImage(ImageDecodeKey(key, pixelPlanned = true), owner, encoded, decodeRequest = request) { pin, task ->
                    pin?.bytes?.let { decodePlanned(it, null, request, task) }
                }
            } else null
            return DisplaySource(keys, original, ReaderDisplayBoxSource(key, keys, encoded, intrinsic, original), intrinsicMetadata)
                .also { delivered = true }
        } finally {
            if (!delivered) encoded.close()
        }
    }

    /** 正文data URI没有Archive头元数据；用无分配bounds计划取得几何，再交给同一像素账本。 */
    private suspend fun prepareInlineDisplaySource(
        key: String,
        keys: List<String>,
        usages: List<ReaderImageUsage>,
        owner: ReaderImageOwnership.Lease,
    ): DisplaySource {
        val encoded = when (val read = readEncodedInline(key)) {
            is InlineEncodedRead.Accepted -> read.hold
            is InlineEncodedRead.BudgetRejected -> {
                val context = currentCoroutineContext()
                val intrinsic = inlineHeaderProbePermit.withPermit {
                    context.ensureActive()
                    read.image.readIntrinsicSize { context.ensureActive() }.also { context.ensureActive() }
                } ?: return DisplaySource(keys, null, null)
                return DisplaySource(keys, null, null,
                    EpubImageMetadata(key, entryExists = null, headerReadable = true, intrinsicSize = intrinsic))
            }
            InlineEncodedRead.Invalid -> return DisplaySource(keys, null, null)
        }
        var delivered = false
        try {
            val bytes = encoded.bytes ?: return DisplaySource(keys, null, null)
            val bounds = try {
                planImage(bytes, null)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            } ?: return DisplaySource(keys, null, null)
            currentCoroutineContext().ensureActive()
            val request = readerImageDecodeRequest(bounds.sourceSize, null) ?: return DisplaySource(keys, null, null)
            if (bounds.outputSize != request.outputSize || bounds.peakEstimatedPixelBytes !in 1L..request.peakEstimatedPixelBytes) {
                return DisplaySource(keys, null, null)
            }
            if (usages.none { it.body }) {
                val bitmap = sharedImage(ImageDecodeKey(key, pixelPlanned = true), owner, encoded,
                    decodeRequest = request) { pin, task ->
                    pin?.bytes?.let { decodePlanned(it, null, request, task) }
                }
                return DisplaySource(keys, bitmap, null,
                    EpubImageMetadata(key, entryExists = null, headerReadable = true, intrinsicSize = bounds.sourceSize))
            }
            val original = if (usages.any { it.decoration }) {
                sharedImage(ImageDecodeKey(key, pixelPlanned = true), owner, encoded, decodeRequest = request) { pin, task ->
                    pin?.bytes?.let { decodePlanned(it, null, request, task) }
                }
            } else null
            return DisplaySource(keys, original, ReaderDisplayBoxSource(key, keys, encoded, bounds.sourceSize, original),
                EpubImageMetadata(key, entryExists = null, headerReadable = true, intrinsicSize = bounds.sourceSize))
                .also { delivered = true }
        } finally { if (!delivered) encoded.close() }
    }

    private suspend fun readEncodedInline(reference: String): InlineEncodedRead {
        currentCoroutineContext().ensureActive()
        scope.coroutineContext.ensureActive()
        val image = parseEpubDataImage(reference, policy.maxImageBytes) ?: return InlineEncodedRead.Invalid
        val hold = inlineEncodedBudget.reserve(image.size.toLong())
            ?: return InlineEncodedRead.BudgetRejected(image)
        var delivered = false
        try {
            val bytes = image.decode()
            currentCoroutineContext().ensureActive()
            if (bytes.size != image.size || !hold.accept(bytes)) return InlineEncodedRead.Invalid
            return InlineEncodedRead.Accepted(hold).also { delivered = true }
        } finally { if (!delivered) hold.close() }
    }

    private suspend fun readEncodedArchive(
        key: String, size: Long?, readArchive: suspend (String) -> ByteArray?,
    ): ReaderEncodedImageBudget.Hold? {
        currentCoroutineContext().ensureActive()
        scope.coroutineContext.ensureActive()
        val hold = reserveEncodedArchive(size) ?: return null
        var delivered = false
        try {
            val bytes = readArchive(key) ?: return null
            currentCoroutineContext().ensureActive()
            if (!hold.accept(bytes)) return null
            return hold.also { delivered = true }
        } finally { if (!delivered) hold.close() }
    }

    /** 调用方已选择实际归档键；读取结果随同一个共享任务发布给全部等待者。 */
    internal suspend fun footnoteCandidateImage(
        path: String,
        owner: ReaderImageOwnership.Lease,
        metadata: EpubImageMetadata?,
        byteLimit: Int,
        readArchive: suspend (String) -> ReaderImageReadResult,
    ): ReaderImageResult {
        currentCoroutineContext().ensureActive()
        if (metadata?.entryExists == false) return ReaderImageResult.Settled(null)
        val key = metadata?.takeIf { it.entryExists == true }?.sourceKey ?: path
        val intrinsic = metadata?.takeIf { it.entryExists == true && it.headerReadable == true }?.intrinsicSize
            ?.takeIf { it.width > 0 && it.height > 0 }
        val controlled = planImageDecode != null && intrinsic != null
        val request = if (controlled) readerImageDecodeRequest(checkNotNull(intrinsic), null) else null
        if (controlled && request == null) return ReaderImageResult.Settled(null)
        return sharedImageResult(ImageDecodeKey(key, pixelPlanned = controlled, purpose = ReaderImagePurpose.Footnote), owner,
            reserveEncoded = { reserveEncodedArchive(metadata?.uncompressedBytes, byteLimit) }, decodeRequest = request) { pin, task ->
            currentCoroutineContext().ensureActive()
            val result = try { readArchive(key) } catch (_: IOException) { ReaderImageReadResult.Unreadable }
            currentCoroutineContext().ensureActive()
            when (result) {
                ReaderImageReadResult.Unreadable -> ReaderImageResult.Unreadable
                ReaderImageReadResult.Rejected -> ReaderImageResult.Settled(null)
                is ReaderImageReadResult.Bytes -> ReaderImageResult.Settled(
                    if (pin?.accept(result.value) != true) null
                    else if (request == null) decode(result.value, byteLimit)
                    else decodePlanned(result.value, null, request, task, byteLimit),
                )
            }
        }
    }

    private fun reserveEncodedArchive(size: Long?, byteLimit: Int = policy.maxImageBytes): ReaderEncodedImageBudget.Hold? {
        val reservationSize = size ?: byteLimit.toLong()
        return if (reservationSize in 1L..byteLimit.toLong()) archiveEncodedBudget.reserve(reservationSize) else null
    }

    private fun fullscreenVariant(
        chapter: EpubChapter, target: FullPageTarget, viewport: IntSize, metadata: Map<String, EpubImageMetadata>, paper: Rect?,
    ): FullscreenImageVariant? {
        val original = metadata[target.key] ?: return null
        if (original.entryExists == null ||
            target.decision.mode == FullPageImageDecisionMode.FixedLayout && original.entryExists != true) return null
        if (target.decision.mode == FullPageImageDecisionMode.FloatingCover &&
            original.intrinsicSize?.let { target.decision.acceptsCoverSize(it, chapter) } == false
        ) return null
        if (target.decision.mode == FullPageImageDecisionMode.AutomaticVariant) {
            val size = original.intrinsicSize ?: return null
            if (size.width > size.height) return null
        }
        val originalKey = if (original.entryExists == true) original.sourceKey else target.key
        return fullscreenImageVariant(chapter, target.decision, originalKey, viewport, paper)
    }

    private suspend fun image(
        reference: EpubImageReference, readArchive: suspend (String) -> ByteArray?, width: Int? = null,
    ): ImageBitmap? = sharedImage(ImageDecodeKey(reference.key, width)) { _, _ ->
        if (width == null) return@sharedImage load(reference, readArchive)
        val bytes = readArchive(reference.key) ?: return@sharedImage null
        decode(bytes, targetWidth = width) { sampleFullPage?.invoke(it, width) ?: decodeImage(it) }
    }

    private suspend fun sharedImage(
        key: ImageDecodeKey,
        owner: ReaderImageOwnership.Lease? = null,
        encoded: ReaderEncodedImageBudget.Hold? = null,
        reserveEncoded: (() -> ReaderEncodedImageBudget.Hold?)? = null,
        decodeRequest: ReaderImageDecodeRequest? = null,
        load: suspend (ReaderEncodedImageBudget.Hold?, ReaderImageOwnership.Task) -> ImageBitmap?,
    ): ImageBitmap? = (sharedImageResult(key, owner, encoded, reserveEncoded, decodeRequest) { pin, task ->
        ReaderImageResult.Settled(load(pin, task))
    } as? ReaderImageResult.Settled)?.bitmap

    private suspend fun sharedImageResult(
        key: ImageDecodeKey,
        owner: ReaderImageOwnership.Lease? = null,
        encoded: ReaderEncodedImageBudget.Hold? = null,
        reserveEncoded: (() -> ReaderEncodedImageBudget.Hold?)? = null,
        decodeRequest: ReaderImageDecodeRequest? = null,
        load: suspend (ReaderEncodedImageBudget.Hold?, ReaderImageOwnership.Task) -> ReaderImageResult,
    ): ReaderImageResult {
        var reservation: ReaderEncodedImageBudget.Hold? = null
        try {
            while (true) {
                val request = acquireFlight(key, owner, encoded ?: reservation, reserveEncoded, decodeRequest, load)
                request.reservation?.let { reservation = it }
                // 新任务已取得独立 pin，或本轮命中共享；不再由请求方占着预留。
                if (request.retiring == null) { reservation?.close(); reservation = null }
                try {
                    request.bitmap?.let { currentCoroutineContext().ensureActive(); return ReaderImageResult.Settled(it) }
                    if (request.retiring != null) {
                        request.retiring.join()
                        currentCoroutineContext().ensureActive()
                        continue
                    }
                    val acquired = request.flight ?: return ReaderImageResult.Settled(null)
                    try { return acquired.result.await().also { currentCoroutineContext().ensureActive() } }
                    finally { releaseFlight(key, acquired) }
                } finally { if (owner != null) ownership.finishRequest(owner, key) }
            }
        } finally { reservation?.close() }
    }

    private suspend fun acquireFlight(
        key: ImageDecodeKey, owner: ReaderImageOwnership.Lease?, encoded: ReaderEncodedImageBudget.Hold?,
        reserveEncoded: (() -> ReaderEncodedImageBudget.Hold?)?,
        decodeRequest: ReaderImageDecodeRequest?,
        load: suspend (ReaderEncodedImageBudget.Hold?, ReaderImageOwnership.Task) -> ReaderImageResult,
    ): ImageRequest = gate.withLock {
        scope.coroutineContext.ensureActive()
        val cached = owner?.let { ownership.request(it, key) }
        if (cached != null) return@withLock ImageRequest(bitmap = cached)
        var previous = flights[key]
        if (previous != null && previous.waiters == 0 && previous.result.isCancelled && previous.result.isCompleted) {
            if (flights[key] === previous) flights.remove(key)
            previous = null
        }
        val retiring = previous?.result?.takeIf { (owner != null || reserveEncoded != null) && it.isCancelled && !it.isCompleted }
        // 新契约不排队等已取消的同身份任务；旧任务的额度仍由真实完成回调归还。
        if (key.pixelPlanned && previous?.result?.isCancelled == true) return@withLock ImageRequest()
        // 有效共享不分配；新分配必须在 retiring.join 和 decoder 许可等待前真实预留。
        val reservation = if (encoded == null && reserveEncoded != null && (previous == null || retiring != null)) {
            reserveEncoded() ?: return@withLock ImageRequest()
        } else null
        if (retiring != null) {
            return@withLock ImageRequest(retiring = retiring, reservation = reservation)
        }
        val flight = (previous ?: run {
            val started = startFlight(key, owner != null, encoded ?: reservation, decodeRequest, load)
                ?: return@withLock ImageRequest(reservation = reservation)
            flights[key] = started
            started
        }).also {
            it.waiters++
            if (owner != null) it.owned = true
        }
        ImageRequest(flight = flight, reservation = reservation)
    }

    private fun startFlight(
        key: ImageDecodeKey, owned: Boolean, encoded: ReaderEncodedImageBudget.Hold?,
        decodeRequest: ReaderImageDecodeRequest?,
        load: suspend (ReaderEncodedImageBudget.Hold?, ReaderImageOwnership.Task) -> ReaderImageResult,
    ): ImageFlight? {
        lateinit var flight: ImageFlight
        check(key.pixelPlanned == (decodeRequest != null))
        val task = ownership.taskStarted(key, decodeRequest?.peakEstimatedPixelBytes) ?: return null
        var pin: ReaderEncodedImageBudget.Hold? = null
        var result: Deferred<ReaderImageResult>? = null
        var installed = false
        try {
            pin = encoded?.pin()
            val taskPin = pin
            val deferred = scope.async(start = CoroutineStart.LAZY) {
                try {
                    val outcome = permits.withPermit {
                        if (encoded == null || taskPin != null) load(taskPin, task) else ReaderImageResult.Settled(null)
                    }
                    gate.withLock {
                        // 旧无owner请求不覆盖同key仍活跃的完成态；只在状态锁内决定归属。
                        val bitmap = (outcome as? ReaderImageResult.Settled)?.bitmap
                        if (flight.owned && bitmap != null) ownership.complete(key, bitmap)
                    }
                    outcome
                } finally {
                    withContext(NonCancellable) {
                        gate.withLock {
                            if (flight.waiters == 0 && flights[key] === flight) flights.remove(key)
                        }
                    }
                }
            }
            result = deferred
            flight = ImageFlight(deferred, task, owned = owned)
            val cleanup = completionCleanup(key, flight)
            // 包括未首恢复取消；caller/owner/桥取消不能提前归还原字节或像素预留。
            deferred.invokeOnCompletion { taskPin?.close(); ownership.taskStopped(task); cleanup.start() }
            installed = true
            return flight
        } finally {
            if (!installed) { result?.cancel(); pin?.close(); ownership.taskStopped(task) }
        }
    }

    /** 完成处理也覆盖主体从未进入；cancel可能在gate内同步回调，只派发，不阻塞取锁。 */
    private fun completionCleanup(key: ImageDecodeKey, flight: ImageFlight): Job {
        val cleanup = scope.launch(NonCancellable, start = CoroutineStart.LAZY) {
            gate.withLock {
                if (flight.waiters == 0 && flights[key] === flight) flights.remove(key)
            }
        }
        // 预先登记，避免资源Job已经结束、完成回调尚未派发清理时awaitClosed漏等。
        completionJobs.update { it + cleanup }
        cleanup.invokeOnCompletion { completionJobs.update { jobs -> jobs - cleanup } }
        return cleanup
    }

    private suspend fun releaseFlight(key: ImageDecodeKey, flight: ImageFlight) = withContext(NonCancellable) {
        gate.withLock {
            if (--flight.waiters == 0) {
                // 有owner的旧任务仍占着变体身份，直到同步回调实际退出；新请求在锁外等候。
                if ((!flight.owned || flight.result.isCompleted) && flights[key] === flight) flights.remove(key)
                ownership.taskRetiring(flight.task)
                flight.result.cancel()
            }
        }
    }

    private suspend fun load(reference: EpubImageReference, readArchive: suspend (String) -> ByteArray?): ImageBitmap? {
        if (reference is EpubImageReference.Archive) {
            val bytes = readArchive(reference.key) ?: return null
            return decode(bytes)
        }
        if (reference is EpubImageReference.Inline) {
            currentCoroutineContext().ensureActive()
            val bytes = decodeEpubDataImage(reference.key, policy.maxImageBytes) ?: return null
            return decode(bytes)
        }
        cache?.read(reference.key)?.let { bytes ->
            decode(bytes)?.let { return it }
            if (sources.remote == EpubRemoteMode.Online) cache.remove(reference.key)
        }
        if (sources.remote != EpubRemoteMode.Online) return null
        val bytes = loadRemote(reference.key) ?: return null
        val bitmap = decode(bytes) ?: return null
        currentCoroutineContext().ensureActive()
        if (bytes.size <= policy.maxCacheBytes) cache?.write(reference.key, bytes)
        currentCoroutineContext().ensureActive()
        return bitmap
    }

    private suspend fun loadRemote(url: String): ByteArray? {
        val loader = sources.loadRemote ?: return fetchReaderImage(url, policy)
        val request = EpubRemoteImageRequest(url, checkNotNull(policy.options).limits)
        return try {
            withTimeoutOrNull(policy.timeoutMillis) { loader(request) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    // 宿主显式替换解码器时，空值也由宿主决定，不能绕过它重新解码。
    private fun svgPlan(bytes: ByteArray, width: Int?) =
        if (policy.options?.decoder == null) planSvgImage(bytes, width, nativeSampling) else null

    private fun planImage(bytes: ByteArray, width: Int?) =
        svgPlan(bytes, width) ?: planImageDecode?.invoke(bytes, width)

    private suspend fun decode(
        bytes: ByteArray, byteLimit: Int = policy.maxImageBytes, targetWidth: Int? = null,
        decoder: (ByteArray) -> ImageBitmap? = decodeImage,
    ): ImageBitmap? {
        if (bytes.isEmpty() || bytes.size > byteLimit) return null
        currentCoroutineContext().ensureActive()
        val bitmap = try {
            val svg = svgPlan(bytes, targetWidth)
            if (svg == null) decoder(bytes)
            else if (svg.peakEstimatedPixelBytes <= policy.maxEstimatedPixelBytes) svg.decode(bytes)
            else null
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        currentCoroutineContext().ensureActive()
        return bitmap?.takeIf { it.width > 0 && it.height > 0 }
    }

    private suspend fun decodePlanned(
        bytes: ByteArray, targetWidth: Int?, request: ReaderImageDecodeRequest, task: ReaderImageOwnership.Task,
        byteLimit: Int = policy.maxImageBytes,
    ): ImageBitmap? {
        if (bytes.isEmpty() || bytes.size > byteLimit) return null
        currentCoroutineContext().ensureActive()
        val bitmap = try {
            val plan = planImage(bytes, targetWidth) ?: return null
            if (plan.sourceSize != request.expectedSourceSize || plan.outputSize != request.outputSize ||
                plan.peakEstimatedPixelBytes !in 1L..request.peakEstimatedPixelBytes) return null
            plan.decode(bytes)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        } ?: return null
        // 坏输出不发布、不扩容补账；原峰值保持到真实完成。合法目标先同步转账。
        if (IntSize(bitmap.width, bitmap.height) != request.outputSize) return null
        ownership.recordDecoded(task, bitmap)
        currentCoroutineContext().ensureActive()
        return bitmap
    }

    fun close() {
        ownership.closing()
        scope.cancel()
    }

    /** 调用前先结束章节任务并close；不持有ZIP worker或gate等待非协作decoder。 */
    suspend fun awaitClosed() {
        val job = checkNotNull(scope.coroutineContext[Job])
        check(job.isCancelled) { "等待图片停止前必须先关闭准备器" }
        job.join()
        completionJobs.first { it.isEmpty() }
        gate.withLock { flights.clear() }
    }
}

private class ImageFlight(
    val result: Deferred<ReaderImageResult>,
    val task: ReaderImageOwnership.Task,
    var waiters: Int = 0,
    var owned: Boolean = false,
)
private typealias ImageDecodeKey = ReaderImageDecodeKey
private data class ImageRequest(
    val bitmap: ImageBitmap? = null,
    val flight: ImageFlight? = null,
    val retiring: Deferred<ReaderImageResult>? = null,
    val reservation: ReaderEncodedImageBudget.Hold? = null,
)
private sealed interface InlineEncodedRead {
    data class Accepted(val hold: ReaderEncodedImageBudget.Hold) : InlineEncodedRead
    data class BudgetRejected(val image: ValidatedEpubDataImage) : InlineEncodedRead
    data object Invalid : InlineEncodedRead
}
private data class DisplaySource(
    val keys: List<String>,
    val bitmap: ImageBitmap?,
    val body: ReaderDisplayBoxSource?,
    val intrinsicMetadata: EpubImageMetadata? = null,
)

private fun imageReferences(
    chapterPath: String,
    chapter: StyledChapter,
    context: CoroutineContext,
): List<EpubImageReference> {
    val references = linkedMapOf<String, EpubImageReference>()
    fun add(reference: String?, decoration: Boolean = false, pageBackground: Boolean = false) {
        context.ensureActive()
        val base = if (decoration && !pageBackground && chapter.resourcePaths != null) "" else chapterPath
        val resolved = reference?.let { resolveEpubImageForDisplay(base, it, chapter.resourcePaths) }
        context.ensureActive()
        if (resolved != null) references[resolved.key] = resolved
        context.ensureActive()
    }
    val pageRoot = chapter.root.authorPageBackgroundRoot { context.ensureActive() }
    fun visit(node: StyledElement) {
        context.ensureActive()
        if (node.style.display == CssDisplay.None) return
        val objectImage = node.tag == "object" && node.attributes["data"]?.isNotBlank() == true
        context.ensureActive()
        if (node.tag == "img" || node.tag == "image" || objectImage) {
            val href = node.attributes["src"] ?: node.attributes["xlink:href"] ?: node.attributes["href"]
                ?: if (node.tag == "object") node.attributes["data"] else null
            add(href)
        }
        for (layer in node.style.backgroundLayers) {
            if (layer.url != null) add(layer.url, decoration = true, pageBackground = node === pageRoot)
        }
        add(node.style.borderImage?.url, decoration = true)
        if (!objectImage) {
            // 文本与隐藏节点也逐个检查，避免先过滤完整个巨大子列表。
            val children = node.children.iterator()
            while (children.hasNext()) {
                context.ensureActive()
                val child = children.next()
                context.ensureActive()
                if (child is StyledElement) visit(child)
            }
        }
        context.ensureActive()
    }
    visit(chapter.root)
    val snapshot = ArrayList<EpubImageReference>(references.size)
    for (reference in references.values) {
        context.ensureActive()
        snapshot.add(reference)
    }
    context.ensureActive()
    return snapshot
}

/** 只缓存成功解码的远程原字节；按落盘修改时间淘汰，不额外常驻解码图。 */
private class ReaderImageDiskCache(
    private val directory: Path,
    private val files: FileSystem,
    private val policy: ReaderImagePolicy,
) {
    private val gate = Mutex()

    suspend fun read(key: String): ByteArray? = gate.withLock {
        try {
            val path = path(key)
            val metadata = files.metadataOrNull(path) ?: return@withLock null
            val size = metadata.size ?: return@withLock null
            if (!metadata.isRegularFile || size !in 1L..policy.maxImageBytes.toLong()) {
                if (policy.options?.sources?.remote != EpubRemoteMode.CacheOnly) files.delete(path, mustExist = false)
                return@withLock null
            }
            files.read(path) { if (request(policy.maxImageBytes.toLong() + 1)) null else readByteArray() }
        } catch (_: IOException) {
            null
        }
    }

    suspend fun remove(key: String) = gate.withLock {
        try { files.delete(path(key), mustExist = false) } catch (_: IOException) { /* 缓存不可写不影响重试。 */ }
    }

    suspend fun write(key: String, bytes: ByteArray) = gate.withLock {
        val temporary = directory / "${key.encodeUtf8().sha256().hex()}.${Random.nextLong().toString(16)}.part"
        try {
            currentCoroutineContext().ensureActive()
            files.createDirectories(directory)
            files.write(temporary) { write(bytes) }
            currentCoroutineContext().ensureActive()
            files.atomicMove(temporary, path(key))
            prune()
        } catch (_: IOException) {
            // 离线目录、只读目录或缓存写入失败不改变本次已解码结果。
        } finally {
            try { files.delete(temporary, mustExist = false) } catch (_: IOException) { /* 尽力清理本次临时文件。 */ }
        }
    }

    private fun path(key: String): Path = directory / "${key.encodeUtf8().sha256().hex()}.image"

    private fun prune() {
        val entries = files.list(directory).filter { it.name.endsWith(".image") }.mapNotNull { path ->
            files.metadataOrNull(path)?.takeIf { it.isRegularFile }?.let { path to it }
        }.sortedBy { it.second.lastModifiedAtMillis ?: 0L }
        var bytes = entries.sumOf { it.second.size ?: 0L }
        var count = entries.size
        for ((path, metadata) in entries) {
            if (bytes <= policy.maxCacheBytes && count <= policy.maxCacheEntries) break
            files.delete(path, mustExist = false)
            bytes -= metadata.size ?: 0L
            count--
        }
    }
}

/** 用等比例位置的缩略图比较空间色差，避免将整张封面读回内存。允许轻微重采样和压缩偏色。 */
private fun sameCoverArtwork(original: ImageBitmap, candidate: ImageBitmap): Boolean {
    if (original === candidate) return true
    val side = 12
    fun sample(image: ImageBitmap): IntArray {
        val small = ImageBitmap(side, side)
        Canvas(small).drawImageRect(image, IntOffset.Zero, IntSize(image.width, image.height),
            IntOffset.Zero, IntSize(side, side), Paint())
        return IntArray(side * side).also { small.readPixels(it) }
    }
    val a = sample(original)
    val b = sample(candidate)
    fun channel(value: Int, shift: Int) = value ushr shift and 255
    val difference = a.indices.sumOf { i ->
        (0..24 step 8).maxOf { shift -> abs(channel(a[i], shift) - channel(b[i], shift)) }
    }
    return difference <= 32 * a.size
}
