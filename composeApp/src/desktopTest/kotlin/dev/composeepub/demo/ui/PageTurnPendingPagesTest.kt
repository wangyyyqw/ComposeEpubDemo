package dev.composeepub.demo.ui

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.position.progressBookEntries
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 用真实字体加载闸门固定首批只有一页；测试可直接注入未修复的生产基线。 */
class PageTurnPendingPagesTest {
    @Test
    fun `未发布邻页时保留一次前进且重复请求只提交一页`() = withPendingTurn { f ->
        f.start()
        val initial = assertNotNull(f.reader.currentCfi)
        assertTrue(f.turn.navigate(1))
        assertTrue(f.turn.waiting, "已接受的前进必须立即进入等待，不能静默丢失")
        assertNull(f.turn.target, "未发布的页不能伪造成目标")
        assertTrue(f.turn.navigate(1))
        awaitPendingCondition { f.turn.offset < 0f }
        assertTrue(f.turn.waiting)
        assertTrue(f.turn.navigate(1))
        assertEquals(listOf(initial), f.positions)
        f.clock.resume()
        awaitPendingCondition { f.turn.offset == -0.28f }
        assertTrue(f.turn.waiting)
        assertNull(f.reader.adjacent(1))
        assertTrue(f.turn.navigate(1))

        f.gate.release.countDown()
        f.awaitComplete()
        awaitPendingCondition { f.reader.currentChapterPageNumber == 2 && f.turn.offset == 0f }
        f.finishFrames()
        assertEquals(0, f.reader.currentChapterIndex)
        assertEquals(2, f.reader.currentChapterPageNumber)
        assertEquals(listOf(initial, f.reader.currentCfi), f.positions)
        assertFalse(f.turn.waiting)
        assertFalse(f.turn.error)
    }

    @Test
    fun `堆叠覆盖等待目标页时保持当前纸面不动`() = withPendingTurn { f ->
        f.start()
        f.turn.mode = PageTurnMode.CoverStack
        val origin = assertNotNull(f.reader.currentPage)
        val initial = assertNotNull(f.reader.currentCfi)

        assertTrue(f.turn.navigate(1))
        awaitPendingCondition { f.turn.waiting }
        assertSame(origin, f.reader.currentPage)
        assertEquals(0f, f.turn.offset)
        assertNull(f.reader.pageAt(PageTarget(0, 1)))

        f.gate.release.countDown()
        f.awaitComplete()
        f.clock.resume()
        awaitPendingCondition { f.reader.currentChapterPageNumber == 2 && f.turn.offset == 0f }
        f.finishFrames()

        assertEquals(2, f.reader.currentChapterPageNumber)
        assertEquals(listOf(initial, f.reader.currentCfi), f.positions)
        assertFalse(f.turn.waiting)
        assertFalse(f.turn.error)
    }

    @Test
    fun `相同视口改变样式立即隐藏等待位移且旧请求不迟到`() =
        assertReflowDiscardsPending(IntSize(100, 40), CssReaderStyle(fontSize = 24f))

    @Test
    fun `改变视口立即隐藏等待位移且旧请求不迟到`() =
        assertReflowDiscardsPending(IntSize(140, 60))

    @Test
    fun `反向请求取消未发布邻页的前进意图`() = withPendingTurn { f ->
        f.start()
        val first = assertNotNull(f.reader.currentPage)
        val positions = f.positions.toList()
        assertTrue(f.turn.navigate(1))
        assertTrue(f.turn.waiting)
        awaitPendingCondition { f.turn.offset < 0f }
        assertTrue(f.turn.navigate(-1))
        assertFalse(f.turn.waiting)

        f.gate.release.countDown()
        f.awaitComplete()
        f.finishFrames()
        assertSame(first, f.reader.currentPage)
        assertEquals(positions, f.positions)
        assertEquals(0f, f.turn.offset)
        assertNull(f.turn.target)
    }

    @Test
    fun `菜单跳章替换未发布邻页的前进意图`() = withPendingTurn { f ->
        f.start()
        val initial = assertNotNull(f.reader.currentCfi)
        assertTrue(f.turn.navigate(1))
        assertTrue(f.turn.waiting)
        awaitPendingCondition { f.turn.offset < 0f }
        f.reader.jumpToChapter(1)
        assertEquals(0f, f.turn.offset)
        assertNull(f.turn.target)
        assertFalse(f.turn.waiting)
        assertTrue(f.reader.navigationState is ReaderNavigationState.Loading)
        assertFalse(f.turn.navigate(1))

        f.gate.release.countDown()
        f.clock.resume()
        awaitPendingCondition { f.reader.currentChapterIndex == 1 && f.reader.navigationState == ReaderNavigationState.Idle }
        f.awaitComplete(0)
        f.awaitComplete(1)
        f.finishFrames()
        assertEquals(1, f.reader.currentChapterIndex)
        assertEquals(1, f.reader.currentChapterPageNumber)
        assertEquals(listOf(initial, f.reader.currentCfi), f.positions)
        assertEquals(0f, f.turn.offset)
        assertFalse(f.turn.waiting)
    }

