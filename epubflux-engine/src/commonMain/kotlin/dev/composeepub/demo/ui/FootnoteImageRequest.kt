package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubExactEntryRead
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** 一次脚注请求读取的图片，调用方持有图片租约直至弹窗关闭。 */
internal class FootnoteImageRequest(
    private val book: EpubBook,
    private val decodeImage: (ByteArray) -> ImageBitmap?,
    private val resources: ReaderImageResources?,
    private val owner: ReaderImageOwnership.Lease?,
    private val pageIsCurrent: () -> Boolean,
) {
    private val byteLimit = resources?.footnoteByteLimit ?: ReaderImagePolicy().maxImageBytes

    suspend fun readAll(paths: List<String>): List<ReaderFootnoteImage> =
        paths.distinct().map { read(it) }

    suspend fun sendUpdates(paths: List<String>, send: suspend (ReaderFootnoteImage) -> Unit) {
        coroutineScope { paths.distinct().map { path -> async { send(read(path)) } }.awaitAll() }
    }

    private suspend fun read(path: String): ReaderFootnoteImage {
        ensurePageIsCurrent()
        val bitmap = try {
            bitmapFor(path)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        ensurePageIsCurrent()
        return ReaderFootnoteImage(path, bitmap)
    }

    private suspend fun ensurePageIsCurrent() {
        currentCoroutineContext().ensureActive()
        if (!pageIsCurrent()) throw CancellationException("脚注所属页面已改变")
    }

    private suspend fun bitmapFor(path: String): ImageBitmap? {
        val context = currentCoroutineContext()
        if (resources?.allowArchive == false) return null
        for (candidate in book.footnoteImageCandidates(path)) {
            context.ensureActive()
            if (resources != null && owner != null) {
                val result = loadOwnedCandidate(candidate, resources, owner)
                when (result) {
                    ReaderImageResult.Unreadable -> continue
                    is ReaderImageResult.Settled -> return result.bitmap
                }
            } else {
                val result = book.readFootnoteImageCandidate(candidate, byteLimit.toLong())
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

    private suspend fun loadOwnedCandidate(
        candidate: String,
        resources: ReaderImageResources,
        owner: ReaderImageOwnership.Lease,
    ): ReaderImageResult {
        currentCoroutineContext().ensureActive()
        val metadata = book.footnoteImageMetadata(candidate)
        return resources.footnoteCandidateImage(candidate, owner, metadata, byteLimit) { source ->
            // 回调由共享 Task 执行，不捕获某个 popup 的取消或页面代次。
            currentCoroutineContext().ensureActive()
            when (val read = book.readFootnoteImageCandidate(source, byteLimit.toLong())) {
                EpubExactEntryRead.Unreadable -> ReaderImageReadResult.Unreadable
                EpubExactEntryRead.Rejected -> ReaderImageReadResult.Rejected
                is EpubExactEntryRead.Bytes -> ReaderImageReadResult.Bytes(read.value)
            }
        }
    }
}
