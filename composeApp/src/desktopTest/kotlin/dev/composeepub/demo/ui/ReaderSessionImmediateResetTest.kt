package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.progressBookEntries
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 使用真实单线程 immediate 调度；准备、预取和取消都经过正式公开行为，不读取私有任务表。 */
class ReaderSessionImmediateResetTest {
    @Test
    fun `立即取消已封页多章后连续改宽和恢复CFI只发布新页`() = withImmediateReader { fixture ->
        fixture.completeBothChapters()
        fixture.reader.commit(PageTarget(0, 1))
        val anchor = assertNotNull(fixture.reader.readingCfi)
        val saved = fixture.positions.toList()
        for (width in listOf(260, 220, 320)) {
            val previous = fixture.pages()
            fixture.reader.setViewport(IntSize(width, 160), fixture.measurer)
            fixture.assertReset()
            fixture.awaitComplete()
            fixture.assertCurrent(width, anchor, previous)
        }
        val previous = fixture.pages()
        fixture.reader.restoreCfi(anchor)
        fixture.assertReset()
        fixture.awaitComplete()
        fixture.assertCurrent(320, anchor, previous)
        assertEquals(saved + anchor, fixture.positions)
    }

    @Test
    fun `立即恢复CFI取消已封页多章后仍能重排及跨章恢复`() = withImmediateReader { fixture ->
        fixture.completeBothChapters()
        fixture.reader.commit(PageTarget(0, 1))
        val firstAnchor = assertNotNull(fixture.reader.readingCfi)
        val previous = fixture.pages()
        fixture.reader.restoreCfi(firstAnchor)
        fixture.assertReset()
        fixture.awaitComplete()
        fixture.assertCurrent(320, firstAnchor, previous)
        fixture.reader.jumpToChapter(1)
        fixture.awaitComplete(1)
        val secondAnchor = assertNotNull(fixture.reader.readingCfi)
        fixture.reader.setViewport(IntSize(240, 160), fixture.measurer)
        fixture.awaitComplete(1)
        fixture.assertCurrent(240, secondAnchor, previous)
        fixture.recordRestoreState("最后恢复前")
        fixture.reader.restoreCfi(firstAnchor)
        fixture.recordRestoreState("最后恢复后")
        fixture.assertReset()
        fixture.awaitComplete(expectedCfi = firstAnchor)
        fixture.assertCurrent(240, firstAnchor, previous)
    }

    @Test
    fun `旧分页工作返回前连续改宽及恢复CFI不发布旧页`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val blocked = AtomicBoolean()
        withImmediateReader(withImage = true, decodeImage = {
            if (blocked.compareAndSet(false, true)) {
                started.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS)) { "测试未释放旧代次解码" }
            }
            null
        }, release = release::countDown) { fixture ->
            fixture.reader.setViewport(IntSize(320, 160), fixture.measurer)
            withTimeout(5_000) { started.await() }
            fixture.reader.setViewport(IntSize(260, 160), fixture.measurer)
            fixture.reader.setViewport(IntSize(220, 160), fixture.measurer)
            fixture.reader.restoreCfi(fixture.firstCfi)
            fixture.reader.setViewport(IntSize(280, 160), fixture.measurer)
            fixture.assertReset()
            assertTrue(fixture.positions.isEmpty())
            release.countDown()
            fixture.awaitComplete()
            val current = assertNotNull(fixture.reader.currentPage)
            assertEquals(280, current.viewportWidth)
            assertEquals(fixture.firstCfi, fixture.reader.readingCfi)
            assertTrue(fixture.reader.isCfiOnCurrentPage(fixture.firstCfi))
            assertEquals(listOf(fixture.reader.readingCfi), fixture.positions)
            assertTrue(fixture.pages().all { it.viewportWidth == 280 })
        }
    }

    @Test
    fun `恢复到第零章且首批页未交付时仍报告当前章分页中`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val blocked = AtomicBoolean()
        withImmediateReader(withImage = true, decodeImage = {
            if (blocked.compareAndSet(false, true)) {
                started.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS)) { "测试未释放恢复前图片解码" }
            }
            null
        }, release = release::countDown) { fixture ->
            try {
                fixture.reader.setViewport(IntSize(320, 160), fixture.measurer)
                withTimeout(5_000) { started.await() }
                fixture.reader.restoreCfi(fixture.firstCfi)
                fixture.assertReset()
                assertTrue(fixture.reader.currentChapterPending)
                assertFalse(fixture.reader.currentChapterFailed)
            } finally {
                release.countDown()
            }
        }
    }
}

