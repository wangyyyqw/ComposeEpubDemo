package dev.composeepub.demo.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import dev.composeepub.demo.position.progressBookEntries
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import org.jetbrains.skia.Surface
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PageTurnTest {
    @Test
    fun `覆盖动画期间四次前进和两次后退逐一提交相邻页`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>"), positions) { reader, turn, clock ->
            await { reader.pageAt(PageTarget(0, 4)) != null }
            assertTrue(turn.navigate(1))
            await { turn.offset < 0f }
            repeat(3) { assertTrue(turn.navigate(1)) }
            repeat(2) { assertTrue(turn.navigate(-1)) }
            assertEquals(1, positions.size)
            clock.resume()
            await { reader.currentChapterPageNumber == 3 && turn.offset == 0f && positions.size == 7 }
            assertEquals(5, positions.take(5).distinct().size)
            assertEquals(listOf(positions[3], positions[2]), positions.takeLast(2))
            assertEquals(positions[2], reader.currentCfi)
        }
    }

    @Test
    fun `跨章排队在书尾停止且不把余下方向带给下一次输入`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>甲</p>", "<p>乙</p>", "<p>丙</p>"), positions) { reader, turn, clock ->
            await { reader.pageAt(PageTarget(1, 0)) != null }
            repeat(3) { assertTrue(turn.navigate(1)) }
            assertTrue(turn.navigate(-1))
            clock.resume()
            await { reader.currentChapterIndex == 2 && turn.offset == 0f }
            assertEquals(3, positions.size)
            assertTrue(turn.navigate(-1))
            await { reader.currentChapterIndex == 1 && turn.offset == 0f }
            assertEquals(positions[1], positions.last())
            assertEquals(4, positions.size)
        }
    }

    @Test
    fun `重置清空排队方向且3D动画期间不接受新翻页`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>"), positions) { reader, turn, clock ->
            await { reader.pageAt(PageTarget(0, 3)) != null }
            repeat(3) { assertTrue(turn.navigate(1)) }
            await { turn.offset < 0f }
            turn.reset()
            turn.mode = PageTurnMode.Simulation3d
            turn.updatePaperSize(Size(80f, 50f))
            assertTrue(turn.navigate(1))
            turn.navigate(-1)
            clock.resume()
            await { reader.currentChapterPageNumber == 2 && turn.offset == 0f }
            assertEquals(2, positions.size)
        }
    }

    @Test
    fun `接续模式向目标方向过渡并提交相邻页`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>"), positions) { reader, turn, clock ->
            turn.mode = PageTurnMode.Continuation
            await { reader.adjacent(1)?.let { reader.pageAt(it) != null } == true }
            val initial = assertNotNull(reader.currentCfi)

            assertTrue(turn.navigate(1))
            await { turn.offset < 0f }
            clock.resume()
            await { reader.currentCfi != initial && turn.offset == 0f }

            assertEquals(2, positions.size)
            assertEquals(reader.currentCfi, positions.last())
        }
    }

    @Test
    fun `3D模式将角点与中央抓点投影到右页缘圆柱网格`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>"), positions) { reader, turn, _ ->
            turn.mode = PageTurnMode.Simulation3d
            turn.updatePaperSize(Size(80f, 50f))
            await { reader.adjacent(1)?.let { reader.pageAt(it) != null } == true }

            turn.startDrag(Offset(75f, 2f), Size(80f, 50f))
            turn.dragBy(-0.4f, Offset(43f, 4f))
            val corner = assertNotNull(turn.curl3dGeometry(Size(80f, 50f)))
            assertEquals(Offset(80f, 0f), corner.grab)
            assertEquals(Offset(43f, 4f), corner.touch)
            assertTrue(corner.active)
            assertTrue(corner.vertices.any { it.height > 0f })

            turn.startDrag(Offset(40f, 25f), Size(80f, 50f))
            turn.dragBy(-0.2f, Offset(25f, 45f))
            val center = assertNotNull(turn.curl3dGeometry(Size(80f, 50f)))
            assertEquals(Offset(80f, 25f), center.grab)
            assertEquals(Offset(25f, 25f), center.touch)
        }
    }

    @Test
    fun `贝塞尔模式跟随真实触点并在释放后提交目标页`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>"), positions) { reader, turn, clock ->
            turn.mode = PageTurnMode.SimulationBessel
            turn.updatePaperSize(Size(80f, 50f))
            await { reader.adjacent(1)?.let { reader.pageAt(it) != null } == true }
            val initial = assertNotNull(reader.currentCfi)

            turn.startDrag(Offset(75f, 2f), Size(80f, 50f))
            turn.dragBy(-0.4f, Offset(43f, 4f))
            val geometry = assertNotNull(turn.besselGeometry(Size(80f, 50f)))
            assertEquals(43f, geometry.a.x)
            assertTrue(geometry.top)
            assertEquals(-0.4f, turn.offset)

            turn.endDrag(commit = true)
            clock.resume()
            await { reader.currentCfi != initial && turn.offset == 0f }

            assertEquals(2, positions.size)
            assertNull(turn.besselGeometry(Size(80f, 50f)))
        }
    }

    @Test
    fun `无动画就绪点击和拖拽直接提交且拖动仍跟手`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>"), positions) { reader, turn, clock ->
            turn.noAnimationPageTurn = true
            val initial = assertNotNull(reader.currentCfi)
            await { reader.adjacent(1) != null }
            val firstTarget = assertNotNull(reader.adjacent(1))
            await { reader.pageAt(firstTarget) != null }
            assertTrue(turn.navigate(1))
            await { reader.currentCfi != initial }
            assertEquals(firstTarget.pageIndex, reader.currentChapterPageNumber?.minus(1))
            assertEquals(0f, turn.offset)

            await { reader.adjacent(1) != null }
            val next = assertNotNull(reader.adjacent(1))
            await { reader.pageAt(next) != null }
            val beforeDrag = reader.currentCfi
            turn.startDrag()
            turn.dragBy(-0.4f)
            assertEquals(-0.4f, turn.offset)
            turn.endDrag(commit = true)
            await { reader.currentCfi != beforeDrag }
            assertEquals(next.pageIndex, reader.currentChapterPageNumber?.minus(1))
            assertEquals(0f, turn.offset)
            assertEquals(3, positions.size)
            assertEquals(0, clock.frameCount)
        }
    }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun `Compose偏好重组更新PageTurn设置并直接提交翻页`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>"), positions) { reader, _, clock ->
            val noAnimation = mutableStateOf(false)
            var turn: PageTurn? = null
            var appliedPreference: Boolean? = null
            val scene = CanvasLayersComposeScene(size = IntSize(640, 800), coroutineContext = coroutineContext)
            try {
                Surface.makeRasterN32Premul(640, 800).use { surface ->
                    suspend fun renderPreference() = withTimeout(5_000) {
                        do {
                            scene.render(surface.canvas.asComposeCanvas(), System.nanoTime())
                            yield()
                        } while (appliedPreference != noAnimation.value || scene.hasInvalidations())
                    }
                    scene.setContent {
                        turn = rememberReaderPageTurn(reader, noAnimation.value)
                        SideEffect { appliedPreference = noAnimation.value }
                    }
                    renderPreference()
                    val pageTurn = assertNotNull(turn)
                    assertFalse(pageTurn.noAnimationPageTurn)

                    noAnimation.value = true
                    renderPreference()
                    assertTrue(pageTurn.noAnimationPageTurn)

                    val initial = assertNotNull(reader.currentCfi)
                    await { reader.adjacent(1) != null }
                    val target = assertNotNull(reader.adjacent(1))
                    await { reader.pageAt(target) != null }
                    assertTrue(pageTurn.navigate(1))
                    await { reader.currentCfi != initial }
                    assertEquals(0f, pageTurn.offset)
                    assertEquals(2, positions.size)
                    assertEquals(0, clock.frameCount)
                }
            } finally {
                scene.close()
            }
        }
    }

    @Test
    @OptIn(InternalComposeUiApi::class)
    fun `覆盖翻页纸面鼠标短拖回弹且随后长拖只提交一次`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(200)}</p>"), positions) { reader, turn, clock ->
            val size = IntSize(360, 480)
            val scene = CanvasLayersComposeScene(size = size, density = Density(1f), coroutineContext = coroutineContext)
            try {
                Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
                    val version = reader.navigationVersion
                    scene.setContent {
                        ReaderPaper(reader, turn, Modifier.fillMaxSize(), ReaderPreferences(showDeviceStatus = false),
                            ReaderPaperInteraction({ error("拖动不应打开菜单") }, enabled = true))
                    }
                    await {
                        scene.render(surface.canvas.asComposeCanvas(), System.nanoTime())
                        reader.navigationVersion != version && reader.currentPage != null &&
                            reader.adjacent(1)?.let { reader.pageAt(it) != null } == true
                    }
                    clock.resume()
                    checkMouseDrag(scene, reader, turn, positions)
                }
            } finally { scene.close() }
        }
    }

    @OptIn(InternalComposeUiApi::class)
    private suspend fun checkMouseDrag(
        scene: ComposeScene, reader: ReaderSession, turn: PageTurn, positions: List<String>,
    ) {
        val initial = assertNotNull(reader.currentCfi)
        val saved = positions.toList()
        val page = assertNotNull(reader.currentPageIndex)
        var time = 0L
        fun mouse(type: PointerEventType, x: Float) {
            time += 32
            scene.sendPointerEvent(type, Offset(x, 240f), timeMillis = time, type = PointerType.Mouse,
                buttons = PointerButtons(if (type == PointerEventType.Release) 0 else 1))
        }
        mouse(PointerEventType.Press, 330f)
        mouse(PointerEventType.Move, 270f)
        assertTrue(turn.offset in -0.24f..<0f)
        mouse(PointerEventType.Release, 270f)
        await { turn.offset == 0f }
        assertEquals(initial, reader.currentCfi)
        assertEquals(saved, positions)
        mouse(PointerEventType.Press, 330f)
        mouse(PointerEventType.Move, 100f)
        mouse(PointerEventType.Release, 100f)
        await { reader.currentCfi != initial && turn.offset == 0f }
        assertEquals(page + 1, reader.currentPageIndex)
        assertEquals(saved + assertNotNull(reader.currentCfi), positions)
    }

    @Test
    fun `覆盖翻页长拖被取消时回弹且不提交进度`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>"), positions) { reader, turn, clock ->
            await { reader.adjacent(1)?.let { reader.pageAt(it) != null } == true }
            val initial = reader.currentCfi
            val saved = positions.toList()
            turn.startDrag()
            turn.dragBy(-0.4f)
            assertNotNull(turn.target)
            turn.endDrag(commit = false)
            await { clock.frameCount > 2 }
            assertTrue(turn.offset < 0f)
            clock.resume()
            await { turn.offset == 0f }
            assertNull(turn.target)
            assertEquals(initial, reader.currentCfi)
            assertEquals(saved, positions)
        }
    }

    @Test
    fun `无动画拖拽取消恢复位移且不提交`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>"), positions) { reader, turn, clock ->
            turn.noAnimationPageTurn = true
            val initial = assertNotNull(reader.currentCfi)
            val initialPositions = positions.toList()
            await { reader.adjacent(1)?.let { reader.pageAt(it) != null } == true }

            turn.startDrag()
            turn.dragBy(-0.4f)
            assertEquals(-0.4f, turn.offset)
            turn.endDrag(commit = false)

            assertEquals(0f, turn.offset)
            assertEquals(initial, reader.currentCfi)
            assertEquals(initialPositions, positions)
            assertEquals(0, clock.frameCount)
        }
    }

    @Test
    fun `无动画等待未发布邻页时不改位移且就绪后直接提交`() = withPendingPageTurn { reader, turn, positions, gate, clock ->
        try {
            val initial = assertNotNull(reader.currentCfi)
            assertNull(reader.pageAt(PageTarget(0, 1)))
            turn.noAnimationPageTurn = true
            assertTrue(turn.navigate(1))
            assertTrue(turn.waiting)
            assertEquals(0f, turn.offset)
            assertEquals(listOf(initial), positions)

            gate.countDown()
            await { reader.currentChapterPageNumber == 2 && reader.currentCfi != initial }
            assertEquals(0f, turn.offset)
            assertFalse(turn.waiting)
            assertEquals(2, positions.size)
            assertEquals(0, clock.frameCount)
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun `无动画目标分页失败不提交且不运行程序动画`() = withPendingPageTurn(failPage = true) { reader, turn, positions, gate, clock ->
        val initial = assertNotNull(reader.currentCfi)
        val initialPositions = positions.toList()
        val target = assertNotNull(reader.adjacent(1))
        assertNull(reader.pageAt(target))
        turn.noAnimationPageTurn = true
        assertTrue(turn.navigate(1))
        assertTrue(turn.waiting)
        assertEquals(0f, turn.offset)

        gate.countDown()
        await { reader.failed(target) && turn.error }

        assertTrue(turn.error)
        assertFalse(turn.waiting)
        assertEquals(initial, reader.currentCfi)
        assertEquals(initialPositions, positions)
        assertEquals(0f, turn.offset)
        assertEquals(0, clock.frameCount)
    }

    @Test
    fun `无动画等待期间菜单导航使旧翻页失效`() = withPendingPageTurn { reader, turn, positions, gate, clock ->
        try {
            val initial = assertNotNull(reader.currentCfi)
            turn.noAnimationPageTurn = true
            assertTrue(turn.navigate(1))
            assertTrue(turn.waiting)
            assertEquals(0f, turn.offset)

            reader.jumpToChapter(0)
            val menuPosition = reader.currentCfi
            assertEquals(initial, menuPosition)
            val afterMenuNavigation = positions.toList()
            gate.countDown()
            await { reader.pageAt(PageTarget(0, 1)) != null }
            repeat(40) { yield() }
            assertEquals(0, reader.currentChapterIndex)
            assertEquals(menuPosition, reader.currentCfi)
            assertEquals(afterMenuNavigation, positions)
            assertEquals(0, clock.frameCount)
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun `同章导航已经成功后旧翻页动画仍不可提交且后续翻页可用`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>"), positions) { reader, turn, clock ->
            val initial = assertNotNull(reader.currentCfi)
            assertTrue(turn.navigate(1))
            await { turn.offset != 0f }
            val target = "epubcfi(/6/2[chapter0]!/4/2/1:100)"
            reader.navigate(ReaderNavigationTarget.Cfi(target))
            assertEquals(ReaderNavigationState.Idle, reader.navigationState)
            assertEquals(target, reader.readingCfi)
            assertEquals(0f, turn.offset)
            assertNull(turn.target)
            clock.resume()
            repeat(40) { yield() }
            assertEquals(listOf(initial, target), positions)
            assertEquals(target, reader.readingCfi)
            assertTrue(turn.navigate(-1))
            await { reader.readingCfi != target && turn.offset == 0f }
            assertEquals(3, positions.size)
        }
    }

    @Test
    fun `导航等待消费翻页与拖动并在远章成功后丢弃旧翻页结果`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>", "<p>中章</p>", "<p>目标</p><img src=\"block.png\"/>"), positions,
            decode = {
                started.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS)) { "测试未释放导航图片解码" }
                null
            }) { reader, turn, clock ->
            try {
                val initial = reader.currentCfi
                turn.navigate(1)
                await { turn.offset != 0f }
                reader.jumpToChapter(2)
                withTimeout(5_000) { started.await() }
                assertTrue(reader.navigationState is ReaderNavigationState.Loading)
                assertFalse(turn.navigate(1))
                turn.startDrag()
                turn.dragBy(-0.8f)
                turn.endDrag(true)
                assertEquals(0f, turn.offset)
                assertEquals(initial, reader.currentCfi)
                clock.resume()
                release.countDown()
                await { reader.navigationState == ReaderNavigationState.Idle }
                repeat(40) { yield() }
                assertEquals(2, reader.currentChapterIndex)
                assertEquals(listOf(initial, reader.currentCfi), positions)
                assertEquals(0f, turn.offset)
            } finally {
                release.countDown()
            }
        }
    }

    @Test
    fun `相同视口改变阅读样式立即废弃旧翻页动画`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>"), positions) { reader, turn, clock ->
            val initial = assertNotNull(reader.currentCfi)
            assertTrue(turn.navigate(1))
            await { turn.offset != 0f }
            val measurer = TextMeasurer(reader.fontResolver, Density(1f), LayoutDirection.Ltr)
            reader.setViewport(IntSize(80, 50), measurer, CssReaderStyle(fontSize = 24f))
            assertEquals(0f, turn.offset)
            assertNull(turn.target)
            clock.resume()
            await { reader.currentPage != null }
            repeat(40) { yield() }
            assertEquals(initial, reader.currentCfi)
            assertEquals(listOf(initial), positions)
        }
    }

    @Test
    fun `视口变化立即隐藏旧翻页位移和目标且旧动画不会提交`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>"), positions) { reader, turn, clock ->
            val initial = assertNotNull(reader.currentCfi)
            assertTrue(turn.navigate(1))
            await { turn.offset != 0f }
            assertNotNull(turn.target)
            reader.setViewport(IntSize(100, 70), TextMeasurer(reader.fontResolver, Density(1f), LayoutDirection.Ltr))
            assertEquals(0f, turn.offset)
            assertNull(turn.target)
            clock.resume()
            await { reader.currentPage != null }
            repeat(40) { yield() }
            assertEquals(initial, reader.currentCfi)
            assertEquals(listOf(initial), positions)
            assertTrue(turn.navigate(1))
            await { positions.size == 2 && turn.offset == 0f }
        }
    }

    private suspend fun await(condition: () -> Boolean) {
        withTimeout(5_000) { while (!condition()) { Snapshot.sendApplyNotifications(); delay(1) } }
    }

    private fun withTurn(
        bodies: List<String>,
        positions: MutableList<String>,
        decode: (ByteArray) -> ImageBitmap? = { null },
        readerCss: String = "p { margin:0; font-size:16px; line-height:20px; }",
        fontLoader: ((BookFontRequest) -> LoadedBookFont?)? = null,
        test: suspend (ReaderSession, PageTurn, HoldingFrameClock) -> Unit,
    ) {
        val entries = progressBookEntries(bodies, readerCss).toMutableMap()
        entries["OPS/block.png"] = byteArrayOf(1)
        if (fontLoader != null) {
            entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString()
                .replace("</manifest>", "<item id='one' href='one.otf' media-type='font/otf'/><item id='two' href='two.otf' media-type='font/otf'/></manifest>")
                .encodeToByteArray()
            val sfnt = ByteArray(28).also { it[1] = 1; it[5] = 1; it[23] = 28 }
            entries["OPS/one.otf"] = sfnt
            entries["OPS/two.otf"] = sfnt
        }
        withEpubBook(entries) { book ->
            val clock = HoldingFrameClock()
            runBlocking(clock) {
                val job = Job(coroutineContext[Job])
                val scope = CoroutineScope(coroutineContext + job)
                val fonts = BookFonts { request -> fontLoader?.invoke(request) }
                val resolver = createFontFamilyResolver()
                val reader = ReaderSession(book, decode, fonts, lazyOf(resolver), scope, onPositionChanged = { positions += it })
                try {
                    reader.setViewport(IntSize(80, 50), TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr))
                    await { reader.currentPage != null }
                    test(reader, PageTurn(reader, scope), clock)
                } finally {
                    job.cancelAndJoin()
                    fonts.close()
                }
            }
        }
    }

    private fun withPendingPageTurn(
        failPage: Boolean = false,
        test: suspend (ReaderSession, PageTurn, MutableList<String>, CountDownLatch, HoldingFrameClock) -> Unit,
    ) {
        val started = CompletableDeferred<Unit>()
        val gate = CountDownLatch(1)
        val positions = mutableListOf<String>()
        val bodies = if (failPage) listOf(
            "<p>首页</p>",
            "<p id='gate' style='font-family:two;font-style:italic'>${"后文 abcd ".repeat(20)}</p>",
        ) else listOf("<p style='break-after:page'>首页</p><p id='gate'>${"后文 abcd ".repeat(20)}</p>")
        withTurn(
            bodies,
            positions,
            readerCss = """
                @font-face { font-family:one; src:url(one.otf) }
                @font-face { font-family:two; src:url(two.otf); font-style:italic }
                html,body,p { margin:0; padding:0 }
                p { font-family:one; font-size:16px; line-height:20px }
                #gate { font-family:two; font-style:italic }
            """.trimIndent(),
            fontLoader = { request ->
                if (request.style == FontStyle.Italic) {
                    started.complete(Unit)
                    check(gate.await(5, TimeUnit.SECONDS)) { "测试未释放后文字体闸门" }
                    if (failPage) error("测试：后文分页失败")
                }
                LoadedBookFont(Font("serif", request.weight, request.style)) {}
            },
        ) { reader, turn, clock ->
            try {
                await { reader.currentPage != null }
                withTimeout(5_000) { started.await() }
                assertEquals(1, reader.currentChapterPageNumber)
                if (failPage) await { reader.adjacent(1) != null }
                test(reader, turn, positions, gate, clock)
            } finally {
                gate.countDown()
            }
        }
    }
}

/** 第二帧后保持非零位移，测试明确放行；章节 IO、取消和提交仍走正式入口。 */
private class HoldingFrameClock : MonotonicFrameClock {
    private var time = 0L
    private var frame = 0
    private val resumed = CompletableDeferred<Unit>()
    val frameCount: Int get() = frame
    fun resume() { resumed.complete(Unit) }
    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
        if (frame++ >= 2) resumed.await()
        delay(1)
        time += 16_666_667L
        return onFrame(time)
    }
}
