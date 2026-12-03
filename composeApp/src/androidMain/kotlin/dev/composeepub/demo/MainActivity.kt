package dev.composeepub.demo

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import dev.composeepub.demo.ui.PickedBook
import dev.composeepub.demo.ui.ReaderApp
import dev.composeepub.demo.ui.ReaderBackground
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.Path.Companion.toPath

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val background = ReaderBackground.toArgb()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(background, background),
            navigationBarStyle = SystemBarStyle.light(background, 0xFF423E36.toInt()),
        )
        setContent { AndroidReader() }
    }
}

@Composable
private fun AndroidReader() {
    val context = LocalContext.current.applicationContext
    val request = remember { OpenDocumentRequest() }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), request::complete)

    ReaderApp(
        pickBook = {
            val uri = request.awaitResult {
                launcher.launch(arrayOf("application/epub+zip", "application/octet-stream", "application/zip"))
            }
            uri?.let { copyToCache(context, it) }
        },
        decodeImage = { bytes -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() },
        onBack = { enabled, action -> BackHandler(enabled = enabled, onBack = action) },
    )
}

private class OpenDocumentRequest {
    private var pending: CompletableDeferred<Uri?>? = null

    suspend fun awaitResult(launch: () -> Unit): Uri? {
        if (pending != null) return null
        val result = CompletableDeferred<Uri?>()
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

    fun complete(uri: Uri?) {
        val result = pending
        pending = null
        result?.complete(uri)
    }
}

private suspend fun copyToCache(context: Context, uri: Uri): PickedBook {
    var temporaryFile: File? = null
    try {
        return withContext(Dispatchers.IO) {
            val file = File.createTempFile("reader-", ".epub", context.cacheDir)
            temporaryFile = file
            checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
            PickedBook(file.absolutePath.toPath()) { file.delete() }
        }
    } catch (error: Throwable) {
        // 即使切回主线程时才收到取消，也清除尚未交给阅读器的缓存文件。
        withContext(NonCancellable + Dispatchers.IO) { temporaryFile?.delete() }
        throw error
    }
}
