package dev.composeepub.demo

import dev.composeepub.demo.ui.PickedBook
import dev.composeepub.demo.epub.MAX_EPUB_FILE_BYTES
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.Path.Companion.toPath

internal class OpenDocumentRequest<T : Any> {
    private var pending: CompletableDeferred<T?>? = null

    suspend fun awaitResult(launch: () -> Unit): T? {
        if (pending != null) return null
        val result = CompletableDeferred<T?>()
        pending = result
        try {
            launch()
        } catch (error: Exception) {
            pending = null
            throw error
        }
        // 等待者取消后仍接收本次结果，避免旧结果交给下一次选择。
        return result.await()
    }

    fun complete(document: T?) {
        val result = pending
        pending = null
        result?.complete(document)
    }
}

internal suspend fun copyEpubToCache(
    cacheDir: File,
    maxBytes: Long = MAX_EPUB_FILE_BYTES,
    displayName: String? = null,
    openStream: () -> InputStream?,
): PickedBook {
    var temporaryFile: File? = null
    try {
        return withContext(Dispatchers.IO) {
            val file = File.createTempFile("reader-", ".epub", cacheDir)
            temporaryFile = file
            checkNotNull(openStream()).use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var copied = 0L
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        copied += count
                        if (copied > maxBytes) throw IOException("EPUB 文件超过 ${maxBytes / (1024 * 1024)} MiB")
                        output.write(buffer, 0, count)
                    }
                }
            }
            PickedBook(file.absolutePath.toPath(), displayName ?: file.name) { file.delete() }
        }
    } catch (error: Throwable) {
        // 即使切回主线程时才收到取消，也清除尚未交给阅读器的缓存文件。
        withContext(NonCancellable + Dispatchers.IO) { temporaryFile?.delete() }
        throw error
    }
}