private fun withImmediateReader(
    withImage: Boolean = false,
    decodeImage: (ByteArray) -> ImageBitmap? = { error("纯文字不应解图") },
    release: () -> Unit = {},
    test: suspend (ImmediateResetFixture) -> Unit,
) {
    val bodies = (0..1).map { chapter ->
        (if (withImage) "<img src=\"marker.png\"/>" else "") +
            (0 until 16).joinToString("") { "<p id=\"paragraph$it\">第${chapter}章第${it}段稳定原文 abcdef 甲乙丙丁。</p>" }
    }
    val entries = progressBookEntries(bodies).toMutableMap().apply {
        if (withImage) this["OPS/marker.png"] = byteArrayOf(1)
    }
    withEpubBook(entries) { book ->
        runBlocking(Dispatchers.Swing.immediate) {
            assertTrue(SwingUtilities.isEventDispatchThread())
            assertFalse(Dispatchers.Swing.immediate.isDispatchNeeded(coroutineContext))
            val job = Job(coroutineContext[Job])
            val fonts = BookFonts { null }
            val resolver = createFontFamilyResolver()
            val positions = mutableListOf<String>()
            val reader = ReaderSession(book, decodeImage, fonts, lazyOf(resolver),
                CoroutineScope(coroutineContext + job), onPositionChanged = positions::add)
            val fixture = ImmediateResetFixture(reader,
                TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr), positions,
                assertNotNull(ChapterCfiIndex(book.loadChapter(0)).cfiForFragment("paragraph0")), job)
            try {
                test(fixture)
            } finally {
                release()
                job.cancelAndJoin()
                fonts.close()
            }
        }
    }
}

private class ImmediateResetFixture(
    val reader: ReaderSession,
    val measurer: TextMeasurer,
    val positions: MutableList<String>,
    val firstCfi: String,
    private val rootJob: Job,
) {
    private val restoreStates = mutableListOf<String>()

    fun recordRestoreState(stage: String) {
        restoreStates += publicState(stage, 0)
    }

    suspend fun completeBothChapters() {
        reader.setViewport(IntSize(320, 160), measurer)
        awaitComplete()
        reader.jumpToChapter(1)
        awaitComplete(1)
        reader.jumpToChapter(0)
        awaitComplete()
        assertNotNull(reader.pageAt(PageTarget(0, 1)))
        assertNotNull(reader.pageAt(PageTarget(1, 0)))
    }

    suspend fun awaitComplete(chapter: Int = 0, expectedCfi: String? = null) = try { withTimeout(5_000) {
        while (reader.currentChapterIndex != chapter || reader.currentChapterPageCount == null) {
            assertFalse(reader.currentChapterFailed, "章节分页失败")
            delay(1)
        }
        assertNotNull(reader.currentPage)
        assertFalse(reader.currentChapterPending)
    } } catch (error: TimeoutCancellationException) {
        error.addSuppressed(IllegalStateException(
            publicState("章节分页等待超时", chapter) + "，期望CFI=$expectedCfi，恢复快照=${restoreStates.toList()}",
        ))
        throw error
    }

    private fun publicState(stage: String, chapter: Int): String {
        val page = reader.currentPage
        return "$stage：期望章=$chapter，实际章=${reader.currentChapterIndex}，" +
            "总页数=${reader.currentChapterPageCount}，待完成=${reader.currentChapterPending}，" +
            "失败=${reader.currentChapterFailed}，当前页可读=${page != null}，当前页宽=${page?.viewportWidth}，" +
            "当前页高=${page?.viewportHeight}，当前CFI=${reader.currentCfi}，" +
            "目标章首屏可读=${reader.pageAt(PageTarget(chapter, 0)) != null}，" +
            "目标章末页可读=${reader.pageAt(PageTarget(chapter, null)) != null}，" +
            "导航=${reader.navigationState}，导航代次=${reader.navigationVersion}，已通知位置=${positions.toList()}，" +
            "根Job(active=${rootJob.isActive},cancelled=${rootJob.isCancelled},completed=${rootJob.isCompleted})"
    }

    fun pages(): List<ReaderPage> = (0..1).flatMap { chapter ->
        generateSequence(0) { it + 1 }.map { reader.pageAt(PageTarget(chapter, it)) }.takeWhile { it != null }.filterNotNull().toList()
    }

    fun assertReset() {
        assertNull(reader.currentPage)
        assertNull(reader.currentChapterPageCount)
        assertNull(reader.pageAt(PageTarget(0, 0)))
        assertNull(reader.pageAt(PageTarget(1, 0)))
    }

    fun assertCurrent(width: Int, anchor: String, previous: List<ReaderPage>) {
        val page = assertNotNull(reader.currentPage)
        assertEquals(width, page.viewportWidth)
        assertEquals(anchor, reader.readingCfi)
        assertTrue(reader.isCfiOnCurrentPage(anchor))
        assertTrue(pages().all { candidate -> candidate.viewportWidth == width && previous.none { it === candidate } })
    }
}
