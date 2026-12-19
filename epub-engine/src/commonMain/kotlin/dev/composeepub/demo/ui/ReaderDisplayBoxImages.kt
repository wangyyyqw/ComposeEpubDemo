package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.concurrent.ReaderLock
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.epub.EpubImageReference
import dev.composeepub.demo.epub.EpubResourcePaths
import dev.composeepub.demo.epub.resolveEpubImageForDisplay
import dev.composeepub.demo.layout.authorPageBackgroundRoot
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.withImages
import kotlin.coroutines.CoroutineContext
import kotlin.math.ceil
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

private val galleryClassSeparator = Regex("\\s+")

/** 遇到特殊绘制坐标则整章旧路；其余引用仍遵守隐藏子树和 object 叶规则。 */
internal fun displayBoxImageUsages(
    chapterPath: String,
    root: StyledElement,
    context: CoroutineContext,
    resourcePaths: EpubResourcePaths? = null,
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
        if (node.style.writingMode != CssWritingMode.HorizontalTb || node.style.transforms.isNotEmpty() ||
            node.attributes["class"].orEmpty().split(galleryClassSeparator).contains("duokan-image-gallery")) return false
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
    private val decode: suspend (ReaderDisplayBoxSource, Int) -> ImageBitmap?,
) {
    private val sources = buildMap {
        for (source in sources) for (alias in source.aliases) put(alias, source)
    }.toMutableMap()
    private val variants = mutableMapOf<Pair<String, Int>, ImageBitmap?>()

    suspend fun bind(pages: List<ReaderPage>, devicePixelRatio: Float): List<ReaderPage> {
        val context = currentCoroutineContext()
        val targets = targets(pages, devicePixelRatio, context)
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
        for (page in pages) for (image in page.images) {
            context.ensureActive()
            val source = sources[image.resourcePath] ?: continue
            val width = image.contentRect.width
            if (!width.isFinite() || width <= 0f) continue
            val target = ceil(width.toDouble() * ratio).coerceIn(1.0, source.intrinsicSize.width.toDouble()).toInt()
            targets[source.key] = maxOf(targets[source.key] ?: 0, target)
        }
        return targets
    }

    private fun bindPage(page: ReaderPage, bitmaps: Map<String, ImageBitmap?>, context: CoroutineContext): ReaderPage {
        var changed = false
        val images = page.images.map { image ->
            context.ensureActive()
            val source = sources[image.resourcePath]
            if (source == null || source.key !in bitmaps || image.contentRect.width <= 0f || !image.contentRect.width.isFinite()) image
            else image.copy(bitmap = bitmaps[source.key]).also { changed = true }
        }
        return if (changed) page.withImages(images) else page
    }

    fun clear() {
        for (source in sources.values) source.close()
        sources.clear()
        variants.clear()
    }
}
