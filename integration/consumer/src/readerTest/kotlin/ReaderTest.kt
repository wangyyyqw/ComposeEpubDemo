@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.unit.IntSize
import dev.composeepub.compose.EpubPageTurnController
import dev.composeepub.compose.EpubReader
import dev.composeepub.compose.EpubReaderOptions
import dev.composeepub.compose.EpubReaderState
import dev.composeepub.compose.rememberEpubPageTurn
import dev.composeepub.compose.rememberEpubReaderState
import dev.composeepub.compose.rememberEpubReaderStateWithLocation
import dev.composeepub.compose.rememberEpubSession
import dev.composeepub.engine.EpubImageDecoder
import dev.composeepub.engine.EpubImageOptions
import dev.composeepub.engine.EpubImageSources
import dev.composeepub.engine.EpubLocation
import dev.composeepub.engine.EpubPosition
import dev.composeepub.engine.EpubReadingRequest
import dev.composeepub.engine.EpubRemoteMode
import dev.composeepub.engine.EpubResumeRequest
import dev.composeepub.engine.EpubSession
import dev.composeepub.engine.desktopEpubEngine
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.IRect
import org.jetbrains.skia.Surface

class ReaderTest {
    @Test
    fun 连续滚动禁用时滚轮不移动正文也不保存进度重新启用后恢复() = withFixture { file, cache ->
        withReaderScene { scene, surface ->
            val engine = desktopEpubEngine(cache)
            val enabled = mutableStateOf(false)
            val events = mutableListOf<EpubLocation>()
            var state: EpubReaderState? = null
            scene.setContent {
                state = rememberEpubReaderStateWithLocation(engine, EpubResumeRequest(file, contentRevision = "v1")) {
                    events.add(it)
                }?.getOrThrow()
                state?.let { EpubReader(it, options = EpubReaderOptions(continuousScroll = true), enabled = enabled.value) }
            }
            scene.renderUntil(surface) {
                val scroll = state?.book?.scrolling
                scroll != null && scroll.slices.size > 1 && scroll.pendingRestore == null && events.isNotEmpty()
            }
            val book = assertNotNull(state).book
            scene.renderUntil(surface) { !scene.hasInvalidations() }
            val start = assertNotNull(book.currentLocation)
            val original = surface.bodyPixels()
            events.clear()
            scene.wheel(surface)
            book.scrolling.flush()
            assertEquals(start, book.currentLocation)
            check(events.isEmpty())
            check(original.contentEquals(surface.bodyPixels()))

            enabled.value = true
            scene.renderUntil(surface) { !scene.hasInvalidations() }
            scene.wheel(surface)
            scene.renderUntil(surface) { events.lastOrNull()?.let { it.cfi != start.cfi } == true }
            check(!original.contentEquals(surface.bodyPixels()))
        }
    }

    private fun Surface.bodyPixels() = assertNotNull(makeImageSnapshot(IRect.makeXYWH(12, 60, 328, 340))).use {
        assertNotNull(it.encodeToData()).use { data -> data.bytes }
    }

    private suspend fun ComposeScene.wheel(surface: Surface) {
        repeat(5) {
            sendPointerEvent(PointerEventType.Scroll, Offset(180f, 240f), type = PointerType.Mouse,
                scrollDelta = Offset(0f, 3f))
            render(surface.canvas.asComposeCanvas(), System.nanoTime())
            delay(10)
        }
        renderUntil(surface) { !hasInvalidations() }
    }

    @Test
    fun 连续滚动切换文件版本或引擎时末次位置只交给原会话() = withFixture { file, cache ->
        withReaderScene { scene, surface ->
            val engine = desktopEpubEngine(cache)
            val other = file.parent!! / "other.epub"
            file.toFile().copyTo(other.toFile())
            val requests = listOf(
                engine to EpubResumeRequest(file, contentRevision = "v1"),
                engine to EpubResumeRequest(other, contentRevision = "v1"),
                engine to EpubResumeRequest(other, contentRevision = "v2"),
                desktopEpubEngine(cache) to EpubResumeRequest(other, contentRevision = "v2"),
            )
            val selected = mutableStateOf(0)
            val events = mutableListOf<Pair<Int, EpubLocation>>()
            var state: EpubReaderState? = null
            scene.setContent {
                val index = selected.value
                val (current, request) = requests[index]
                state = rememberEpubReaderStateWithLocation(current, request) { events.add(index to it) }?.getOrThrow()
                state?.let { EpubReader(it, options = EpubReaderOptions(continuousScroll = true)) }
            }
            for (index in requests.indices) {
                scene.renderUntil(surface) {
                    val scroll = state?.book?.scrolling
                    scroll != null && scroll.slices.size >= 2 && scroll.pendingRestore == null && events.isNotEmpty()
                }
                val book = assertNotNull(state).book
                check(events.all { it.first == index && it.second.cfi == book.currentCfi })
                events.clear()
                book.scrolling.slices[1].stagePosition(0f)
                val last = assertNotNull(book.currentLocation)
                assertEquals(1, last.pageHint?.pageIndex)
                check(events.isEmpty())
                if (index == requests.lastIndex) scene.setContent {} else selected.value++
                scene.renderUntil(surface) { events.isNotEmpty() }
                assertEquals(index to last, events.removeAt(0))
            }
            check(events.isEmpty())
        }
    }

