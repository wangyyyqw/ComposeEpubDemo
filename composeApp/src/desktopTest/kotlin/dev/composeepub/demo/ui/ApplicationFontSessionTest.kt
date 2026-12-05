package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.position.progressBookEntries
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApplicationFontSessionTest {
    @Test
    fun `无face真实EPUB的应用字节改变正式分页而非仅改变family参数`() = withEpubBook(applicationEntries(1)) { book ->
        val fixture = ApplicationSessionFonts()
        val fonts = fixture.platform.bookFonts(lazyOf(fixture.resolver))
        try {
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, loadResource = book::readResource)
            assertTrue(styled.fontFaces.isEmpty())
            val lease = fonts.chapterLease(styled) { error("无书内字体不应读取EPUB字体") }
            try {
                val measurer = fixture.measurer()
                val changed = listOf(68, 91, 137).any { width ->
                    val supplied = paginateChapter(chapter, styled.root, width, 4000, measurer, fontFamilyFor = lease.resolve)
                    val platform = paginateChapter(chapter, styled.root, width, 4000, measurer)
                    supplied.flatMap { it.lines }.map { it.firstOffset to it.endOffset } !=
                        platform.flatMap { it.lines }.map { it.firstOffset to it.endOffset }
                }
                assertTrue(changed, "同一正式EPUB的断行必须实际消费不同字体字节")
                assertEquals(1, fixture.reads.get())
                assertEquals(1, lease.sourceBytes.size)
            } finally { lease.close() }
        } finally { fonts.close() }
        assertEquals(0, fixture.active.get())
    }

    @Test
    fun `正式工厂到Session在IO准备返回后加载且跨章共享重排恢复CFI并由任务释放`() =
        withEpubBook(applicationEntries(2)) { book -> runBlocking {
            val fixture = ApplicationSessionFonts()
            val fonts = fixture.platform.bookFonts(lazyOf(fixture.resolver))
            val job = Job(coroutineContext[Job])
            val reader = ReaderSession(book, { error("纯文字不解图") }, fonts, lazyOf(fixture.resolver), CoroutineScope(coroutineContext + job))
            try {
                reader.setViewport(IntSize(140, 90), fixture.measurer())
                awaitApplicationPage { reader.currentPage != null && reader.pageAt(PageTarget(1, null)) != null }
                assertEquals(1, fixture.reads.get(), "相邻章节共享实际应用来源")
                val cfi = assertNotNull(reader.currentCfi)
                val old = reader.currentPage
                reader.setViewport(IntSize(200, 110), fixture.measurer())
                awaitApplicationPage { reader.currentPage != null && reader.currentPage !== old }
                assertEquals(cfi, reader.currentCfi)
                assertEquals(200, reader.currentPage?.viewportWidth)
                job.cancelAndJoin()
                assertEquals(0, fixture.active.get(), "任务必须先归还lease而不是依赖fonts.close")
                assertNull(reader.currentPage)
            } finally { job.cancelAndJoin(); fonts.close() }
            assertEquals(fixture.loads.get(), fixture.releases.get())
        } }

    @Test
    fun `应用字体同步加载中取消关书不发布旧页且不泄漏已加载来源`() =
        withEpubBook(applicationEntries(1)) { book -> runBlocking {
            val started = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            val fixture = ApplicationSessionFonts {
                started.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS)) { "字体闸门未释放" }
            }
            val fonts = fixture.platform.bookFonts(lazyOf(fixture.resolver))
            val job = Job(coroutineContext[Job])
            val reader = ReaderSession(book, { null }, fonts, lazyOf(fixture.resolver), CoroutineScope(coroutineContext + job))
            try {
                reader.setViewport(IntSize(140, 90), fixture.measurer())
                withTimeout(5_000) { started.await() }
                job.cancel()
                release.countDown()
                job.join()
                assertNull(reader.currentPage)
                assertNull(reader.currentCfi)
                assertEquals(0, fixture.active.get())
                assertEquals(fixture.loads.get(), fixture.releases.get())
            } finally { release.countDown(); job.cancelAndJoin(); fonts.close() }
        } }
}

private class ApplicationSessionFonts(private val beforeLoad: () -> Unit = {}) {
    val reads = AtomicInteger()
    val loads = AtomicInteger()
    val releases = AtomicInteger()
    val active = AtomicInteger()
    val resolver = createFontFamilyResolver()
    private val bytes = syntheticTrueTypeFont()
    private val supply = ApplicationFontSupply(listOf(applicationAsset(bytes))) { reads.incrementAndGet(); bytes }
    val platform = ReaderFontPlatform({ resolver }, applicationFonts = supply) { request ->
        beforeLoad()
        val font = request.inMemory(::Font)
        loads.incrementAndGet()
        active.incrementAndGet()
        LoadedBookFont(font.font) { font.release(); active.decrementAndGet(); releases.incrementAndGet() }
    }
    fun measurer() = TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr)
}

private suspend fun awaitApplicationPage(predicate: () -> Boolean) = withTimeout(5_000) {
    while (!predicate()) delay(1)
}

private fun applicationEntries(chapters: Int) = progressBookEntries(List(chapters) { "<p>${"A".repeat(240)}</p>" },
    "html,body,p {margin:0;padding:0} p {font-family:宋体;font-size:20px;line-height:24px;text-align:left}")
