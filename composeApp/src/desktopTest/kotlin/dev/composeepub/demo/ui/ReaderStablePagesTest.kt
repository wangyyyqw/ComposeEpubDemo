package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.progressBookEntries
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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

/** 后半段卡在真实字体加载，首前缀仍须由正式 Session 交付；不窥探私有任务状态。 */
class ReaderStablePagesTest {
    @Test
    fun `后半仍阻塞时首稳定页可读且complete追加不替换页面或重复保存位置`() = withReader { f ->
        f.start()
        val first = assertNotNull(f.reader.currentPage)
        val cfi = assertNotNull(f.reader.currentCfi)
        val bytes = f.reader.cacheUsage.estimatedBytes
        assertTrue(bytes > 0)
        assertTrue(f.active > 0)
        assertNull(f.reader.pageAt(PageTarget(0, null)))
        assertNull(f.reader.adjacent(1), "临时末页不能翻入下一章")
        assertEquals(listOf(cfi), f.positions)
        f.gate.release.countDown()
        awaitComplete(f.reader)
        assertSame(first, f.reader.currentPage)
        assertEquals(listOf(cfi), f.positions)
        assertTrue(f.reader.cacheUsage.estimatedBytes > bytes)
        assertNotNull(f.reader.adjacent(1))
        val last = assertNotNull(f.reader.pageAt(PageTarget(0, null)))
        var index = 0
        while (f.reader.pageAt(PageTarget(0, index)) !== last) index++
        f.reader.commit(PageTarget(0, index))
        assertEquals(PageTarget(1, 0), f.reader.adjacent(1))
    }

    @Test
    fun `初始后文CFI和重排锚点未发布时保持等待且不闪前缀首页`() = withReader(initial = { book -> laterCfi(book) }) { f ->
        f.start(expectPage = false)
        assertNull(f.reader.currentPage)
        assertNull(f.reader.currentCfi)
        assertTrue(f.positions.isEmpty())
        f.gate.release.countDown()
        awaitComplete(f.reader)
        val anchor = assertNotNull(f.reader.readingCfi)
        assertEquals(laterCfi(f.book), anchor)
        assertEquals(listOf(anchor), f.positions)
        // 零尺寸视口模拟窗口暂不可见；旧任务先完全归还 lease，再重建同一原文位置。
        f.reader.setViewport(IntSize.Zero, f.measurer)
        awaitCondition { f.active == 0 }
        f.arm()
        f.reader.setViewport(IntSize(160, 60), f.measurer)
        f.awaitGate()
        assertNull(f.reader.currentPage)
        assertNull(f.reader.currentCfi)
        assertEquals(anchor, f.reader.readingCfi)
        assertEquals(listOf(anchor), f.positions)
        f.gate.release.countDown()
        awaitComplete(f.reader)
        assertEquals(anchor, f.reader.readingCfi)
        assertEquals(listOf(anchor), f.positions)
    }

    @Test
    fun `未发布的CFI和比例事务等待后文而失败与取消保留旧页`() = withReader { f ->
        f.start()
        val first = assertNotNull(f.reader.currentPage)
        val anchor = f.reader.currentCfi
        f.reader.navigate(ReaderNavigationTarget.Cfi(laterCfi(f.book)))
        assertTrue(f.reader.navigationState is ReaderNavigationState.Loading)
        assertSame(first, f.reader.currentPage)
        assertEquals(anchor, f.reader.currentCfi)
        f.reader.seekToReadingPercent(f.book.progressIndex.percentOf(0, 0.9))
        assertTrue(f.reader.navigationState is ReaderNavigationState.Loading)
        assertSame(first, f.reader.currentPage)
        f.reader.cancelNavigation()
        f.reader.navigate(ReaderNavigationTarget.Cfi("epubcfi(/6/2!/4/4/1:999999)"))
        assertTrue(f.reader.navigationState is ReaderNavigationState.Loading)
        f.gate.release.countDown()
        awaitCondition { f.reader.navigationState !is ReaderNavigationState.Loading }
        assertTrue(f.reader.navigationState is ReaderNavigationState.Failed)
        assertSame(first, f.reader.currentPage)
        assertEquals(anchor, f.reader.currentCfi)
        assertEquals(listOf(anchor), f.positions)
        f.reader.navigate(ReaderNavigationTarget.Cfi(laterCfi(f.book)))
        awaitCondition { f.reader.navigationState !is ReaderNavigationState.Loading }
        assertEquals(laterCfi(f.book), f.reader.readingCfi)
    }

