package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.concurrent.ReaderLock
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.hasCssToken
import dev.composeepub.demo.epub.EpubImageReference
import dev.composeepub.demo.epub.EpubResourcePaths
import dev.composeepub.demo.epub.resolveEpubImageForDisplay
import dev.composeepub.demo.layout.authorPageBackgroundRoot
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.samplingWidth
import dev.composeepub.demo.layout.withImages
import kotlin.coroutines.CoroutineContext
import kotlin.math.ceil
import kotlin.math.sqrt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 只归本次分页桥；不进入章节 Ready、页面或绘制回调。 */
internal data class ReaderPageImagePreparation(
    val images: ReaderPreparedImages,
    val displayBoxes: ReaderDisplayBoxImages? = null,
)

internal class ReaderDisplayBoxSource(
    val key: String,
    val aliases: List<String>,
    encoded: ReaderEncodedImageBudget.Hold?,
    val intrinsicSize: IntSize,
    val original: ImageBitmap?,
    private val lazyEncoded: (suspend () -> ReaderEncodedImageBudget.Hold?)? = null,
) {
    private val state = ReaderLock()
    private val load = Mutex()
    private var loaded = encoded != null || lazyEncoded == null
    private var closed = false
    var encoded: ReaderEncodedImageBudget.Hold? = encoded
        private set

    suspend fun ensureLoaded(): ReaderEncodedImageBudget.Hold? = load.withLock {
        val read = state.withLock {
            if (closed || loaded) false else {
                loaded = true
                true
            }
        }
        if (!read) return@withLock state.withLock { if (closed) null else encoded }
        val hold = try {
            lazyEncoded?.invoke()
        } catch (error: Throwable) {
            state.withLock { loaded = false }
            throw error
        }
        state.withLock {
            if (closed) {
                hold?.close()
                null
            } else {
                encoded = hold
                hold
            }
        }
    }

    fun close() {
        val hold = state.withLock {
            closed = true
            loaded = true
            encoded.also { encoded = null }
        }
        hold?.close()
    }
}

internal data class ReaderImageUsage(
    val reference: EpubImageReference,
    val body: Boolean,
    val decoration: Boolean,
)

/** 有像素预算的会话可按画廊帧实际尺寸采样；旧采样器、竖排和变换保留原路径。 */
internal fun displayBoxImageUsages(
    chapterPath: String,
    root: StyledElement,
    context: CoroutineContext,
    resourcePaths: EpubResourcePaths? = null,
    sampleGalleries: Boolean = false,
): List<ReaderImageUsage>? {
    val usages = linkedMapOf<String, ReaderImageUsage>()
    fun add(value: String?, body: Boolean, pageBackground: Boolean = false) {
        context.ensureActive()
        val base = if (body || pageBackground || resourcePaths == null) chapterPath else ""
        val reference = value?.let { resolveEpubImageForDisplay(base, it, resourcePaths) } ?: return
        val previous = usages[reference.key]
        usages[reference.key] = ReaderImageUsage(reference,
            body || previous?.body == true, !body || previous?.decoration == true)
    }
    val pageRoot = root.authorPageBackgroundRoot { context.ensureActive() }
    fun visit(node: StyledElement): Boolean {
        context.ensureActive()
        if (node.style.display == CssDisplay.None) return true
        if (node.style.writingMode != CssWritingMode.HorizontalTb || node.style.transforms.isNotEmpty()) return false
        if (!sampleGalleries && node.attributes["class"].hasCssToken("duokan-image-gallery")) return false
        val objectImage = node.tag == "object" && node.attributes["data"]?.isNotBlank() == true
        if (node.tag == "img" || node.tag == "image" || objectImage) {
            add(node.attributes["src"] ?: node.attributes["xlink:href"] ?: node.attributes["href"]
                ?: if (objectImage) node.attributes["data"] else null, body = true)
        }
        for (layer in node.style.backgroundLayers) {
            if (layer.url != null) add(layer.url, body = false, pageBackground = node === pageRoot)
        }
        add(node.style.borderImage?.url, body = false)
        if (!objectImage) for (child in node.children) {
            context.ensureActive()
            if (child is StyledElement && !visit(child)) return false
        }
        return true
    }
    return if (visit(root)) usages.values.toList().also { context.ensureActive() } else null
}

