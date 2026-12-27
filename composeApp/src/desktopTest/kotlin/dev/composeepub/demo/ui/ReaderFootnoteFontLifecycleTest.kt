package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.translate
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.position.ReaderPageHit
import dev.composeepub.demo.position.progressBookEntries
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout

/** 正式脚注准备的获取交接、worker关闭门与末个呈现引用，不替换产品入口。 */
class ReaderFootnoteFontLifecycleTest {
    @Test
    fun `邻章图片阻塞分页时脚注与搜索可并发交付且关书不遗留字体`() {
        val samples = List(12) { slowChapterSample() }.drop(1)
        for ((index, stage) in listOf("脚注", "搜索", "关书").withIndex()) {
            val ms = samples.map { it[index] / 1_000_000.0 }.sorted()
            println("邻章阻塞 $stage 样本数=${ms.size} P50=${ms[5]}ms P95=${ms.last()}ms")
        }
    }

    private fun slowChapterSample(): List<Long> {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        lateinit var sample: List<Long>
        withNoteFonts(slowImage = { bytes ->
            started.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS)) { "邻章解码未放行" }
            decodeDisplayBoxOriginal(bytes)
        }) { f ->
            try {
                val page = f.page()
                val hit = f.hit(page)
                withTimeout(5_000) { started.await() }
                val start = System.nanoTime()
                val note = async {
                    val result = f.reader.prepareFootnoteFromHit(hit, page, 0, f.reader.navigationVersion, f::own)
                    assertEquals("AAAA", assertNotNull(result?.fonts).text.text)
                    System.nanoTime() - start
                }
                val search = async {
                    assertEquals(1, f.reader.searchChapter(0, "Body").size)
                    System.nanoTime() - start
                }
                val elapsed = withTimeout(4_000) { listOf(note.await(), search.await()) }
                assertEquals(1L, release.count)
                assertEquals(1, f.active.get())
                val closing = System.nanoTime()
                f.job.cancel()
                release.countDown()
                f.close()
                sample = elapsed + (System.nanoTime() - closing)
            } finally {
                release.countDown()
            }
        }
        return sample
    }

    @Test
    fun `准备者与两个呈现者独立归还且废弃组合与重复关闭只释放一次`() {
        var released = 0
        val text = AnnotatedString("完成的脚注投影")
        val fonts = ReaderFootnoteFonts(text) { released++ }
        val first = assertNotNull(fonts.presentingLease())
        val second = assertNotNull(fonts.presentingLease())
        first.onRemembered()
        fonts.close()
        fonts.close()
        assertSame(text, fonts.text)
        assertNull(fonts.presentingLease())
        assertEquals(0, released)
        first.onForgotten()
        first.onAbandoned()
        assertEquals(0, released)
        second.onAbandoned()
        second.close()
        assertEquals(1, released)
        val pending = ReaderFootnoteFonts(text) { released++ }
        pending.close()
        pending.close()
        assertEquals(2, released)
    }

    @Test
    fun `纯解析不取得字体而正式准备在关书后保留呈现至最后归还`() = withNoteFonts { f ->
        val page = f.page()
        val hit = f.hit(page)
        val cfi = f.reader.currentCfi
        val parsed = assertNotNull(f.reader.resolveFootnoteFromHit(hit, page, 0, f.reader.navigationVersion))
        assertEquals("AAAA", parsed.footnote?.displayText)
        assertEquals(0, f.loads.get())
        val prepared = assertNotNull(f.reader.prepareFootnoteFromHit(hit, page, 0, f.reader.navigationVersion, f::own))
        val holder = assertNotNull(prepared.fonts)
        assertEquals("AAAA", holder.text.text)
        assertEquals(1, f.loads.get())
        assertEquals(1, f.active.get())
        assertSame(page, f.reader.currentPage)
        assertEquals(cfi, f.reader.currentCfi)
        val first = f.present(holder)
        val second = f.present(holder)
        holder.close()
        f.job.cancelAndJoin()
        f.reader.closeFontResources()
        f.reader.closeFontResources()
        f.book.close()
        assertEquals(1, f.active.get(), "终止不能越过仍在呈现的字体来源")
        assertNull(f.reader.prepareFootnoteFromHit(hit, page, 0, f.reader.navigationVersion) { error("关闭后不能取得字体") })
        assertNull(f.reader.resolveFootnoteFromHit(hit, page, 0, f.reader.navigationVersion))
        first.onForgotten()
        assertEquals(1, f.active.get())
        second.onAbandoned()
        f.awaitReleased(1)
        assertEquals(0, f.active.get(), "最后呈现归还只release，不读取已关闭的EPUB")
    }

    @Test
    fun `同步字体加载中取消由worker归还且不交付holder`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        withNoteFonts(beforeLoad = {
            started.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS)) { "字体闸门未释放" }
        }) { f ->
            val page = f.page()
            var pending: ReaderFootnoteFonts? = null
            val request = async {
                f.reader.prepareFootnoteFromHit(f.hit(page), page, 0, f.reader.navigationVersion) { pending = it; f.own(it) }
            }
            try {
                withTimeout(5_000) { started.await() }
                request.cancel()
                release.countDown()
                request.join()
                assertTrue(request.isCancelled)
                assertNull(pending)
                assertEquals(1, f.loads.get())
                f.awaitReleased(1)
                assertEquals(0, f.active.get())
            } finally { release.countDown(); request.cancelAndJoin() }
        }
    }

    @Test
    fun `返回调用线程前取消仍由worker同步登记的pending归还`() = withNoteFonts { f ->
        val page = f.page()
        val hit = f.hit(page)
        val acquired = CompletableDeferred<Unit>()
        val queue = FontReturnQueue()
        var pending: ReaderFootnoteFonts? = null
        var delivered = false
        val request = CoroutineScope(coroutineContext + queue).async {
            try {
                f.reader.prepareFootnoteFromHit(hit, page, 0, f.reader.navigationVersion) {
                    pending = it
                    f.own(it)
                    acquired.complete(Unit)
                }
                delivered = true
            } finally { if (!delivered) pending?.close() }
        }
        try {
            queue.awaitSize(1)
            queue.runNext()
            withTimeout(5_000) { acquired.await() }
            queue.awaitSize(1)
            assertNotNull(pending)
            assertEquals(1, f.active.get())
            assertFalse(delivered)
            request.cancel()
            queue.pumpUntil(request)
            assertTrue(request.isCancelled)
            assertFalse(delivered)
            f.awaitReleased(1)
            assertEquals(0, f.active.get())
        } finally { request.cancel(); queue.pumpUntil(request) }
    }

    @Test
    fun `字体加载期间重排拒绝旧页并允许新页重新准备`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        withNoteFonts(beforeLoad = {
            started.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS)) { "字体闸门未释放" }
        }) { f ->
            val page = f.page()
            val hit = f.hit(page)
            var acquired = false
            val request = async {
                f.reader.prepareFootnoteFromHit(hit, page, 0, f.reader.navigationVersion) { acquired = true; f.own(it) }
            }
            try {
                withTimeout(5_000) { started.await() }
                f.reader.setViewport(IntSize(300, 400), f.measurer)
                release.countDown()
                request.join()
                assertTrue(request.isCancelled)
                assertFalse(acquired)
                f.awaitReleased(1)
                val next = f.page()
                assertTrue(next !== page)
                val fresh = assertNotNull(f.reader.prepareFootnoteFromHit(f.hit(next), next, 0,
                    f.reader.navigationVersion, f::own))
                val holder = assertNotNull(fresh.fonts)
                assertEquals("AAAA", holder.text.text)
                assertEquals(2, f.loads.get())
                holder.close()
                f.awaitReleased(2)
            } finally { release.countDown(); request.cancelAndJoin() }
        }
    }

    @Test
    fun `独立字体关闭门在阅读scope仍存活时拒绝迟到准备`() = withNoteFonts { f ->
        val page = f.page()
        val hit = f.hit(page)
        f.reader.closeFontResources()
        assertTrue(f.job.isActive)
        f.book.close()
        assertNull(f.reader.prepareFootnoteFromHit(hit, page, 0, f.reader.navigationVersion) { error("不能取得字体") })
        assertNull(f.reader.resolveFootnoteFromHit(hit, page, 0, f.reader.navigationVersion))
        assertEquals(0, f.loads.get())
    }
}

