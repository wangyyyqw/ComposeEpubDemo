package dev.composeepub.demo

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Path

/** 通过 Android 原生 CreateDocument 保存；取消时在拿到 URI 前不写入任何内容。 */
internal suspend fun saveEpubWithAndroidPicker(
    context: Context,
    request: OpenDocumentRequest<Uri>,
    launch: () -> Unit,
    source: Path,
): Boolean {
    val target = request.awaitResult(launch) ?: return false
    return try {
        withContext(Dispatchers.IO) {
            java.io.File(source.toString()).inputStream().use { input ->
                val output = context.contentResolver.openOutputStream(target, "wt")
                    ?: error("无法打开保存目标")
                output.use {
                    input.copyTo(it, DEFAULT_BUFFER_SIZE)
                    it.flush()
                }
            }
        }
        true
    } catch (error: Exception) {
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, target) }
        throw error
    }
}