/** 本批同源取最大目标；精确目标复用不改变原字节持有，也不建立空闲缓存。 */
internal class ReaderDisplayBoxImages(
    sources: List<ReaderDisplayBoxSource>,
    private val availablePixelBytes: () -> Long,
    private val nativeSampling: Boolean,
    private val decode: suspend (ReaderDisplayBoxSource, Int) -> ImageBitmap?,
) {
    private val sources = buildMap {
        for (source in sources) for (alias in source.aliases) put(alias, source)
    }.toMutableMap()
    private val variants = mutableMapOf<Pair<String, Int>, ImageBitmap?>()

    suspend fun bind(pages: List<ReaderPage>, devicePixelRatio: Float): List<ReaderPage> {
        val context = currentCoroutineContext()
        val targets = targets(pages, devicePixelRatio, context)
        if (targets.isEmpty()) return pages
        val bitmaps = linkedMapOf<String, ImageBitmap?>()
        for ((key, width) in targets) {
            context.ensureActive()
            val source = sources.getValue(key)
            val variant = source.key to width
            if (variant !in variants) {
                val original = source.original?.takeIf { width == source.intrinsicSize.width && it.width == width }
                if (original != null) variants[variant] = original
                else {
                    source.ensureLoaded()
                    context.ensureActive()
                    variants[variant] = decode(source, width)
                }
            }
            context.ensureActive()
            bitmaps[source.key] = variants[variant]
        }
        return pages.map { page -> bindPage(page, bitmaps, context) }.also { context.ensureActive() }
    }

    private fun targets(pages: List<ReaderPage>, ratio: Float, context: CoroutineContext): Map<String, Int> {
        val targets = linkedMapOf<String, Int>()
        val galleryTargets = linkedMapOf<String, Int>()
        fun visit(page: ReaderPage, scale: Float, widths: MutableMap<String, Int>) {
            context.ensureActive()
            for (image in page.images) {
                context.ensureActive()
                val source = sources[image.resourcePath] ?: continue
                val width = image.samplingWidth
                if (!width.isFinite() || width <= 0f) continue
                val target = ceil(width.toDouble() * scale).coerceIn(1.0, source.intrinsicSize.width.toDouble()).toInt()
                widths[source.key] = maxOf(widths[source.key] ?: 0, target)
            }
            for (gallery in page.galleries) for (frame in gallery.frames) {
                for (child in frame.pages) visit(child, scale * gallery.scale, galleryTargets)
            }
        }
        for (page in pages) visit(page, ratio, targets)
        if (galleryTargets.isEmpty()) return targets
        val scale = gallerySamplingScale(galleryTargets, context)
        for ((key, width) in galleryTargets) {
            targets[key] = maxOf(targets[key] ?: 1, (width * scale).toInt())
        }
        return targets
    }

    /** 各帧逐张解码、全部保留。先为最大中间图预留空间，再按同一比例缩小整组输出。 */
    private fun gallerySamplingScale(widths: Map<String, Int>, context: CoroutineContext): Double {
        val budget = availablePixelBytes()
        var retained = 0L
        var fits = true
        var largestTemporary = 0L
        var pixels = 0.0
        var rounding = 0L
        for ((key, width) in widths) {
            context.ensureActive()
            val size = sources.getValue(key).intrinsicSize
            val request = readerImageDecodeRequest(size, width, nativeSampling) ?: continue
            if (request.peakEstimatedPixelBytes > budget - retained) fits = false
            val output = readerRgbaEstimatedBytes(request.outputSize) ?: continue
            if (fits) retained += output
            // 整组再缩小时，原本直接命中的位图也可能需要二次缩放。
            val sampled = maxOf(output, request.peakEstimatedPixelBytes - output)
            largestTemporary = maxOf(largestTemporary, sampled / 4)
            pixels += width.toDouble() * width * size.height / size.width
            // 高度四舍五入且至少为一行，预留每图一行像素。
            rounding += width
        }
        val available = budget / 4 - largestTemporary
        if (fits || available <= 0) return 1.0
        return sqrt((available - rounding).coerceAtLeast(0L) / pixels)
    }

    private fun bindPage(page: ReaderPage, bitmaps: Map<String, ImageBitmap?>, context: CoroutineContext): ReaderPage {
        var changed = false
        val images = page.images.map { image ->
            context.ensureActive()
            val source = sources[image.resourcePath]
            if (source == null || source.key !in bitmaps || image.contentRect.width <= 0f || !image.contentRect.width.isFinite()) image
            else image.withSource(bitmap = bitmaps[source.key]).also { changed = true }
        }
        if (page.galleries.isEmpty()) return if (changed) page.withImages(images) else page
        val galleries = page.galleries.map { gallery ->
            gallery.copy(frames = gallery.frames.map { frame ->
                context.ensureActive()
                frame.copy(pages = frame.pages.map { bindPage(it, bitmaps, context) })
            })
        }
        return page.withImages(images, galleries)
    }

    fun clear() {
        for (source in sources.values) source.close()
        sources.clear()
        variants.clear()
    }
}