private class NoteFontLifecycleFixture(val book: EpubBook, scope: CoroutineScope, beforeLoad: () -> Unit,
    slowImage: ((ByteArray) -> ImageBitmap?)?) {
    val loads = AtomicInteger()
    val releases = AtomicInteger()
    val active = AtomicInteger()
    private val released = Channel<Unit>(Channel.UNLIMITED)
    private val holders = ConcurrentLinkedQueue<ReaderFootnoteFonts>()
    private val presenting = ConcurrentLinkedQueue<ReaderFootnoteFonts.PresentingLease>()
    private val resolver = createFontFamilyResolver()
    private val platform = ReaderFontPlatform({ resolver }) { request ->
        beforeLoad()
        val loaded = request.inMemory(::Font)
        loads.incrementAndGet()
        active.incrementAndGet()
        LoadedBookFont(loaded.font) {
            loaded.release()
            active.decrementAndGet()
            releases.incrementAndGet()
            released.trySend(Unit)
        }
    }
    val fonts = platform.bookFonts(lazyOf(resolver))
    val job = Job(scope.coroutineContext[Job])
    val reader = ReaderSession(book, slowImage ?: { error("本夹具不含图片") }, fonts, lazyOf(resolver), CoroutineScope(scope.coroutineContext + job))
    val measurer = TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr)

    suspend fun page(): ReaderPage = withTimeout(5_000) {
        while (reader.currentChapterPageCount == null) {
            check(!reader.currentChapterFailed) { "正文分页失败" }
            delay(1)
        }
        assertNotNull(reader.currentPage)
    }

    fun hit(page: ReaderPage): ReaderPageHit {
        val link = book.loadChapter(0).links.single()
        for (line in page.lines) for (run in line.sourceRuns) {
            if (run.domPath.take(link.sourcePath.size) != link.sourcePath) continue
            for (offset in run.layoutStart until run.layoutEnd) {
                val bounds = line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin)
                if (bounds.isEmpty) continue
                val hit = reader.hitTestCurrentPage(bounds.center) ?: continue
                if (hit.point.sourcePath.take(link.sourcePath.size) == link.sourcePath) return hit
            }
        }
        error("脚注引用未出现在正式正文页")
    }

    fun own(holder: ReaderFootnoteFonts) { holders.add(holder) }
    fun present(holder: ReaderFootnoteFonts) = assertNotNull(holder.presentingLease()).also { presenting.add(it) }
    suspend fun awaitReleased(count: Int) = withTimeout(5_000) {
        while (releases.get() < count) released.receive()
    }
    suspend fun close() {
        presenting.forEach { it.close() }
        holders.forEach { it.close() }
        job.cancelAndJoin()
        reader.closeFontResources()
        awaitReleased(loads.get())
        assertEquals(0, active.get())
        assertEquals(loads.get(), releases.get())
    }
}