    @Test
    fun 同书更新回调不重开且换到缺失书时仍保存原书位置() = withFixture { file, cache ->
        withReaderScene { scene, surface ->
            val engine = desktopEpubEngine(cache)
            val selection = mutableStateOf(file)
            val generation = mutableStateOf(0)
            val events = mutableListOf<Triple<String, Int, String>>()
            var result: Result<EpubReaderState>? = null
            scene.setContent {
                val current = selection.value
                val callback = generation.value
                result = rememberEpubReaderState(engine, EpubReadingRequest(current)) {
                    events.add(Triple(current.name, callback, it))
                }
                result?.getOrNull()?.let { EpubReader(it, options = EpubReaderOptions(continuousScroll = true)) }
            }
            scene.renderUntil(surface) {
                val scroll = result?.getOrThrow()?.book?.scrolling
                scroll != null && scroll.slices.size >= 2 && scroll.pendingRestore == null && events.isNotEmpty()
            }
            val book = assertNotNull(result?.getOrThrow()).book
            generation.value++
            scene.renderUntil(surface) { !scene.hasInvalidations() }
            check(result?.getOrThrow()?.book === book)
            events.clear()
            book.scrolling.slices[1].stagePosition(0f)
            val last = assertNotNull(book.currentCfi)
            selection.value = cache / "missing.epub"
            scene.renderUntil(surface) { result?.isFailure == true }
            assertEquals(listOf(Triple(file.name, 1, last)), events)
        }
    }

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

    @Test
    fun 完整位置回写与自定义翻页共用会话且离开组件后旧控制器失效() = withFixture { file, cache ->
        withReaderScene { scene, surface ->
            val engine = desktopEpubEngine(cache)
            val saved = mutableStateOf<EpubLocation?>(null)
            val shown = mutableStateOf(true)
            var controller: EpubPageTurnController? = null
            scene.setContent {
                val request = EpubResumeRequest(file, saved.value, "v1")
                val state = rememberEpubReaderStateWithLocation(engine, request) { saved.value = it }?.getOrThrow()
                if (state != null) {
                    controller = rememberEpubPageTurn(state)
                    if (shown.value) EpubReader(assertNotNull(controller))
                }
            }
            scene.renderUntil(surface) { saved.value?.pageHint?.pageIndex == 0 }
            val turn = assertNotNull(controller)
            check(turn.next())
            scene.renderUntil(surface) { saved.value?.pageHint?.pageIndex == 1 }
            check(turn === controller && saved.value?.pageHint?.contentRevision == "v1")
            check(turn.previous())
            scene.renderUntil(surface) { saved.value?.pageHint?.pageIndex == 0 }
            turn.startDrag()
            turn.dragBy(-0.5f)
            check(turn.offset == -0.5f)
            shown.value = false
            scene.renderUntil(surface) { !turn.enabled }
            check(turn.offset == 0f && !turn.next())
        }
    }

    @Test
    fun 导航完成后首帧前接收的翻页不被迟到的重置取消() = withFixture { file, cache ->
        withReaderScene { scene, surface ->
            val engine = desktopEpubEngine(cache)
            var state: EpubReaderState? = null
            var controller: EpubPageTurnController? = null
            scene.setContent {
                state = rememberEpubReaderState(engine, EpubReadingRequest(file))?.getOrThrow()
                state?.let {
                    controller = rememberEpubPageTurn(it)
                    EpubReader(assertNotNull(controller))
                }
            }
            scene.renderUntil(surface) { state?.book?.currentPage != null }
            val book = assertNotNull(state).book
            val turn = assertNotNull(controller)
            check(book.turnPage(true))
            // 同章导航同步完成，宿主可以在组件观察到新位置前发出输入。
            book.goToChapter(0)
            check(turn.next())
            scene.renderUntil(surface) { !scene.hasInvalidations() }
            check(book.pageIndex == 1)
        }
    }