    @Test
    fun `反向上一章尾页等待complete而显式首页可以提前读`() = withReader(initial = { "epubcfi(/6/4!/4/2/1:0)" }) { f ->
        f.reader.setViewport(IntSize(100, 40), f.measurer)
        f.awaitGate()
        awaitCondition { f.reader.currentPage != null }
        assertEquals(1, f.reader.currentChapterIndex)
        val target = assertNotNull(f.reader.adjacent(-1))
        assertEquals(PageTarget(0, null), target)
        assertNotNull(f.reader.pageAt(PageTarget(0, 0)))
        assertNull(f.reader.pageAt(target))
        val anchor = f.reader.currentCfi
        f.reader.commit(target)
        assertEquals(1, f.reader.currentChapterIndex)
        assertEquals(anchor, f.reader.currentCfi)
        f.gate.release.countDown()
        awaitCondition { f.reader.pageAt(target) != null }
        val last = f.reader.pageAt(target)
        f.reader.commit(target)
        assertSame(last, f.reader.currentPage)
        assertEquals(0, f.reader.currentChapterIndex)
    }

    @Test
    fun `改宽和关书丢弃旧批次并等待worker与章节lease清理`() = withReader { f ->
        f.start()
        val anchor = f.reader.currentCfi
        val positions = f.positions.toList()
        f.reader.setViewport(IntSize(180, 80), f.measurer)
        assertNull(f.reader.currentPage)
        f.gate.release.countDown()
        awaitComplete(f.reader)
        assertEquals(180, f.reader.currentPage?.viewportWidth)
        assertEquals(anchor, f.reader.currentCfi)
        assertEquals(positions, f.positions)
        assertTrue(f.reader.searchChapter(0, "后文").isNotEmpty(), "同一ZIP worker必须能再次使用")
        val visible = assertNotNull(f.reader.currentPage)
        f.job.cancelAndJoin()
        assertSame(visible, f.reader.currentPage, "取消不清除已交付页")
        assertEquals(0, f.active)
        assertEquals(0, f.duplicateReleases.get())
        assertEquals(positions, f.positions)
    }

    @Test
    fun `前缀后异常关闭交付通道仍保留可读页且退出释放已持有字体`() = withReader { f ->
        f.gate.fail = true
        f.start()
        val first = f.reader.currentPage
        val positions = f.positions.toList()
        f.gate.release.countDown()
        awaitCondition { f.reader.currentChapterFailed }
        f.reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        assertTrue(f.reader.scrollPages.isNotEmpty())
        assertSame(first, f.reader.currentPage)
        assertNull(f.reader.pageAt(PageTarget(0, null)))
        assertEquals(positions, f.positions)
        f.job.cancelAndJoin()
        assertEquals(0, f.active)
        assertTrue(f.reader.searchChapter(1, "Next").isNotEmpty(), "异常后receiver退出且worker解锁")
    }

    @Test
    fun `关书发生在后文阻塞时不发布迟到complete或多余位置事件`() = withReader { f ->
        f.start()
        val visible = assertNotNull(f.reader.currentPage)
        val positions = f.positions.toList()
        f.job.cancel()
        assertSame(visible, f.reader.currentPage, "取消保留首稳定页，后文仍不能迟到发布")
        f.gate.release.countDown()
        f.job.join()
        assertEquals(0, f.active)
        assertEquals(positions, f.positions)
    }

    @Test
    fun `首前缀位置回调关书后不扩充已交付页面且归还lease`() = withReader(cancelOnFirstPosition = true) { f ->
        f.reader.setViewport(IntSize(100, 40), f.measurer)
        awaitCondition { f.positions.isNotEmpty() }
        val first = assertNotNull(f.reader.pageAt(PageTarget(0, 0)))
        val positions = f.positions.toList()
        f.gate.release.countDown()
        f.job.join()
        assertSame(first, f.reader.currentPage, "首批回调取消后保留已交付页")
        assertSame(first, f.reader.pageAt(PageTarget(0, 0)))
        assertNull(f.reader.pageAt(PageTarget(0, 1)), "已取消任务不能扩充旧 Ready 共享的页面列表")
        assertNull(f.reader.pageAt(PageTarget(0, null)))
        assertEquals(positions, f.positions)
        assertEquals(1, positions.size)
        assertEquals(0, f.active)
        assertEquals(0, f.duplicateReleases.get())
    }