    @Test
    fun `关书取消作用域立即隐藏旧位移且不迟到保存位置`() = withPendingTurn { f ->
        f.start()
        val positions = f.positions.toList()
        val visible = assertNotNull(f.reader.currentPage)
        assertTrue(f.turn.navigate(1))
        assertTrue(f.turn.waiting)
        awaitPendingCondition { f.turn.offset < 0f }
        f.job.cancel()
        assertSame(visible, f.reader.currentPage, "已交付页保留只读，旧翻页交互仍须立即失效")
        assertEquals(0f, f.turn.offset)
        assertNull(f.turn.target)
        assertFalse(f.turn.waiting)

        f.gate.release.countDown()
        f.clock.resume()
        withTimeout(5_000) { f.job.join() }
        f.finishFrames()
        assertEquals(positions, f.positions)
        assertNull(f.reader.pageAt(PageTarget(0, 1)))
        assertNull(f.reader.pageAt(PageTarget(0, null)))
    }

    @Test
    fun `真实书尾的前进不等待不越界也不重复保存`() = withPendingTurn { f ->
        f.start()
        f.gate.release.countDown()
        f.awaitComplete(0)
        f.awaitComplete(1)
        f.reader.jumpToChapter(1)
        awaitPendingCondition { f.reader.currentChapterIndex == 1 && f.reader.navigationState == ReaderNavigationState.Idle }
        assertSame(f.reader.pageAt(PageTarget(1, null)), f.reader.currentPage)
        assertNull(f.reader.adjacent(1))
        val positions = f.positions.toList()
        repeat(2) {
            assertTrue(f.turn.navigate(1))
            assertFalse(f.turn.waiting)
            assertEquals(0f, f.turn.offset)
            assertNull(f.turn.target)
        }
        f.finishFrames()
        assertEquals(1, f.reader.currentChapterIndex)
        assertEquals(1, f.reader.currentChapterPageNumber)
        assertEquals(positions, f.positions)
    }

    @Test
    fun `后续分页失败结束等待并保留首稳定页`() = withPendingTurn { f ->
        f.start()
        val first = assertNotNull(f.reader.currentPage)
        val positions = f.positions.toList()
        assertTrue(f.turn.navigate(1))
        assertTrue(f.turn.waiting)
        awaitPendingCondition { f.turn.offset < 0f }
        f.gate.fail = true
        f.gate.release.countDown()
        awaitPendingCondition { f.reader.currentChapterFailed }
        f.finishFrames()
        assertFalse(f.turn.waiting)
        assertEquals(0f, f.turn.offset)
        assertSame(first, f.reader.currentPage)
        assertEquals(positions, f.positions)
        assertNull(f.reader.adjacent(1))
    }

    private fun assertReflowDiscardsPending(viewport: IntSize, style: CssReaderStyle? = null) = withPendingTurn { f ->
        f.start()
        val initial = assertNotNull(f.reader.currentCfi)
        assertTrue(f.turn.navigate(1))
        assertTrue(f.turn.waiting)
        awaitPendingCondition { f.turn.offset < 0f }
        f.reader.setViewport(viewport, f.measurer, style)
        assertEquals(0f, f.turn.offset)
        assertNull(f.turn.target)
        assertFalse(f.turn.waiting)

        f.gate.release.countDown()
        f.clock.resume()
        f.awaitComplete()
        f.finishFrames()
        assertEquals(initial, f.reader.currentCfi)
        assertEquals(listOf(initial), f.positions)
        assertEquals(viewport.width, f.reader.currentPage?.viewportWidth)
        assertEquals(0f, f.turn.offset)
        assertNull(f.turn.target)
        assertFalse(f.turn.waiting)
        assertTrue(f.turn.navigate(1), "旧请求失效后仍能接受新翻页")
        awaitPendingCondition { f.positions.size == 2 && f.turn.offset == 0f }
        assertEquals(2, f.reader.currentChapterPageNumber)
        assertEquals(listOf(initial, f.reader.currentCfi), f.positions)
    }
}

