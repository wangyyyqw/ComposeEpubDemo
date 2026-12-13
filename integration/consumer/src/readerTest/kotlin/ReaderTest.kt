@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.unit.IntSize
import dev.composeepub.compose.EpubReader
import dev.composeepub.compose.rememberEpubSession
import dev.composeepub.engine.EpubPosition
import dev.composeepub.engine.EpubSession
import dev.composeepub.engine.desktopEpubEngine
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertNotNull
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
            suspend fun renderUntil(ready: () -> Boolean) = withTimeout(30_000) {
                do {
                    scene.render(surface.canvas.asComposeCanvas(), System.nanoTime())
                    delay(10)
                } while (!ready())
            }
            try {
                scene.setContent {
                    result = rememberEpubSession(engine, selection.value) { saved = it }
                    result?.getOrNull()?.let { EpubReader(it) }
                }
                renderUntil { result?.isFailure == true }
                selection.value = file
                renderUntil { saved != null }
                val session = assertNotNull(result?.getOrThrow())
                renderUntil { session.currentPage != null }
                checkBody(surface)
                scene.setContent {}
                renderUntil { !session.isActive }
            } finally {
                scene.close()
                surface.close()
            }
        }
    }

    private fun checkBody(surface: Surface) {
        val bytes = surface.makeImageSnapshot().use { image ->
            checkNotNull(image.encodeToData()).use { it.bytes }
        }
        val page = ImageIO.read(bytes.inputStream())
        // 跳过页眉页脚，只检查正文内部确实出现了与纸色不同的像素。
        val paper = page.getRGB(1, 120)
        check((60..400).any { y -> (12..340).any { x -> page.getRGB(x, y) != paper } })
    }
}
