package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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

/** 在正式字体和图片加载回调中设置闸门；正文与取消均通过正式 Session 入口。 */
class ReaderPaginationCancellationTest {
    @Test
    fun 首批图片解码期间重排会丢弃已排好的后续批次() {
        val body = "<p>首页<img src='picture.png' style='width:30px;height:20px'/></p>" +
            (2..11).joinToString("") { "<p class='${if (it == 4) "after" else ""}' style='break-before:page'>第${it}页</p>" } +
            "<p id='gate' style='break-before:page'>第十二页</p>"
        val entries = cancellationBook(body) + ("OPS/picture.png" to displayBoxPng(300, 200))
        withEpubBook(entries) { book -> runBlocking {
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val directory = displayBoxCacheDirectory()
            val resources = ReaderImageResources(directory, ::decodeDisplayBoxOriginal, sampleImage = { bytes, width ->
                started.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                sampleDisplayBoxBitmap(bytes, width)
            })
            val job = Job(coroutineContext[Job])
            val fixture = CancellationFixture(book, CoroutineScope(coroutineContext + job), job, resources)
            fixture.gate.beforeBold = { check(started.await(5, TimeUnit.SECONDS)) }
            try {
                reflowWithBufferedPages(fixture, release)
            } finally {
                release.countDown()
                fixture.gate.release.countDown()
                job.cancelAndJoin()
                resources.close()
                resources.awaitClosed()
                removeDisplayBoxCache(directory)
                try { assertEquals(0, fixture.fonts.active) } finally { fixture.fonts.bookFonts.close() }
            }
            assertEquals(0, fixture.fonts.duplicateReleases.get())
            assertEquals(0, resources.imageUsage.tasks)
            assertTrue(resources.imageUsage.owners.isEmpty())
        } }
    }

    @Test
    fun `连续重排抢占图片准备后字体等待期间再抢占只发布最终代次`() {
        val body = "<p>首页<img src='picture.png' style='width:30px;height:20px'/></p>" +
            (2..11).joinToString("") { "<p class='${if (it == 4) "after" else ""}' style='break-before:page'>第${it}页</p>" } +
            "<p id='late' style='break-before:page'>最终字体闸门</p>"
        val entries = cancellationBook(body, "@media (min-width:180px){#late{font-family:two;font-style:italic}}") +
            ("OPS/picture.png" to displayBoxPng(300, 200))
        withEpubBook(entries) { book -> runBlocking {
            val started = listOf(30, 60, 90).associateWith { CompletableDeferred<Unit>() }
            val releaseImage = CountDownLatch(1)
            val directory = displayBoxCacheDirectory()
            val resources = ReaderImageResources(directory, ::decodeDisplayBoxOriginal, sampleImage = { bytes, width ->
                started.getValue(width).complete(Unit)
                check(releaseImage.await(10, TimeUnit.SECONDS)) { "测试未释放图片解码闸门" }
                sampleDisplayBoxBitmap(bytes, width)
            })
            val job = Job(coroutineContext[Job])
            val fixture = CancellationFixture(book, CoroutineScope(coroutineContext + job), job, resources)
            try {
                preemptGenerations(fixture, started, releaseImage)
            } finally {
                releaseImage.countDown()
                fixture.gate.release.countDown()
                job.cancelAndJoin()
                resources.close()
                resources.awaitClosed()
                removeDisplayBoxCache(directory)
                try {
                    assertEquals(0, fixture.fonts.active)
                    assertEquals(0, fixture.fonts.duplicateReleases.get())
                    assertEquals(0, resources.imageUsage.tasks)
                    assertTrue(resources.imageUsage.owners.isEmpty())
                } finally {
                    fixture.fonts.bookFonts.close()
                }
            }
        } }
    }

