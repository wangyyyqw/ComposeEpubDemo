package dev.composeepub.demo

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.KeyEvent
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
import dev.composeepub.demo.ui.ReaderApp
import dev.composeepub.demo.ui.ReaderBackground
import dev.composeepub.demo.ui.PickedBookSelection
import dev.composeepub.demo.ui.decodeReaderImageAtWidth
import dev.composeepub.demo.ui.planReaderImageDecode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.Path.Companion.toPath

class MainActivity : ComponentActivity(), dev.composeepub.demo.ui.ReaderVolumeKeyHost {
    override var readerVolumePageHandler: ((Int) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val background = ReaderBackground.toArgb()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(background, background),
            navigationBarStyle = SystemBarStyle.light(background, 0xFF423E36.toInt()),
        )
        setContent { AndroidReader() }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val direction = readerVolumePageDirection(keyCode) ?: return super.onKeyDown(keyCode, event)
        val handler = readerVolumePageHandler ?: return super.onKeyDown(keyCode, event)
        handler(direction)
        return true
    }

    override fun onDestroy() {
        readerVolumePageHandler = null
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onDestroy()
    }
}

internal fun readerVolumePageDirection(keyCode: Int): Int? = when (keyCode) {
    KeyEvent.KEYCODE_VOLUME_UP -> -1
    KeyEvent.KEYCODE_VOLUME_DOWN -> 1
    else -> null
}

@Composable
private fun AndroidReader() {
    val context = LocalContext.current.applicationContext
    val request = remember { OpenDocumentRequest<List<Uri>>() }
    val launcher = rememberLauncherForActivityResult(OpenLocalDocuments, request::complete)
    val exportRequest = remember { OpenDocumentRequest<Uri>() }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/epub+zip"),
        exportRequest::complete,
    )

    ReaderApp(
        libraryDirectory = context.filesDir.absolutePath.toPath() / "library",
        pickBook = { null },
        pickBooks = {
            val documents = request.awaitResult {
                launcher.launch(arrayOf("application/epub+zip", "text/plain", "application/octet-stream", "application/zip"))
            }
            documents?.let { uris ->
                val selected = mutableListOf<PickedBookSelection>()
                try {
                    for (uri in uris) {
                        currentCoroutineContext().ensureActive()
                        val name = try {
                            context.documentName(uri) ?: "未命名书籍.epub"
                        } catch (_: Exception) {
                            "未命名书籍.epub"
                        }
                        val candidate = try {
                            val book = copyBookToCache(
                                cacheDir = context.cacheDir,
                                displayName = name,
                                openStream = { context.contentResolver.openInputStream(uri) },
                            )
                            PickedBookSelection(book, name)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            PickedBookSelection(null, name, "无法读取文件")
                        }
                        selected += candidate
                    }
                    selected
                } catch (error: Throwable) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        selected.forEach { candidate ->
                            try {
                                candidate.release()
                            } catch (_: Exception) {
                                // 即使选择器异常，也继续清理此前复制的临时文件。
                            }
                        }
                    }
                    throw error
                }
            }
        },
        exportEpub = { source, fileName ->
            saveEpubWithAndroidPicker(
                context,
                exportRequest,
                { exportLauncher.launch(fileName) },
                source,
            )
        },
        decodeImage = { bytes -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() },
        onBack = { enabled, action -> BackHandler(enabled = enabled, onBack = action) },
        sampleImage = ::decodeReaderImageAtWidth,
        planImageDecode = ::planReaderImageDecode,
    )
}

private fun Context.documentName(uri: Uri): String? = contentResolver.query(
    uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null,
)?.use { cursor ->
    val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
    if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
}

private object OpenLocalDocuments : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}
