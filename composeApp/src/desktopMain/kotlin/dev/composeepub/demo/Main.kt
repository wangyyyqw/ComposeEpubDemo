package dev.composeepub.demo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.composeepub.demo.ui.PickedBook
import dev.composeepub.demo.ui.PickedBookSelection
import dev.composeepub.demo.ui.ReaderApp
import dev.composeepub.demo.ui.planSkiaCover
import dev.composeepub.demo.ui.sampleDesktopFullPage
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.desktop.QuitHandler
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.event.WindowStateListener
import java.io.FilenameFilter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import okio.Path.Companion.toPath
import okio.Path
import org.jetbrains.skia.Image

fun main() = application {
    val scope = rememberCoroutineScope()
    var flushReader by remember { mutableStateOf<(suspend () -> Unit)?>(null) }
    var closeReader by remember { mutableStateOf<(suspend () -> String?)?>(null) }
    val requestClose = rememberReaderCloseRequest(scope, { closeReader?.invoke() }, ::exitApplication)
    ReaderQuitLifecycle(scope, requestClose)
    Window(
        onCloseRequest = requestClose,
        state = rememberWindowState(width = 760.dp, height = 880.dp),
        title = "EpubFlux 示例阅读器",
    ) {
        ReaderWindowLifecycle(window, flushReader)
        val libraryDirectory = remember { desktopLibraryDirectory() }
        ReaderApp(
            libraryDirectory = libraryDirectory,
            pickBook = { null },
            pickBooks = { pickDesktopBooks(window) },
            exportEpub = { source, fileName -> saveEpubWithDesktopPicker(window, libraryDirectory, source, fileName) },
            sampleFullPage = ::sampleDesktopFullPage,
            planCoverDecode = ::planSkiaCover,
            decodeImage = { bytes -> runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull() },
            onLifecycleReady = { flush, close -> flushReader = flush; closeReader = close },
        )
    }
}

/** 关闭按钮和系统退出共用一次保存／释放屏障；采样在取消阅读任务之前执行。 */
@Composable
internal fun rememberReaderCloseRequest(
    scope: CoroutineScope,
    closeReader: suspend () -> String?,
    exit: () -> Unit,
): () -> Unit {
    val latestClose by rememberUpdatedState(closeReader)
    val latestExit by rememberUpdatedState(exit)
    var closing by remember { mutableStateOf(false) }
    return remember(scope) {
        {
            if (!closing) {
                closing = true
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    latestClose()?.let(System.err::println)
                    latestExit()
                }
            }
        }
    }
}

/** 应用持有进程退出入口；组合卸载时恢复 JDK 平台默认退出策略。 */
@Composable
internal fun ReaderQuitLifecycle(
    scope: CoroutineScope,
    requestClose: () -> Unit,
    registerHandler: ((QuitHandler?) -> Unit)? = null,
) {
    val latestClose by rememberUpdatedState(requestClose)
    val register = remember(registerHandler) {
        registerHandler ?: if (Desktop.isDesktopSupported()) {
            Desktop.getDesktop().takeIf { it.isSupported(Desktop.Action.APP_QUIT_HANDLER) }?.let { desktop ->
                { handler: QuitHandler? -> desktop.setQuitHandler(handler) }
            }
        } else null
    }
    DisposableEffect(register) {
        register?.invoke(QuitHandler { _, response ->
            response.cancelQuit()
            scope.launch { latestClose() }
        })
        onDispose { register?.invoke(null) }
    }
}

/** 窗口失焦和最小化只刷新；监听跟随本窗口卸载，不关闭书籍。 */
@Composable
internal fun ReaderWindowLifecycle(window: Frame, flush: (suspend () -> Unit)?) {
    val scope = rememberCoroutineScope()
    val latestFlush by rememberUpdatedState(flush)
    DisposableEffect(window) {
        val background = { scope.launch(start = CoroutineStart.UNDISPATCHED) { latestFlush?.invoke() }; Unit }
        val focus = object : WindowAdapter() {
            override fun windowLostFocus(event: WindowEvent) = background()
        }
        val state = WindowStateListener { event ->
            if (event.newState and Frame.ICONIFIED != 0 && event.oldState and Frame.ICONIFIED == 0) background()
        }
        window.addWindowFocusListener(focus)
        window.addWindowStateListener(state)
        onDispose {
            window.removeWindowFocusListener(focus)
            window.removeWindowStateListener(state)
        }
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
