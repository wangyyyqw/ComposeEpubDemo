@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package dev.composeepub.demo.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ReaderPosition
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 真实指针事件驱动正式 LazyColumn，消费位移的同一调用栈立即保存，不等待 snapshotFlow。 */
class ReaderLastFrameSnapshotTest {
    @Test
    fun 禁用时停止惯性且程序调整列表不沿用上一轮用户位移() = withLastFrameSession { reader, _, positions ->
        withPaperScene(reader, cssSize = IntSize(240, 280)) { paper ->
            paper.settle()
            paper.drag(Offset(120f, 230f), Offset(120f, 80f))
            assertTrue(paper.list.isScrollInProgress, "切换前须仍处于惯性滚动")
            reader.flushScrollPosition()
            val saved = positions.last()
            assertTrue(paper.list.canScrollBackward)
            positions.clear()

            paper.enabled.value = false
            paper.frame()
            val frozen = paper.viewport()
            paper.settle()
            assertEquals(frozen, paper.viewport())
            paper.list.scrollToItem(0)
            paper.settle()
            reader.flushScrollPosition()
            paper.enabled.value = true
            paper.settle()
            reader.flushScrollPosition()
            assertEquals(saved, reader.currentPosition)
            assertTrue(positions.isEmpty())
        }
    }

    @Test
    fun 禁用时允许程序回位但拖动不改变视口或提交进度() = withLastFrameSession { reader, book, positions ->
        withPaperScene(reader, cssSize = IntSize(240, 280)) { paper ->
            paper.enabled.value = false
            paper.settle()
            val run = reader.scrollPages.last().segment.content.lines.last().sourceRuns.last()
            val target = assertNotNull(ChapterCfiIndex(book.loadChapter(0)).pointAt(run.domPath, run.domStart))
            reader.navigate(ReaderNavigationTarget.Cfi(target))
            assertNotNull(reader.scrollRestorePosition)
            paper.settle()
            assertEquals(target, reader.readingCfi)
            assertTrue(paper.list.canScrollBackward)
            val restored = paper.viewport()
            val saved = assertNotNull(reader.currentPosition)
            positions.clear()

            val from = Offset(120f, 80f)
            val to = Offset(120f, 230f)
            paper.drag(from, to)
            paper.settle()
            reader.flushScrollPosition()
            assertEquals(restored, paper.viewport())
            assertEquals(saved, reader.currentPosition)
            assertTrue(positions.isEmpty())

            paper.enabled.value = true
            paper.settle()
            paper.drag(from, to)
            paper.settle()
            assertNotEquals(restored, paper.viewport())
            paper.until { positions.lastOrNull() == reader.currentPosition }
            assertSavedViewport(paper.viewport(), positions.last())
        }
    }

    @Test
    fun `真实指针消费位移后同栈flush保存最新纸面像素和完整回调`() = withLastFrameSession { reader, _, positions ->
        for (density in listOf(1f, 2f)) {
            lateinit var paper: ScrollPaperScene
            val captured = mutableListOf<Pair<ReaderScrollViewport, ReaderPosition?>>()
            val observe = observeUserConsumption {
                val actual = paper.viewport()
                reader.flushScrollPosition()
                captured += actual to positions.lastOrNull()
            }
            withPaperScene(reader, density, IntSize(240, 280), observe) {
                paper = it
                paper.settle()
                val before = assertNotNull(reader.currentPosition)
                paper.drag(Offset(paper.size.width / 2f, paper.size.height * .8f),
                    Offset(paper.size.width / 2f, paper.size.height * .2f))
                assertTrue(captured.isNotEmpty(), "必须由正式列表实际消费真实指针位移")
                assertTrue(captured.any { (_, saved) -> saved != before })
                captured.forEach { (actual, saved) -> assertSavedViewport(actual, saved) }
            }
        }
    }

