package dev.composeepub.demo

import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.composeepub.demo.ui.PickedBook
import dev.composeepub.demo.ui.PickedBookSelection
import dev.composeepub.demo.ui.ReaderApp
import java.awt.FileDialog
import java.awt.Frame
import java.io.FilenameFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import okio.Path.Companion.toPath
import okio.Path
import org.jetbrains.skia.Image

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        state = rememberWindowState(width = 760.dp, height = 880.dp),
        title = "EPUB 阅读器",
    ) {
        ReaderApp(
            libraryDirectory = desktopLibraryDirectory(),
            pickBook = { null },
            pickBooks = { pickDesktopBooks(window) },
            decodeImage = { bytes -> runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull() },
        )
    }
}

private fun desktopLibraryDirectory(): Path {
    val userDirectory = System.getProperty("user.home").toPath()
    val applicationDirectory = when {
        System.getProperty("os.name").startsWith("Mac", ignoreCase = true) -> userDirectory / "Library" / "Application Support"
        System.getProperty("os.name").startsWith("Windows", ignoreCase = true) ->
            System.getenv("LOCALAPPDATA")?.takeIf(String::isNotBlank)?.toPath() ?: (userDirectory / "AppData" / "Local")
        else -> System.getenv("XDG_DATA_HOME")?.takeIf(String::isNotBlank)?.toPath() ?: (userDirectory / ".local" / "share")
    }
    return applicationDirectory / "ComposeEpubDemo" / "library"
}

private suspend fun pickDesktopBooks(owner: Frame): List<PickedBookSelection>? = withContext(Dispatchers.Swing) {
    val dialog = FileDialog(owner, "选择 EPUB 或 TXT", FileDialog.LOAD)
    dialog.filenameFilter = FilenameFilter { _, name ->
        name.endsWith(".epub", ignoreCase = true) || name.endsWith(".txt", ignoreCase = true)
    }
    dialog.isMultipleMode = true
    try {
        dialog.isVisible = true
        dialog.files.map { file ->
            val book = PickedBook(file.absolutePath.toPath())
            PickedBookSelection(book, book.displayName)
        }
    } finally {
        dialog.dispose()
    }
}