    private suspend fun preemptGenerations(
        fixture: CancellationFixture,
        started: Map<Int, CompletableDeferred<Unit>>,
        releaseImage: CountDownLatch,
    ) {
        // 每代采样宽度不同，必须等到该代真正开始解码才重排。
        for ((i, width) in started.keys.withIndex()) {
            fixture.reader.setViewport(IntSize(120 + i * 30, 100), fixture.measurer,
                devicePixelRatio = (i + 1).toFloat())
            withTimeout(5_000) { started.getValue(width).await() }
            assertNull(fixture.reader.currentPage)
        }
        // 第三代首次命中媒体查询，字体与三次图片回调都在最终重排后才放行。
        withTimeout(5_000) { fixture.gate.started.await() }
        assertTrue(fixture.positions.isEmpty())
        assertTrue(fixture.fonts.active > 0)

        // 字体回调仍在旧代次中阻塞时继续重排，释放后只接受最终尺寸的页面。
        fixture.reader.setViewport(IntSize(220, 120), fixture.measurer)
        assertNull(fixture.reader.currentPage)
        releaseImage.countDown()
        fixture.gate.release.countDown()
        val first = awaitDisplayBoxChapter(fixture.reader).first()
        assertEquals(220, first.viewportWidth)
        assertEquals(30, assertNotNull(first.images.single().bitmap).width)
        assertEquals(220, fixture.reader.currentPage?.viewportWidth)
        assertEquals(listOf(fixture.reader.currentCfi), fixture.positions)
    }

    private suspend fun reflowWithBufferedPages(fixture: CancellationFixture, release: CountDownLatch) {
        val reader = fixture.reader
        reader.setViewport(IntSize(120, 60), fixture.measurer)
        // 第四页粗体等待首批被取走，后续八页可以入队。第十二页斜体加载时首批仍在解码。
        withTimeout(5_000) { fixture.gate.started.await() }
        assertTrue(fixture.gate.boldLoads.get() > 0)
        assertNull(reader.currentPage)
        reader.setViewport(IntSize(200, 100), fixture.measurer)
        release.countDown()
        fixture.gate.release.countDown()
        val pages = awaitDisplayBoxChapter(reader)
        assertTrue(pages.size >= 12 && pages.all { it.viewportWidth == 200 })
        assertEquals(listOf(reader.currentCfi), fixture.positions)
    }

    @Test
    fun `纯文字分页重排取消后只发布新代次并释放worker`() = withFixture { fixture, _ ->
        val reader = fixture.reader
        reader.setViewport(IntSize(120, 60), fixture.measurer)
        withTimeout(5_000) { fixture.gate.started.await() }
        assertTrue(fixture.fonts.active > 0)
        assertNull(reader.currentPage)
        // 分页当前正等待字体回调；纯章节搜索不依赖字体 worker，应可独立完成。
        assertEquals(240, reader.searchChapter(0, "后续").size)
        reader.setViewport(IntSize(200, 100), fixture.measurer)
        assertTrue(fixture.positions.isEmpty())
        fixture.gate.release.countDown()
        awaitPage(reader)
        assertEquals(200, reader.currentPage?.viewportWidth)
        assertEquals(listOf(reader.currentCfi), fixture.positions)
    }

    @Test
    fun `关书取消纯文字任务后旧页不发布且新书不受旧结果影响`() = withFixture { fixture, nextBook ->
        fixture.reader.setViewport(IntSize(120, 60), fixture.measurer)
        withTimeout(5_000) { fixture.gate.started.await() }
        fixture.job.cancel()
        val nextJob = Job()
        val nextFonts = BookFonts { null }
        val positions = mutableListOf<String>()
        val next = ReaderSession(nextBook, { null }, nextFonts, lazyOf(createFontFamilyResolver()),
            CoroutineScope(fixture.scope.coroutineContext + nextJob), onPositionChanged = positions::add)
        try {
            next.setViewport(IntSize(180, 80), fixture.measurer)
            awaitPage(next)
            val page = next.currentPage
            val cfi = next.currentCfi
            fixture.gate.release.countDown()
            fixture.job.join()
            assertNull(fixture.reader.currentPage)
            assertNull(fixture.reader.currentCfi)
            assertTrue(fixture.positions.isEmpty())
            assertEquals(0, fixture.gate.boldLoads.get(), "已取消字体加载返回后不得再解析第三段及后文")
            assertEquals(0, fixture.fonts.active, "关书必须由任务 finally 归还 lease，不能依赖 fonts.close")
            assertTrue(page === next.currentPage)
            assertEquals(cfi, next.currentCfi)
            assertEquals(listOf(cfi), positions)
        } finally {
            nextJob.cancelAndJoin()
            nextFonts.close()
        }
    }

