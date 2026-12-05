package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.epub.EpubImageReference
import dev.composeepub.demo.epub.decodeEpubDataImage
import dev.composeepub.demo.epub.resolveEpubImageReference
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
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
) {
    init {
        require(timeoutMillis > 0 && maxImageBytes > 0 && maxRedirects >= 0)
        require(maxCacheBytes >= 0 && maxCacheEntries >= 0)
    }
}

/** 平台只负责真实传输；失败返回 null，协程取消必须继续传播。 */
internal expect suspend fun fetchReaderImage(url: String, policy: ReaderImagePolicy): ByteArray?

/** 会话范围的准备器。完成后不保留 bitmap，所有权交给章节 map 与实际页面。 */
internal class ReaderImageResources(
    directory: Path,
    private val decodeImage: (ByteArray) -> ImageBitmap?,
    private val policy: ReaderImagePolicy = ReaderImagePolicy(),
    files: FileSystem = FileSystem.SYSTEM,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = Mutex()
    private val permits = Semaphore(4)
    private val flights = mutableMapOf<String, ImageFlight>()
    private val cache = ReaderImageDiskCache(directory, files, policy)

    /** ZIP 回调仅读取单个包内资源；调用方在回调内短期持有 worker，网络与内嵌图不经过它。 */
    suspend fun prepare(
        chapterPath: String,
        chapter: StyledChapter,
        readArchive: suspend (String) -> ByteArray?,
    ): Map<String, ImageBitmap> = coroutineScope {
        val images = imageReferences(chapterPath, chapter).map { reference ->
            async { image(reference, readArchive)?.let { reference.key to it } }
        }.awaitAll()
        currentCoroutineContext().ensureActive()
        scope.coroutineContext.ensureActive()
        images.filterNotNull().toMap()
    }

    private suspend fun image(reference: EpubImageReference, readArchive: suspend (String) -> ByteArray?): ImageBitmap? {
        val flight = gate.withLock {
            scope.coroutineContext.ensureActive()
            flights.getOrPut(reference.key) {
                ImageFlight(scope.async(start = CoroutineStart.LAZY) {
                    permits.withPermit { load(reference, readArchive) }
                })
            }.also { it.waiters++ }
        }
        try {
            return flight.result.await().also { currentCoroutineContext().ensureActive() }
        } finally {
            withContext(NonCancellable) {
                gate.withLock {
                    if (--flight.waiters == 0) {
                        if (flights[reference.key] === flight) flights.remove(reference.key)
                        flight.result.cancel()
                    }
                }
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
        cache.read(reference.key)?.let { bytes ->
            decode(bytes)?.let { return it }
            cache.remove(reference.key)
        }
        val bytes = fetchReaderImage(reference.key, policy) ?: return null
        val bitmap = decode(bytes) ?: return null
        currentCoroutineContext().ensureActive()
        cache.write(reference.key, bytes)
        currentCoroutineContext().ensureActive()
        return bitmap
    }

    private suspend fun decode(bytes: ByteArray): ImageBitmap? {
        if (bytes.isEmpty() || bytes.size > policy.maxImageBytes) return null
        currentCoroutineContext().ensureActive()
        val bitmap = try {
            decodeImage(bytes)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        currentCoroutineContext().ensureActive()
        return bitmap?.takeIf { it.width > 0 && it.height > 0 }
    }

    fun close() = scope.cancel()
}

private class ImageFlight(val result: Deferred<ImageBitmap?>, var waiters: Int = 0)

private fun imageReferences(chapterPath: String, chapter: StyledChapter): List<EpubImageReference> {
    val references = linkedMapOf<String, EpubImageReference>()
    fun add(reference: String?) {
        reference?.let { resolveEpubImageReference(chapterPath, it) }?.let { references[it.key] = it }
    }
    fun visit(node: StyledElement) {
        if (node.style.display == CssDisplay.None) return
        val objectImage = node.tag == "object" && node.attributes["data"]?.isNotBlank() == true
        if (node.tag == "img" || node.tag == "image" || objectImage) {
            val href = node.attributes["src"] ?: node.attributes["xlink:href"] ?: node.attributes["href"]
                ?: if (node.tag == "object") node.attributes["data"] else null
            add(href)
        }
        add(node.style.backgroundImageUrl)
        add(node.style.borderImage?.url)
        if (!objectImage) node.children.filterIsInstance<StyledElement>().forEach(::visit)
    }
    visit(chapter.root)
    return references.values.toList()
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
                files.delete(path, mustExist = false)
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
