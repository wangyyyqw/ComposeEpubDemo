package dev.composeepub.demo

import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.composeepub.demo.ui.PickedBook
import dev.composeepub.demo.ui.ReaderApp
import java.awt.FileDialog
import java.awt.Frame
import java.io.FilenameFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import okio.Path.Companion.toPath
import org.jetbrains.skia.Image

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        state = rememberWindowState(width = 760.dp, height = 880.dp),
        title = "EPUB 阅读器",
    ) {
        ReaderApp(
            pickBook = { pickDesktopBook(window) },
            decodeImage = { bytes -> runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull() },
        )
    }
}

private suspend fun pickDesktopBook(owner: Frame): PickedBook? = withContext(Dispatchers.Swing) {
    val dialog = FileDialog(owner, "选择 EPUB", FileDialog.LOAD)
    dialog.filenameFilter = FilenameFilter { _, name -> name.endsWith(".epub", ignoreCase = true) }
    try {
        dialog.isVisible = true
        dialog.files.firstOrNull()?.let { PickedBook(it.absolutePath.toPath()) }
    } finally {
        dialog.dispose()
    }
}