    @Test
    fun 动画拖动支持回弹取消和切换滚动() = withFixture { file, cache ->
        withReaderScene { scene, surface ->
            val engine = desktopEpubEngine(cache)
            val scrolling = mutableStateOf(false)
            val enabled = mutableStateOf(true)
            var state: EpubReaderState? = null
            var controller: EpubPageTurnController? = null
            scene.setContent {
                state = rememberEpubReaderState(engine, EpubReadingRequest(file))?.getOrThrow()
                state?.let {
                    controller = rememberEpubPageTurn(it)
                    val options = EpubReaderOptions(continuousScroll = scrolling.value)
                    EpubReader(assertNotNull(controller), options = options, enabled = enabled.value)
                }
            }
            scene.renderUntil(surface) { state?.book?.pageIndex == 0 }
            val turn = assertNotNull(controller)
            turn.startDrag()
            turn.dragBy(-0.5f)
            turn.endDrag(false)
            scene.renderUntil(surface) { turn.offset == 0f }
            check(state?.book?.pageIndex == 0)
            turn.startDrag()
            turn.dragBy(-0.5f)
            turn.endDrag(true)
            scene.renderUntil(surface) { state?.book?.pageIndex == 1 }
            check(turn.previous())
            turn.reset()
            enabled.value = false
            scene.renderUntil(surface) { !turn.enabled }
            check(!turn.next() && state?.book?.pageIndex == 1)
            enabled.value = true
            scrolling.value = true
            scene.renderUntil(surface) { state?.book?.scrolling?.enabled == true }
            check(!turn.previous() && !turn.waiting && !turn.error)
        }
    }

    @Test
    fun 覆盖拖动期间切换连续滚动会取消位移且切回后可继续翻页() = withFixture { file, cache ->
        withReaderScene { scene, surface ->
            val engine = desktopEpubEngine(cache)
            val scrolling = mutableStateOf(false)
            var controller: EpubPageTurnController? = null
            var state: EpubReaderState? = null
            scene.setContent {
                state = rememberEpubReaderState(engine, EpubReadingRequest(file))?.getOrThrow()
                state?.let {
                    controller = rememberEpubPageTurn(it)
                    EpubReader(assertNotNull(controller), options = EpubReaderOptions(continuousScroll = scrolling.value))
                }
            }
            scene.renderUntil(surface) { state?.book?.pageIndex == 0 }
            // 首页可读时第二页可能仍在排版，先确认能往返，再检查完整拖动位移。
            val book = assertNotNull(state).book
            check(book.turnPage(true) && book.turnPage(false))
            val turn = assertNotNull(controller)
            turn.startDrag()
            turn.dragBy(-0.5f)
            check(turn.offset == -0.5f)
            scrolling.value = true
            scene.renderUntil(surface) { state?.book?.scrolling?.enabled == true }
            check(!turn.enabled && !turn.next())
            scrolling.value = false
            scene.renderUntil(surface) { turn.enabled && state?.book?.pageIndex == 0 }
            check(turn.offset == 0f && turn.next())
            scene.renderUntil(surface) { state?.book?.pageIndex == 1 }
        }
    }

    @Test
    fun 组件更换引擎后禁用远程图不再显示旧缓存() = withFixture(
        firstBody = """<p>正文<img width="20" height="10" src="https://images.invalid/p.png"/></p>""",
    ) { file, cache ->
        withReaderScene { scene, surface ->
            val base = desktopEpubEngine(cache)
            val options = EpubImageOptions(
                decoder = EpubImageDecoder(decode = { ImageBitmap(20, 10) }),
                sources = EpubImageSources(loadRemote = { byteArrayOf(1) }),
            )
            val engine = mutableStateOf(base.withImages(options))
            var state: EpubReaderState? = null
            scene.setContent {
                state = rememberEpubReaderState(engine.value, EpubReadingRequest(file))?.getOrThrow()
                state?.let { EpubReader(it) }
            }
            scene.renderUntil(surface) { state?.book?.currentPage?.data?.images?.singleOrNull()?.bitmap != null }
            val old = state
            val offline = options.sources.copy(remote = EpubRemoteMode.Disabled)
            engine.value = base.withImages(options.copy(sources = offline))
            scene.renderUntil(surface) { state !== old && state?.book?.currentPage != null }
            val page = assertNotNull(state?.book?.currentPage)
            check("正文" in page.sourceText && page.data.images.single().bitmap == null)
        }
    }

    private fun withReaderScene(block: suspend (ComposeScene, Surface) -> Unit) = runBlocking {
        val scene = CanvasLayersComposeScene(size = IntSize(360, 480), coroutineContext = coroutineContext)
        val surface = Surface.makeRasterN32Premul(360, 480)
        try {
            block(scene, surface)
        } finally {
            scene.close()
            surface.close()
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
