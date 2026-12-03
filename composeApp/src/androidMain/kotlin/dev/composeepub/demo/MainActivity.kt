package dev.composeepub.demo

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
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
    val request = remember { OpenDocumentRequest<Uri>() }
    val launcher = rememberLauncherForActivityResult(OpenLocalDocument, request::complete)

    ReaderApp(
        libraryDirectory = context.filesDir.absolutePath.toPath() / "library",
        pickBook = {
            val uri = request.awaitResult {
                launcher.launch(arrayOf("application/epub+zip", "application/octet-stream", "application/zip"))
            }
            uri?.let { document ->
                copyEpubToCache(
                    cacheDir = context.cacheDir,
                    displayName = context.documentName(document),
                    openStream = { context.contentResolver.openInputStream(document) },
                )
            }
        },
        decodeImage = { bytes -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() },
        onBack = { enabled, action -> BackHandler(enabled = enabled, onBack = action) },
    )
}

private fun Context.documentName(uri: Uri): String? = contentResolver.query(
    uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null,
)?.use { cursor ->
    val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
    if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
}

private object OpenLocalDocument : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}
