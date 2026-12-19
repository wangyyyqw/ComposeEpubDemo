package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import dev.composeepub.demo.position.ReaderPosition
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 固定位置回调顺序与代次，拆分会话职责时不得改变事件边界。 */
class ReaderSessionEventOrderTest {
    @Test
    fun `连续跳转提交与失败重试保持先旧后完整且只在成功提交时通知`() {
        val entries = progressBookEntries(List(4) { index ->
            "<p>${"章节$index 正文用于分页和位置事件。".repeat(30)}</p><img src=\"marker$index.png\"/>"
        }) + (0..3).associate { "OPS/marker$it.png" to byteArrayOf(it.toByte()) }
        val events = mutableListOf<String>()
        var reader: ReaderSession? = null
        runSession(
            entries = entries,
            onPositionChanged = { events += "legacy@${reader?.navigationVersion}:$it" },
            onReadingPositionChanged = { events += "complete@${reader?.navigationVersion}:${it.cfi}|${it.pageHint?.pageIndex}" },
        ) { session, measurer, _ ->
            reader = session
            session.setViewport(IntSize(180, 100), measurer)
            awaitPage(session)
            val initial = assertNotNull(session.readingCfi)
            assertEquals(2, events.size)
            assertTrue(events[0].startsWith("legacy@1:$initial"))
            assertTrue(events[1].startsWith("complete@1:$initial|"))

            val page2 = PageTarget(0, 2)
            session.prepareTarget(page2)
            awaitPage(session, page2)
            session.commit(page2)
            assertEquals(4, events.size)
            assertEquals("legacy@1", events[2].substringBefore(':'))
            assertEquals("complete@1", events[3].substringBefore(':'))
            val committed = assertNotNull(session.readingCfi)
            assertEquals(committed, session.currentPosition?.cfi)

            session.navigate(ReaderNavigationTarget.Cfi("epubcfi(/6/6[chapter2]!/4/2/1:99999)"))
            withTimeout(5_000) { while (session.navigationState is ReaderNavigationState.Loading) delay(1) }
            assertTrue(session.navigationState is ReaderNavigationState.Failed)
            assertEquals(4, events.size, "失败导航不能通知持久位置")
            assertEquals(committed, session.currentPosition?.cfi)

            session.jumpToChapter(2)
            withTimeout(5_000) { while (session.navigationState is ReaderNavigationState.Loading) delay(1) }
            assertEquals(ReaderNavigationState.Idle, session.navigationState)
            assertEquals(6, events.size)
            assertEquals("legacy@3", events[4].substringBefore(':'))
            assertEquals("complete@3", events[5].substringBefore(':'))
            val chapterTwo = assertNotNull(session.readingCfi)
            assertTrue(events[4].endsWith(chapterTwo))
            assertTrue(events[5].startsWith("complete@3:$chapterTwo|"))
            assertEquals(ReaderPosition(chapterTwo), session.currentPosition)
        }
    }

    @Test
    fun `换书独立回调且退出取消未完成分页不产生迟到位置`() {
        val bookEvents = mutableListOf<String>()
        val entriesA = progressBookEntries(List(2) { index -> "<p>甲书$index ${"正文。".repeat(40)}</p>" })
        val entriesB = progressBookEntries(List(3) { index -> "<p>乙书$index ${"正文。".repeat(40)}</p>" })
        runSession(entriesA, onPositionChanged = { bookEvents += "A:$it" }) { session, measurer, _ ->
            session.setViewport(IntSize(180, 100), measurer)
            awaitPage(session)
        }
        assertEquals(1, bookEvents.size)
        assertTrue(bookEvents.single().startsWith("A:"))

        runSession(entriesB, onPositionChanged = { bookEvents += "B:$it" }) { session, measurer, _ ->
            session.setViewport(IntSize(180, 100), measurer)
            val page = awaitPage(session)
            assertEquals("OPS/chapter0.xhtml", page.chapterPath)
        }
        assertEquals(2, bookEvents.size)
        assertTrue(bookEvents[1].startsWith("B:"))

        val exitEvents = mutableListOf<String>()
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val entries = progressBookEntries(List(2) { index ->
            "<p>退出测试$index ${"正文。".repeat(20)}</p><img src=\"marker$index.png\"/>"
        }) + (0..1).associate { "OPS/marker$it.png" to byteArrayOf(it.toByte()) }
        runSession(
            entries,
            decodeImage = { bytes ->
                if (bytes.singleOrNull()?.toInt() == 0) {
                    started.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS)) { "退出测试未释放解码" }
                }
                null
            },
            onPositionChanged = { exitEvents += "legacy:$it" },
            onReadingPositionChanged = { exitEvents += "complete:${it.cfi}" },
        ) { session, measurer, job ->
            try {
                session.setViewport(IntSize(180, 100), measurer)
                withTimeout(5_000) { started.await() }
                val stablePosition = session.currentPosition
                val stableEvents = exitEvents.toList()
                job.cancel()
                release.countDown()
                job.join()
                delay(20)
                assertTrue(job.isCancelled)
                assertEquals(stableEvents, exitEvents, "退出后不能产生迟到位置回调")
                assertEquals(stablePosition, session.currentPosition)
            } finally {
                release.countDown()
            }
        }
    }

    private fun runSession(
        entries: Map<String, ByteArray>,
        decodeImage: (ByteArray) -> ImageBitmap? = { null },
        initialCfi: String? = null,
        onPositionChanged: (String) -> Unit = {},
        onReadingPositionChanged: (ReaderPosition) -> Unit = {},
        test: suspend (ReaderSession, TextMeasurer, Job) -> Unit,
    ) = withEpubBook(entries) { book ->
        runBlocking {
            val job = Job(coroutineContext[Job])
            val fonts = BookFonts { null }
            val resolver = createFontFamilyResolver()
            val reader = ReaderSession(
                book, decodeImage, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job),
                initialCfi = initialCfi, onPositionChanged = onPositionChanged,
                onReadingPositionChanged = onReadingPositionChanged,
            )
            try {
                test(reader, TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr), job)
            } finally {
                job.cancelAndJoin()
                fonts.close()
            }
        }
    }

    private suspend fun awaitPage(reader: ReaderSession, target: PageTarget? = null): ReaderPage {
        fun current() = if (target == null) reader.currentPage else reader.pageAt(target)
        withTimeout(5_000) {
            while (current() == null) {
                check(!if (target == null) reader.currentChapterFailed else reader.failed(target)) { "章节分页失败" }
                delay(1)
            }
        }
        return assertNotNull(current())
    }
}