    private fun withFixture(test: suspend (CancellationFixture, EpubBook) -> Unit) {
        withEpubBook(cancellationBook()) { book ->
            withEpubBook(progressBookEntries(listOf("<p>新书正文</p>"))) { nextBook ->
                runBlocking {
                    val job = Job(coroutineContext[Job])
                    val fixture = CancellationFixture(book, CoroutineScope(coroutineContext + job), job)
                    try {
                        test(fixture, nextBook)
                    } finally {
                        fixture.gate.release.countDown()
                        job.cancelAndJoin()
                        try {
                            assertEquals(0, fixture.fonts.active)
                            assertEquals(0, fixture.fonts.duplicateReleases.get())
                        } finally {
                            fixture.fonts.bookFonts.close()
                        }
                    }
                }
            }
        }
    }

    private suspend fun awaitPage(reader: ReaderSession) {
        withTimeout(5_000) {
            while (reader.currentPage == null) {
                check(!reader.currentChapterFailed) { "纯文字章节准备失败" }
                delay(1)
            }
        }
        assertNotNull(reader.currentCfi)
    }
}

private class CancellationFixture(book: EpubBook, val scope: CoroutineScope, val job: Job, images: ReaderImageResources? = null) {
    val gate = ParagraphFontGate()
    val fonts = CancellationFonts(gate)
    val positions = mutableListOf<String>()
    val reader = ReaderSession(book, { error("纯文字不应解图") }, fonts.bookFonts, lazyOf(createFontFamilyResolver()), scope,
        onPositionChanged = positions::add, imageResources = images)
    val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)
}

/** 不实现平台 sealed resolver；观察正式 BookFonts 加载入口，字形测量仍交给真实平台字体。 */
private class ParagraphFontGate {
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    val boldLoads = AtomicInteger()
    var beforeBold: () -> Unit = {}
    private val blocked = AtomicBoolean()

    fun load(request: BookFontRequest) {
        if (request.style == FontStyle.Italic && blocked.compareAndSet(false, true)) {
            started.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS)) { "测试未释放斜体加载" }
        }
        if (request.weight == FontWeight.Bold) {
            beforeBold()
            boldLoads.incrementAndGet()
        }
    }
}

private class CancellationFonts(gate: ParagraphFontGate) {
    private val loads = AtomicInteger()
    private val releases = AtomicInteger()
    val duplicateReleases = AtomicInteger()
    val active get() = loads.get() - releases.get()
    val bookFonts = BookFonts { request ->
        loads.incrementAndGet()
        gate.load(request)
        val font = Font("serif", request.weight, request.style)
        val released = AtomicBoolean()
        LoadedBookFont(font) {
            if (!released.compareAndSet(false, true)) duplicateReleases.incrementAndGet()
            releases.incrementAndGet()
        }
    }
}

private fun cancellationBook(
    body: String = "<p>首段正文</p><p id=\"gate\">第二段原生测量</p>" +
        (0 until 240).joinToString("") { "<p class=\"after\">后续第${it}段正文</p>" },
    extraCss: String = "",
): Map<String, ByteArray> {
    val css = """
        @font-face { font-family: one; src: url(one.otf) }
        @font-face { font-family: two; src: url(two.otf); font-style:italic }
        @font-face { font-family: three; src: url(three.otf); font-weight:700 }
        html,body,p { margin:0; padding:0 } p { font-family: one; font-size:16px; line-height:20px }
        #gate { font-family:two; font-style:italic } .after { font-family:three; font-weight:bold }
    """.trimIndent() + extraCss
    return progressBookEntries(listOf(body), css).toMutableMap().apply {
        this["OPS/book.opf"] = getValue("OPS/book.opf").decodeToString().replace("</manifest>",
            "<item id=\"one\" href=\"one.otf\" media-type=\"font/otf\"/>" +
                "<item id=\"two\" href=\"two.otf\" media-type=\"font/otf\"/>" +
                "<item id=\"three\" href=\"three.otf\" media-type=\"font/otf\"/></manifest>").encodeToByteArray()
        val sfnt = ByteArray(28).also { it[1] = 1; it[5] = 1; it[23] = 28 }
        this["OPS/one.otf"] = sfnt
        this["OPS/two.otf"] = sfnt
        this["OPS/three.otf"] = sfnt
    }
}
