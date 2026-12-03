package dev.composeepub.demo.ui

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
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
    fun `同章导航已经成功后旧翻页动画仍不可提交且后续翻页可用`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>"), positions) { reader, turn, clock ->
            val initial = assertNotNull(reader.currentCfi)
            assertTrue(turn.navigate(1))
            await { turn.offset != 0f }
            val target = "epubcfi(/6/2[chapter0]!/4/2/1:100)"
            reader.navigate(ReaderNavigationTarget.Cfi(target))
            assertEquals(ReaderNavigationState.Idle, reader.navigationState)
            assertEquals(target, reader.currentCfi)
            assertEquals(0f, turn.offset)
            assertNull(turn.target)
            clock.resume()
            repeat(40) { yield() }
            assertEquals(listOf(initial, target), positions)
            assertEquals(target, reader.currentCfi)
            assertTrue(turn.navigate(-1))
            await { reader.currentCfi != target && turn.offset == 0f }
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
        withTimeout(5_000) { while (!condition()) delay(1) }
    }

    private fun withTurn(
        bodies: List<String>,
        positions: MutableList<String>,
        decode: (ByteArray) -> ImageBitmap? = { null },
        test: suspend (ReaderSession, PageTurn, HoldingFrameClock) -> Unit,
    ) {
        val entries = progressBookEntries(bodies, "p { margin:0; font-size:16px; line-height:20px; }").toMutableMap()
        entries["OPS/block.png"] = byteArrayOf(1)
        withEpubBook(entries) { book ->
            val clock = HoldingFrameClock()
            runBlocking(clock) {
                val job = Job(coroutineContext[Job])
                val scope = CoroutineScope(coroutineContext + job)
                val fonts = BookFonts { null }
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
}

/** 第二帧后保持非零位移，测试明确放行；章节 IO、取消和提交仍走正式入口。 */
private class HoldingFrameClock : MonotonicFrameClock {
    private var time = 0L
    private var frame = 0
    private val resumed = CompletableDeferred<Unit>()
    fun resume() { resumed.complete(Unit) }
    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
        if (frame++ >= 2) resumed.await()
        delay(1)
        time += 16_666_667L
        return onFrame(time)
    }
}
