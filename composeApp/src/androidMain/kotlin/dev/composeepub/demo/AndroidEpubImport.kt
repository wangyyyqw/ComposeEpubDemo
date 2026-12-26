package dev.composeepub.demo

import dev.composeepub.demo.ui.PickedBook
import dev.composeepub.demo.ui.PickedBookSelection
import dev.composeepub.demo.library.MAX_TXT_IMPORT_BYTES
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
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

internal suspend fun <T> androidBookSelections(
    documents: List<T>,
    cacheDir: File,
    documentName: (T) -> String?,
    openStream: (T) -> InputStream?,
): List<PickedBookSelection> = withContext(Dispatchers.IO) {
    documents.map { document ->
        ensureActive()
        val name = try {
            documentName(document)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: "未命名书籍.epub"
        PickedBookSelection(null, name, openBook = {
            copyBookToCache(cacheDir, displayName = name) { openStream(document) }
        })
    }
}

internal suspend fun copyBookToCache(
    cacheDir: File,
    maxBytes: Long = Long.MAX_VALUE,
    displayName: String? = null,
    openStream: () -> InputStream?,
): PickedBook {
    var temporaryFile: File? = null
    try {
        return withContext(Dispatchers.IO) {
            val name = displayName?.takeIf(String::isNotBlank) ?: "未命名书籍.epub"
            val suffix = when {
                name.endsWith(".epub", ignoreCase = true) -> ".epub"
                name.endsWith(".txt", ignoreCase = true) -> ".txt"
                else -> throw IOException("仅支持 .epub 和 .txt 文件")
            }
            val file = File.createTempFile("reader-", suffix, cacheDir)
            temporaryFile = file
            val importLimit = if (suffix == ".txt") minOf(maxBytes, MAX_TXT_IMPORT_BYTES) else maxBytes
            checkNotNull(openStream()).use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var copied = 0L
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        copied += count
                        if (copied > importLimit) throw IOException("文件超过 ${importLimit / (1024 * 1024)} MiB")
                        output.write(buffer, 0, count)
                    }
                }
            }
            PickedBook(file.absolutePath.toPath(), name) { file.delete() }
        }
    } catch (error: Throwable) {
        // 即使切回主线程时才收到取消，也清除尚未交给阅读器的缓存文件。
        withContext(NonCancellable + Dispatchers.IO) { temporaryFile?.delete() }
        throw error
    }
}