    @Test
    fun `搜索跨未发布后页范围随批次补全且成功收层后不重启三秒高亮`() = withReader { f ->
        val query = "Prefix\n" + "后文 abcd ".repeat(100).trimEnd()
        val hit = f.reader.searchChapter(0, query).single()
        val cfi = assertNotNull(f.reader.resolveSearchHit(hit))
        f.start()
        val menu = ReaderMenuState(f.reader.toc).apply { showSearch(); beginNavigation() }
        val controller = ReaderSearchController(f.reader, f.scope)
        try {
            f.reader.navigate(ReaderNavigationTarget.Cfi(cfi))
            f.reader.highlightSearchHit(hit, cfi)
            val prefix = assertNotNull(f.reader.searchHighlight)
            assertEquals(1, prefix.pages.size)
            menu.settleNavigation(f.reader.navigationState)
            controller.dismiss()
            assertEquals(ReaderMenuLayer.Reading, menu.layer)
            assertSame(prefix, f.reader.searchHighlight)
            val positions = f.positions.toList()
            delay(2_200)
            f.gate.release.countDown()
            awaitComplete(f.reader)
            val full = assertNotNull(f.reader.searchHighlight)
            assertTrue(full.pages.size > prefix.pages.size)
            val pages = generateSequence(0) { it + 1 }.map { f.reader.pageAt(PageTarget(0, it)) }
                .takeWhile { it != null }.map { it!! }.toList()
            val index = ChapterPageIndex(f.book.loadChapter(0), pages)
            assertEquals(checkNotNull(hit.sources).flatMap(index::boundsForRange).map { it.pageIndex }.distinct(), full.pages.map { it.pageIndex })
            assertEquals(positions, f.positions)
            delay(900)
            assertNull(f.reader.searchHighlight, "后续批次不能重新启动高亮计时或在到期后复活")
        } finally { controller.close() }
    }

    private fun withReader(
        initial: (EpubBook) -> String? = { null },
        cancelOnFirstPosition: Boolean = false,
        test: suspend (StableFixture) -> Unit,
    ) =
        withEpubBook(stableEntries()) { book ->
            runBlocking {
                val f = StableFixture(book, CoroutineScope(coroutineContext + Job(coroutineContext[Job])), initial(book), cancelOnFirstPosition)
                try { test(f) }
                finally {
                    f.gate.release.countDown()
                    f.job.cancelAndJoin()
                    assertEquals(0, f.active)
                    assertEquals(0, f.duplicateReleases.get())
                    f.fonts.close()
                }
            }
        }
}

private suspend fun awaitCondition(predicate: () -> Boolean) = withTimeout(5_000) { while (!predicate()) delay(1) }
private suspend fun awaitComplete(reader: ReaderSession) = awaitCondition { reader.pageAt(PageTarget(reader.currentChapterIndex, null)) != null }
private fun laterCfi(book: EpubBook): String = checkNotNull(ChapterCfiIndex(book.loadChapter(0)).pointAt(listOf(1, 1, 0), 80))

private class StableGate {
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    var fail = false
    fun waitForRelease() {
        started.complete(Unit)
        check(release.await(10, TimeUnit.SECONDS)) { "后半段字体测试闸门未释放" }
        check(!fail) { "测试注入的字体加载失败" }
    }
}

private class StableFixture(val book: EpubBook, val scope: CoroutineScope, initial: String?, cancelOnFirstPosition: Boolean) {
    val job = checkNotNull(scope.coroutineContext[Job])
    var gate = StableGate()
        private set
    private val nextGate = AtomicReference<StableGate?>(gate)
    private val loads = AtomicInteger()
    private val releases = AtomicInteger()
    val duplicateReleases = AtomicInteger()
    val active get() = loads.get() - releases.get()
    val fonts = BookFonts { request ->
        if (request.style == FontStyle.Italic) nextGate.getAndSet(null)?.waitForRelease()
        loads.incrementAndGet()
        val released = AtomicBoolean()
        LoadedBookFont(Font("serif", request.weight, request.style)) {
            if (!released.compareAndSet(false, true)) duplicateReleases.incrementAndGet()
            releases.incrementAndGet()
        }
    }
    val positions = mutableListOf<String>()
    val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)
    val reader = ReaderSession(book, { error("纯文字不解图") }, fonts, lazyOf(createFontFamilyResolver()), scope,
        initial, { cfi -> positions += cfi; if (cancelOnFirstPosition) job.cancel() })

    fun arm() { gate = StableGate(); nextGate.set(gate) }
    suspend fun awaitGate() { withTimeout(5_000) { gate.started.await() }; delay(5) }
    suspend fun start(expectPage: Boolean = true) {
        reader.setViewport(IntSize(100, 40), measurer)
        awaitGate()
        if (expectPage) awaitCondition { reader.currentPage != null }
    }
}

private fun stableEntries(): Map<String, ByteArray> = progressBookEntries(listOf(
    "<p style='break-after:page'>Prefix</p><p id='gate'>${"后文 abcd ".repeat(100)}</p><p>Tail</p>", "<p>Next</p>",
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