private fun withPendingTurn(test: suspend (PendingTurnFixture) -> Unit) = withEpubBook(pendingTurnEntries()) { book ->
    val clock = PendingTurnFrameClock()
    runBlocking(clock) {
        val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
        val fixture = PendingTurnFixture(book, scope, clock)
        try { test(fixture) }
        finally {
            fixture.gate.release.countDown()
            clock.resume()
            fixture.job.cancelAndJoin()
            fixture.fonts.close()
        }
    }
}

private suspend fun awaitPendingCondition(predicate: () -> Boolean) = withTimeout(5_000) {
    while (true) {
        Snapshot.sendApplyNotifications()
        if (predicate()) break
        delay(1)
    }
}

private class PendingTurnGate {
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    var fail = false

    fun awaitRelease() {
        started.complete(Unit)
        check(release.await(5, TimeUnit.SECONDS)) { "后文分页字体闸门未释放" }
        check(!fail) { "测试注入后文分页失败" }
    }
}

private class PendingTurnFixture(book: EpubBook, scope: CoroutineScope, val clock: PendingTurnFrameClock) {
    val job = checkNotNull(scope.coroutineContext[Job])
    val gate = PendingTurnGate()
    private val nextGate = AtomicReference<PendingTurnGate?>(gate)
    val fonts = BookFonts { request ->
        if (request.style == FontStyle.Italic) nextGate.getAndSet(null)?.awaitRelease()
        LoadedBookFont(Font("serif", request.weight, request.style)) {}
    }
    val positions = mutableListOf<String>()
    private val resolver = createFontFamilyResolver()
    val measurer = TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr)
    val reader = ReaderSession(book, { error("纯文字不解图") }, fonts, lazyOf(resolver), scope,
        onPositionChanged = { positions += it })
    val turn = PageTurn(reader, scope).apply { mode = PageTurnMode.SlideHorizontal }

    suspend fun start() {
        reader.setViewport(IntSize(100, 40), measurer)
        withTimeout(5_000) { gate.started.await() }
        awaitPendingCondition { reader.currentPage != null }
        assertEquals(1L, gate.release.count)
        assertEquals(1, reader.currentChapterPageNumber)
        assertNotNull(reader.pageAt(PageTarget(0, 0)))
        assertNull(reader.pageAt(PageTarget(0, 1)), "闸门必须将首批固定为恰好一页")
        assertNull(reader.pageAt(PageTarget(0, null)), "整章尚未完成")
        assertNull(reader.adjacent(1), "不能提前越过未完成的本章")
        assertEquals(listOf(reader.currentCfi), positions)
    }

    suspend fun awaitComplete(chapter: Int = 0) =
        awaitPendingCondition { reader.pageAt(PageTarget(chapter, null)) != null }

    suspend fun finishFrames() {
        clock.resume()
        repeat(32) { clock.withFrameNanos {} }
    }
}

/** 只放行首两帧以停住非零位移，恢复后按真实单调帧时钟推进。 */
private class PendingTurnFrameClock : MonotonicFrameClock {
    private var time = 0L
    private var frame = 0
    private val resumed = CompletableDeferred<Unit>()
    fun resume() { resumed.complete(Unit) }

    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
        if (frame++ >= 2) resumed.await()
        delay(1)
        time += 16_666_667L
        val result = onFrame(time)
        Snapshot.sendApplyNotifications()
        return result
    }
}

private fun pendingTurnEntries(): Map<String, ByteArray> = progressBookEntries(listOf(
    "<p style='break-after:page'>首页</p><p id='gate'>${"后文 abcd ".repeat(20)}</p><p>尾页</p>", "<p>下一章</p>",
), """
    @font-face { font-family:one; src:url(one.otf) }
    @font-face { font-family:two; src:url(two.otf); font-style:italic }
    html,body,p { margin:0;padding:0 } p { font-family:one;font-size:16px;line-height:20px }
    #gate { font-family:two;font-style:italic }
""".trimIndent()).toMutableMap().apply {
    this["OPS/book.opf"] = getValue("OPS/book.opf").decodeToString().replace("</manifest>",
        "<item id='one' href='one.otf' media-type='font/otf'/><item id='two' href='two.otf' media-type='font/otf'/></manifest>").encodeToByteArray()
    val sfnt = ByteArray(28).also { it[1] = 1; it[5] = 1; it[23] = 28 }
    this["OPS/one.otf"] = sfnt
    this["OPS/two.otf"] = sfnt
}
