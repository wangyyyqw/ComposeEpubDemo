@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.unit.IntSize
import dev.composeepub.compose.EpubReader
import dev.composeepub.compose.EpubReaderOptions
import dev.composeepub.compose.EpubReaderState
import dev.composeepub.compose.rememberEpubReaderState
import dev.composeepub.compose.rememberEpubSession
import dev.composeepub.engine.EpubPosition
import dev.composeepub.engine.EpubReadingRequest
import dev.composeepub.engine.EpubSession
import dev.composeepub.engine.desktopEpubEngine
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Surface

class ReaderTest {
    @Test
    fun 组件打开失败后换书绘制正文并在离开时关闭() = withFixture { file, cache ->
        runBlocking {
            val engine = desktopEpubEngine(cache)
            val selection = mutableStateOf(cache / "missing.epub")
            val scene = CanvasLayersComposeScene(size = IntSize(360, 480), coroutineContext = coroutineContext)
            val surface = Surface.makeRasterN32Premul(360, 480)
            var result: Result<EpubSession>? = null
            var saved: EpubPosition? = null
            try {
                scene.setContent {
                    result = rememberEpubSession(engine, selection.value) { saved = it }
                    result?.getOrNull()?.let { EpubReader(it) }
                }
                scene.renderUntil(surface) { result?.isFailure == true }
                selection.value = file
                scene.renderUntil(surface) { saved != null }
                val session = assertNotNull(result?.getOrThrow())
                scene.renderUntil(surface) { session.currentPage != null }
                check(hasBody(surface))
                scene.setContent {}
                scene.renderUntil(surface) { !session.isActive }
            } finally {
                scene.close()
                surface.close()
            }
        }
    }

    @Test
    fun 按文件嵌入可处理加载错误并在换书后交付原文位置() = withFixture { file, cache ->
        runBlocking {
            val engine = desktopEpubEngine(cache)
            val selection = mutableStateOf(cache / "missing.epub")
            val scene = CanvasLayersComposeScene(size = IntSize(360, 480), coroutineContext = coroutineContext)
            val surface = Surface.makeRasterN32Premul(360, 480)
            var failure: Throwable? = null
            var cfi: String? = null
            try {
                scene.setContent {
                    EpubReader(engine, EpubReadingRequest(selection.value), onCfiChanged = { cfi = it }) {
                        failure = it
                    }
                }
                scene.renderUntil(surface) { failure != null }
                selection.value = file
                scene.renderUntil(surface) { cfi != null && hasBody(surface) }
            } finally {
                scene.close()
                surface.close()
            }
        }
    }

    @Test
    fun 组件目录搜索与切换滚动共用同一会话() = withFixture { file, cache ->
        runBlocking {
            val engine = desktopEpubEngine(cache)
            val options = mutableStateOf(EpubReaderOptions(fontSize = 18f))
            val scene = CanvasLayersComposeScene(size = IntSize(360, 480), coroutineContext = coroutineContext)
            val surface = Surface.makeRasterN32Premul(360, 480)
            var state: EpubReaderState? = null
            try {
                scene.setContent {
                    state = rememberEpubReaderState(engine, EpubReadingRequest(file))?.getOrThrow()
                    state?.let { EpubReader(it, options = options.value) }
                }
                scene.renderUntil(surface) { state?.book?.currentPage != null }
                val book = assertNotNull(state).book
                val result = async { book.search.goTo(book.search.scan("港湾").single()) }
                scene.renderUntil(surface) { result.isCompleted }
                check("港湾" in assertNotNull(result.await()).sourceText)
                options.value = EpubReaderOptions(fontSize = 22f, paragraphSpacing = 12f, continuousScroll = true)
                scene.renderUntil(surface) { book.scrolling.enabled && book.scrolling.slices.isNotEmpty() }
                check(book === state?.book)
                val jump = async { book.goToContents(book.contents.entries.first()) }
                scene.renderUntil(surface) { jump.isCompleted }
                assertNotNull(jump.await())
                check(book.chapterIndex == 0)
            } finally {
                scene.close()
                surface.close()
            }
        }
    }

    private suspend fun ComposeScene.renderUntil(surface: Surface, ready: () -> Boolean) = withTimeout(30_000) {
        do {
            render(surface.canvas.asComposeCanvas(), System.nanoTime())
            delay(10)
        } while (!ready())
    }

    private fun hasBody(surface: Surface): Boolean {
        val bytes = surface.makeImageSnapshot().use { image ->
            checkNotNull(image.encodeToData()).use { it.bytes }
        }
        val page = ImageIO.read(bytes.inputStream())
        // 跳过页眉页脚，只检查正文内部确实出现了与纸色不同的像素。
        val paper = page.getRGB(1, 120)
        return (60..400).any { y -> (12..340).any { x -> page.getRGB(x, y) != paper } }
    }
}