private fun withNoteFonts(beforeLoad: () -> Unit = {}, slowImage: ((ByteArray) -> ImageBitmap?)? = null,
    test: suspend CoroutineScope.(NoteFontLifecycleFixture) -> Unit) {
    val chapters = mutableListOf("<p>Body <a epub:type='noteref' href='notes.xhtml#n'>[1]</a></p>")
    if (slowImage != null) chapters += "<p>邻章</p><img src='slow.png' width='60'/>"
    val entries = progressBookEntries(chapters,
        "html,body,p{margin:0;padding:0}p{font-size:16px;line-height:22px;text-align:left}").toMutableMap()
    entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString().replace("</manifest>",
        "<item id='notes' href='notes.xhtml' media-type='application/xhtml+xml'/>" +
            "<item id='font' href='note.ttf' media-type='font/ttf'/></manifest>").encodeToByteArray()
    if (slowImage != null) entries["OPS/slow.png"] = displayBoxPng()
    entries["OPS/notes.xhtml"] = """
        <html xmlns:epub="http://www.idpf.org/2007/ops"><head><style>
        @font-face{font-family:NoteFace;src:url(note.ttf)}
        aside{display:none}p{font-family:NoteFace;font-size:24px}
        </style></head><body><aside id="n" epub:type="footnote"><p>AAAA</p></aside></body></html>
    """.trimIndent().encodeToByteArray()
    entries["OPS/note.ttf"] = syntheticTrueTypeFont()
    withEpubBook(entries) { book -> runBlocking {
        val fixture = NoteFontLifecycleFixture(book, this, beforeLoad, slowImage)
        try {
            fixture.reader.setViewport(IntSize(360, 500), fixture.measurer)
            test(fixture)
        } finally { fixture.close() }
    } }
}

/** 只暂停调用方返回队列，worker仍运行正式IO准备，不用时间猜取消窗口。 */
private class FontReturnQueue : CoroutineDispatcher() {
    private val entries = ConcurrentLinkedQueue<Runnable>()
    private val signals = Channel<Unit>(Channel.UNLIMITED)
    override fun dispatch(context: CoroutineContext, block: Runnable) { entries.add(block); signals.trySend(Unit) }
    fun runNext() { checkNotNull(entries.poll()).run() }
    private fun runAll() { while (true) (entries.poll() ?: return).run() }
    suspend fun awaitSize(size: Int) = withTimeout(5_000) { while (entries.size < size) signals.receive() }
    suspend fun pumpUntil(job: Job) = withTimeout(5_000) {
        while (!job.isCompleted) {
            runAll()
            if (!job.isCompleted) select<Unit> { job.onJoin { }; signals.onReceive { } }
        }
        runAll()
    }
}
