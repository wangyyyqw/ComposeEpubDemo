package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderPagePaint
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 页面及其绘制输入的不可变身份；任一外观、视口或搜索高亮变化都会生成新键。 */
internal class ReaderPageSnapshotKey(
    val page: ReaderPage,
    val paint: ReaderPagePaint,
    val pixelSize: IntSize,
    val density: Density,
    val layoutDirection: LayoutDirection,
    val contentOrigin: Offset,
    highlights: List<Rect>,
) {
    val highlights: List<Rect> = highlights.toList()

    override fun equals(other: Any?): Boolean = other is ReaderPageSnapshotKey &&
        page === other.page && paint === other.paint && pixelSize == other.pixelSize && density == other.density &&
        layoutDirection == other.layoutDirection && contentOrigin == other.contentOrigin && highlights == other.highlights

    override fun hashCode(): Int {
        var result = page.hashCode()
        result = 31 * result + paint.hashCode()
        result = 31 * result + pixelSize.hashCode()
        result = 31 * result + density.hashCode()
        result = 31 * result + layoutDirection.hashCode()
        result = 31 * result + contentOrigin.hashCode()
        result = 31 * result + highlights.hashCode()
        return result
    }
}

internal data class ReaderPageSnapshotUsage(
    val entries: Int,
    val estimatedBytes: Long,
    val budgetBytes: Long,
    val maxEntries: Int,
)

/**
 * 每个阅读视口独有的最近页面快照缓存。RGBA 估算只约束缓存位图与一次捕获峰值，
 * 不代表平台纹理、图形后端暂存或进程 RSS 的硬上限。调用方在阅读主线程管理保留窗口。
 */
internal class ReaderPageSnapshotCache(
    private val maxEntries: Int = 2,
    private val maxEstimatedBytes: Long = 64L * 1024 * 1024,
) {
    private data class Entry(val bitmap: ImageBitmap, val estimatedBytes: Long)

    private val entries = linkedMapOf<ReaderPageSnapshotKey, Entry>()
    private val captureMutex = Mutex()
    private var retainedKeys = emptySet<ReaderPageSnapshotKey>()
    private var generation = 0
    private var estimatedBytes = 0L

    init {
        require(maxEntries > 0)
        require(maxEstimatedBytes >= 0)
    }

    fun retain(keys: Set<ReaderPageSnapshotKey>) {
        require(keys.size <= maxEntries) { "快照保留窗口不能超过缓存条目上限" }
        if (retainedKeys != keys) {
            retainedKeys = keys.toSet()
            generation++
        }
        entries.keys.filter { it !in retainedKeys }.toList().forEach(::remove)
    }

    fun get(key: ReaderPageSnapshotKey): ImageBitmap? {
        val entry = entries.remove(key) ?: return null
        entries[key] = entry
        return entry.bitmap
    }

    /** 捕获完成后始终释放临时 GraphicsLayer；失效中的异步结果不会重新进入缓存。 */
    suspend fun capture(
        key: ReaderPageSnapshotKey,
        graphicsContext: GraphicsContext,
        draw: DrawScope.() -> Unit,
    ): ImageBitmap? = captureMutex.withLock {
        get(key)?.let { return@withLock it }
        if (key !in retainedKeys) return@withLock null
        val bytes = readerRgbaEstimatedBytes(key.pixelSize) ?: return@withLock null
        if (bytes > Long.MAX_VALUE / 2) return@withLock null
        val peakBytes = bytes * 2 // 图形层与读回位图可能在转换期间同时存活。
        if (!makeRoom(peakBytes, reserveEntry = true)) return@withLock null

        val captureGeneration = generation
        val layer = graphicsContext.createGraphicsLayer()
        try {
            layer.record(key.density, key.layoutDirection, key.pixelSize, draw)
            val image = layer.toImageBitmap()
            if (captureGeneration != generation || key !in retainedKeys) return@withLock null
            if (image.width != key.pixelSize.width || image.height != key.pixelSize.height) return@withLock null
            if (!makeRoom(bytes, reserveEntry = false)) return@withLock null
            entries[key] = Entry(image, bytes)
            estimatedBytes += bytes
            image
        } finally {
            graphicsContext.releaseGraphicsLayer(layer)
        }
    }

    fun clear() {
        generation++
        retainedKeys = emptySet()
        entries.clear()
        estimatedBytes = 0L
    }

    val usage: ReaderPageSnapshotUsage
        get() = ReaderPageSnapshotUsage(entries.size, estimatedBytes, maxEstimatedBytes, maxEntries)

    private fun makeRoom(requiredBytes: Long, reserveEntry: Boolean): Boolean {
        while (estimatedBytes > maxEstimatedBytes - requiredBytes ||
            (reserveEntry && entries.size >= maxEntries)
        ) {
            val candidate = entries.keys.firstOrNull { it !in retainedKeys } ?: return false
            remove(candidate)
        }
        return true
    }

    private fun remove(key: ReaderPageSnapshotKey) {
        entries.remove(key)?.let { entry ->
            estimatedBytes -= entry.estimatedBytes
        }
    }
}
