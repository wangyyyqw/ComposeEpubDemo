package dev.composeepub.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.composeepub.demo.epub.EpubBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.Path

data class PickedBook(val path: Path, val cleanup: () -> Unit = {})

internal val ReaderBackground = Color(0xFFF2EFE7)
internal val ReaderPaperColor = Color(0xFFFFFCF4)
private val ReaderColors = lightColorScheme(
    primary = Color(0xFF3D5B4B),
    onPrimary = Color.White,
    background = ReaderBackground,
    surface = ReaderPaperColor,
    onSurface = Color(0xFF242722),
    onSurfaceVariant = Color(0xFF585A50),
)

/** 平台提供本地文件与图片解码。图片解码及已接收文件的清理由后台线程调用。 */
@Composable
fun ReaderApp(
    pickBook: suspend () -> PickedBook?,
    decodeImage: (ByteArray) -> ImageBitmap?,
    onBack: (@Composable (enabled: Boolean, action: () -> Unit) -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val picker = remember { ReaderPicker(scope) }
    val fontPlatform = rememberReaderFontPlatform()
    val session = picker.session
    onBack?.invoke(session != null || picker.loading != null, picker::leave)

    MaterialTheme(colorScheme = ReaderColors) {
        Box(
            Modifier.fillMaxSize().background(ReaderBackground).windowInsetsPadding(WindowInsets.safeDrawing),
            contentAlignment = Alignment.Center,
        ) {
            if (session == null) {
                PickBookScreen(picker.loading, picker.error) { picker.open(pickBook, decodeImage, fontPlatform) }
            } else {
                ReadingScreen(session, picker::leave)
            }
        }
    }
}

private class ReaderPicker(private val scope: CoroutineScope) {
    var session by mutableStateOf<ReaderSession?>(null)
        private set
    var loading by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var operation: Job? = null

    fun open(pickBook: suspend () -> PickedBook?, decodeImage: (ByteArray) -> ImageBitmap?, fontPlatform: ReaderFontPlatform) {
        if (loading != null) return
        loading = "正在打开 EPUB…"
        error = null
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                ensureActive()
                val selected = pickBook() ?: return@launch
                read(selected, decodeImage, fontPlatform)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ensureActive()
                error = "无法打开 EPUB，请检查文件后重试。"
            } finally {
                session = null
                loading = null
                operation = null
            }
        }
        operation = job.takeIf { it.isActive }
    }

    fun leave() {
        val job = operation ?: return
        session = null
        loading = "正在关闭 EPUB…"
        job.cancel()
    }

    private suspend fun read(selected: PickedBook, decodeImage: (ByteArray) -> ImageBitmap?, fontPlatform: ReaderFontPlatform) {
        val fontResolver = lazy(fontPlatform.createResolver)
        val fonts = BookFonts(fontPlatform.buildChain) { fontPlatform.load(it, fontResolver.value) }
        var opened: EpubBook? = null
        try {
            val book = withContext(Dispatchers.IO) { EpubBook.open(selected.path).also { opened = it } }
            check(book.chapters.isNotEmpty()) { "书中没有可阅读的章节" }
            coroutineScope {
                session = ReaderSession(book, decodeImage, fonts, fontResolver, this)
                awaitCancellation()
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                try {
                    fonts.close()
                } finally {
                    try {
                        opened?.close()
                    } finally {
                        selected.cleanup()
                    }
                }
            }
        }
    }
}

@Composable
private fun PickBookScreen(loading: String?, error: String?, open: () -> Unit) {
    Column(
        Modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Button(onClick = open, enabled = loading == null) { Text("选择 EPUB") }
        (loading ?: error)?.let { ReaderNotice(it) }
    }
}

@Composable
private fun ReadingScreen(reader: ReaderSession, leave: () -> Unit) {
    val scope = rememberCoroutineScope()
    val turn = remember(reader, scope) { PageTurn(reader, scope) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { focus.requestFocus() }

    Column(
        Modifier.widthIn(max = 744.dp).fillMaxSize().padding(horizontal = 12.dp)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionLeft, Key.PageUp -> turn.navigate(-1)
                    Key.DirectionRight, Key.PageDown -> turn.navigate(1)
                    Key.Escape -> {
                        leave()
                        true
                    }
                    else -> false
                }
            },
    ) {
        Box(Modifier.heightIn(min = 52.dp), contentAlignment = Alignment.CenterStart) {
            TextButton(onClick = leave, modifier = Modifier.focusRequester(focus)) { Text("返回") }
        }
        ReaderPaper(reader, turn, Modifier.weight(1f).fillMaxWidth().padding(bottom = 12.dp))
    }
}

@Composable
internal fun ReaderNotice(message: String, modifier: Modifier = Modifier) {
    Text(
        message,
        modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center,
    )
}