    @Test
    fun `真实手势结束后立即flush仍保留最后消费位置`() = withLastFrameSession { reader, _, positions ->
        lateinit var paper: ScrollPaperScene
        val ended = mutableListOf<ReaderScrollViewport>()
        val observe = Modifier.nestedScroll(object : NestedScrollConnection {
            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                assertFalse(paper.list.isScrollInProgress, "惯性完成回调中列表已停止")
                val actual = paper.viewport()
                reader.flushScrollPosition()
                assertSavedViewport(actual, reader.currentPosition)
                ended += actual
                return Velocity.Zero
            }
        })
        withPaperScene(reader, cssSize = IntSize(240, 280), modifier = observe) {
            paper = it
            paper.settle()
            paper.drag(Offset(120f, 230f), Offset(120f, 90f))
            paper.settle()
            assertTrue(ended.isNotEmpty(), "必须经过真实手势释放及惯性完成回调")
            assertFalse(paper.list.isScrollInProgress, "须为手势和惯性已结束的真实列表")
            val actual = paper.viewport()
            reader.flushScrollPosition()
            assertSavedViewport(actual, reader.currentPosition)
            assertEquals(reader.currentPosition, positions.last())
        }
    }

    @Test
    fun `真实鼠标滚轮消费的同栈flush也保存最新像素`() = withLastFrameSession { reader, _, positions ->
        lateinit var paper: ScrollPaperScene
        val captured = mutableListOf<Pair<ReaderScrollViewport, ReaderPosition?>>()
        val observe = observeUserConsumption {
            val actual = paper.viewport()
            reader.flushScrollPosition()
            captured += actual to positions.lastOrNull()
        }
        withPaperScene(reader, density = 2f, cssSize = IntSize(240, 280), modifier = observe) {
            paper = it
            paper.settle()
            paper.scene.sendPointerEvent(PointerEventType.Scroll, Offset(240f, 280f),
                scrollDelta = Offset(0f, 2f), type = PointerType.Mouse, timeMillis = 1000)
            paper.until { captured.isNotEmpty() }
            captured.forEach { (actual, saved) -> assertSavedViewport(actual, saved) }
        }
    }

    @Test
    fun `短末页程序恢复钳制和静止flush不漂移保存目标`() = withLastFrameSession { reader, book, positions ->
        withPaperScene(reader, cssSize = IntSize(240, 280)) { paper ->
            paper.settle()
            val last = reader.scrollPages.last()
            assertTrue(last.segment.extent < paper.cssSize.height)
            val run = last.segment.content.lines.last().sourceRuns.last()
            val target = assertNotNull(ChapterCfiIndex(book.loadChapter(0)).pointAt(run.domPath, run.domStart))
            reader.navigate(ReaderNavigationTarget.Cfi(target))
            val saved = assertNotNull(reader.currentPosition)
            paper.settle()
            val actual = paper.viewport()
            assertNotEquals(saved.pageHint?.pageIndex to saved.pageHint?.scrollOffset, actual.pageIndex to actual.offset,
                "必须实际触发短末页钳制")
            val count = positions.size
            repeat(3) { reader.flushScrollPosition(); paper.frame() }
            assertEquals(saved, reader.currentPosition)
            assertEquals(count, positions.size)
            paper.list.scrollToItem(0, 0)
            reader.flushScrollPosition()
            assertEquals(saved, reader.currentPosition, "程序列表移动不能冒充用户消费")
        }
    }

    @Test
    fun `导航后旧窗口未重组时flush拒绝旧代次纸面`() = withLastFrameSession { reader, book, _ ->
        withPaperScene(reader, cssSize = IntSize(240, 280)) { paper ->
            paper.settle()
            paper.drag(Offset(120f, 230f), Offset(120f, 80f))
            paper.settle()
            val old = paper.viewport()
            val target = assertNotNull(ChapterCfiIndex(book.loadChapter(0)).pointAt(listOf(1, 0, 0), 0))
            reader.navigate(ReaderNavigationTarget.Cfi(target))
            val saved = assertNotNull(reader.currentPosition)
            assertNotEquals(old.navigationVersion, reader.navigationVersion)
            reader.flushScrollPosition()
            assertEquals(saved, reader.currentPosition, "旧列表不能临时借用新导航代次覆盖目标")
            assertEquals(target, reader.readingCfi)
        }
    }

    @Test
    fun `旧宿主移除只解绑自己且新宿主继续同步采样`() = withLastFrameSession { reader, _, positions ->
        withPaperScene(reader, cssSize = IntSize(240, 280)) { old ->
            old.settle()
            lateinit var latest: ScrollPaperScene
            val captured = mutableListOf<Pair<ReaderScrollViewport, ReaderPosition?>>()
            val observe = observeUserConsumption {
                val actual = latest.viewport()
                reader.flushScrollPosition()
                captured += actual to positions.lastOrNull()
            }
            withPaperScene(reader, cssSize = IntSize(240, 280), modifier = observe) {
                latest = it
                latest.settle()
                old.scene.setContent { }
                old.frame()
                latest.drag(Offset(120f, 230f), Offset(120f, 80f))
                assertTrue(captured.isNotEmpty())
                captured.forEach { (actual, saved) -> assertSavedViewport(actual, saved) }
            }
        }
    }
}

private fun observeUserConsumption(capture: () -> Unit): Modifier = Modifier.nestedScroll(
    object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (source == NestedScrollSource.UserInput && consumed.y != 0f) capture()
            return Offset.Zero
        }
    },
)

private fun assertSavedViewport(actual: ReaderScrollViewport, saved: ReaderPosition?) {
    val hint = assertNotNull(assertNotNull(saved).pageHint)
    assertEquals(actual.pageIndex, hint.pageIndex)
    assertEquals(actual.offset, hint.scrollOffset, "消费事件同栈保存必须读取真实 LazyListState，不能使用上一帧 stage")
}

private fun withLastFrameSession(
    test: suspend (ReaderSession, EpubBook, MutableList<ReaderPosition>) -> Unit,
) = withEpubBook(progressBookEntries(listOf(
    "<p>${"最后一帧真实滚动正文。".repeat(150)}</p><p style='break-before:page'>短末页目标文字。</p>",
), "p { margin:0; padding:0; text-align:left; }")) { book ->
    runBlocking {
        val job = Job(coroutineContext[Job])
        val fonts = BookFonts { null }
        val resolver = createFontFamilyResolver()
        val positions = mutableListOf<ReaderPosition>()
        val reader = ReaderSession(book, { _: ByteArray -> null }, fonts, lazyOf(resolver),
            CoroutineScope(coroutineContext + job), contentRevision = "last-frame-book",
            onReadingPositionChanged = { positions += it })
        try { test(reader, book, positions) } finally { job.cancelAndJoin(); fonts.close() }
    }
}
