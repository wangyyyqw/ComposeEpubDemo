package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.MAX_EPUB_CHAPTER_BYTES
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.cssDensity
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
import kotlin.test.assertSame
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** T1只使用a94ce67已有API，先在旧生产真实运行，不能用新API编译失败充当红测。 */
class ReaderImageOwnershipSessionTest {
    @Test
    fun `重排后旧纸面归还时停留在原页也能恢复预排`() = withOwnershipSession(
        budget = ChapterCacheBudget(180_000),
    ) { f ->
        f.reader.setViewport(IntSize(200, 250), f.measurer)
        val page = awaitDisplayBoxChapter(f.reader).first()
        val lease = assertNotNull(f.reader.retainPresentedPages(listOf(page)))
        try {
            f.reader.setViewport(IntSize(198, 250), f.measurer)
            awaitDisplayBoxChapter(f.reader)
            assertTrue(1 in f.reader.cacheUsage.skippedChapters)
        } finally { lease.close() }
        val origin = f.reader.currentPage
        withTimeout(5_000) { while (f.reader.pageAt(PageTarget(1, 0)) == null) delay(1) }
        assertSame(origin, f.reader.currentPage)
        assertFalse(f.reader.memoryUsage.overBudget)
    }

    @Test
    fun `旧纸面释放后在抵达章末前恢复被跳过的同向预排`() {
        val entries = ownershipBookEntries().toMutableMap().apply {
            this["OPS/c0.xhtml"] = "<html><body><p>甲</p><p style='break-before:page'>乙</p><p style='break-before:page'>丙</p></body></html>".encodeToByteArray()
        }
        withOwnershipSession(entries, budget = ChapterCacheBudget(180_000)) { f ->
            f.reader.setViewport(IntSize(200, 250), f.measurer)
            val page = awaitDisplayBoxChapter(f.reader).first()
            val lease = assertNotNull(f.reader.retainPresentedPages(listOf(page)))
            try {
                f.reader.setViewport(IntSize(198, 250), f.measurer)
                assertEquals(3, awaitDisplayBoxChapter(f.reader).size)
                assertTrue(1 in f.reader.cacheUsage.skippedChapters)
            } finally { lease.close() }
            assertTrue(f.reader.turnPage(true))
            assertFalse(1 in f.reader.cacheUsage.skippedChapters)
            withTimeout(5_000) { while (f.reader.pageAt(PageTarget(1, 0)) == null) delay(1) }
            assertEquals(2, f.reader.currentChapterPageNumber)
        }
    }

    @Test
    fun `呈现纸面占满预算时重排保护当前页并暂停邻章预取`() = withOwnershipSession(
        budget = ChapterCacheBudget(180_000),
    ) { f ->
        f.reader.setViewport(IntSize(200, 250), f.measurer)
        val page = awaitDisplayBoxChapter(f.reader).first()
        val lease = assertNotNull(f.reader.retainPresentedPages(listOf(page)))
        try {
            f.reader.setViewport(IntSize(198, 250), f.measurer)
            awaitDisplayBoxChapter(f.reader)
            assertEquals(198, assertNotNull(f.reader.currentPage).viewportWidth)
            assertTrue(1 in f.reader.cacheUsage.skippedChapters)
            assertTrue(f.reader.memoryUsage.overBudget)
        } finally { lease.close() }
        assertEquals(0L, f.reader.memoryUsage.presentedLayerBytes)
    }

    @Test
    fun `当前章完成后导航远章仍共享相同精确变体`() = withEpubBook(ownershipBookEntries()) { book ->
        runBlocking {
            val directory = displayBoxCacheDirectory()
            val calls = AtomicInteger()
            val resources = ReaderImageResources(directory, ::decodeDisplayBoxOriginal, sampleImage = { bytes, width ->
                calls.incrementAndGet()
                sampleDisplayBoxBitmap(bytes, width)
            })
            try {
                withDisplayBoxSession(book, resources) { reader, measurer ->
                    reader.setViewport(IntSize(200, 250), measurer, devicePixelRatio = 2f)
                    val first = assertNotNull(awaitDisplayBoxChapter(reader).flatMap { it.images }.single().bitmap)
                    reader.jumpToChapter(3)
                    withTimeout(5_000) {
                        while (reader.currentChapterIndex != 3 || reader.currentChapterPageCount == null) delay(1)
                    }
                    val second = assertNotNull(reader.currentPage?.images?.single()?.bitmap)
                    assertEquals(1, calls.get(), "完成态仍由当前章持有时，远章不得重新解码")
                    assertSame(first, second)
                    assertEquals(121, second.width)
                }
            } finally { resources.close(); removeDisplayBoxCache(directory) }
        }
    }

    @Test
    fun `实际Session呈现桥在退出章节后仍保护当前与目标再自然归还`() = withOwnershipSession() { f ->
        f.reader.setViewport(IntSize(200, 250), f.measurer)
        val current = assertNotNull(awaitDisplayBoxChapter(f.reader).firstOrNull { it.images.isNotEmpty() })
        f.reader.jumpToChapter(3)
        awaitOwnershipChapter(f.reader, 3)
        val target = assertNotNull(f.reader.currentPage)
        val currentLease = assertNotNull(f.reader.retainPresentedPages(listOf(current)))
        val layer = assertNotNull(f.reader.retainPresentedPages(listOf(current)))
        assertEquals(200L * 250 * 4, f.reader.memoryUsage.presentedLayerBytes)
        layer.close()
        assertEquals(200L * 250 * 4, f.reader.memoryUsage.presentedLayerBytes)
        val targetLease = assertNotNull(f.reader.retainPresentedPages(listOf(target)))
        f.job.cancelAndJoin()
        assertEquals(mapOf(ReaderImageOwnerKind.Presenting to 2), f.resources.imageUsage.owners)
        assertEquals(1, f.resources.imageUsage.bitmapCount)
        currentLease.onForgotten()
        assertEquals(1, f.resources.imageUsage.bitmapCount)
        targetLease.onForgotten()
        assertEquals(0L, f.reader.memoryUsage.presentedLayerBytes)
        assertEquals(0, f.resources.imageUsage.bitmapCount)
        assertEquals(0, f.resources.imageUsage.variants)
    }

    @Test
    fun `准备章节失败后两个生命周期owner都归还`() {
        // 仅保留一个超限章节，避免自动恢复到后续可读章。
        val entries = progressBookEntries(listOf("")) +
            ("OPS/chapter0.xhtml" to ByteArray(MAX_EPUB_CHAPTER_BYTES.toInt() + 1) { 32 })
        withOwnershipSession(entries) { f ->
            assertEquals("OPS/chapter0.xhtml", f.book.chapters.single().path)
            f.reader.setViewport(IntSize(200, 250), f.measurer)
            withTimeout(5_000) {
                while (!f.reader.currentChapterFailed || f.resources.imageUsage.owners.isNotEmpty()) delay(1)
            }
            assertEquals(0, f.resources.imageUsage.tasks)
            assertEquals(0, f.resources.imageUsage.bitmapCount)
        }
    }

    @Test
    fun `位置发布回调失败与预算拒收不泄漏临时所有者`() {
        val callbacks = AtomicInteger()
        withOwnershipSession(budget = ChapterCacheBudget(0), onPosition = {
            if (callbacks.incrementAndGet() == 1) error("测试发布回调失败")
        }) { f ->
            f.reader.setViewport(IntSize(200, 250), f.measurer)
            withTimeout(5_000) {
                while (!f.reader.currentChapterFailed || f.resources.imageUsage.owners[ReaderImageOwnerKind.Preparing] != null) delay(1)
            }
            assertNotNull(f.reader.currentPage, "已经发布的稳定页仍保留")
            assertTrue(f.reader.cacheUsage.overBudget, "当前章不因软预算被拒绝")
            assertTrue(1 in f.reader.cacheUsage.skippedChapters)
            assertEquals(1, f.resources.imageUsage.owners[ReaderImageOwnerKind.Chapter])
            f.job.cancelAndJoin()
            assertTrue(f.resources.imageUsage.owners.isEmpty())
            assertEquals(0, f.resources.imageUsage.variants)
        }
    }

    @Test
    fun `邻章实际解码后被软预算拒收会归还其全部所有权`() {
        val calls = AtomicInteger()
        val entries = ownershipBookEntries().toMutableMap().apply {
            this["OPS/c0.xhtml"] = "<html><body style='margin:0'><p>甲</p></body></html>".encodeToByteArray()
            this["OPS/c1.xhtml"] = "<html><body><p>乙</p><img src='picture.png' width='60'/><p>丙</p></body></html>".encodeToByteArray()
        }
        withOwnershipSession(entries, budget = ChapterCacheBudget(4096), sample = { bytes, width ->
            calls.incrementAndGet(); sampleDisplayBoxBitmap(bytes, width)
        }) { f ->
            f.reader.setViewport(IntSize(200, 250), f.measurer)
            awaitDisplayBoxChapter(f.reader)
            withTimeout(5_000) {
                while (1 !in f.reader.cacheUsage.skippedChapters ||
                    f.resources.imageUsage.owners[ReaderImageOwnerKind.Preparing] != null ||
                    f.resources.imageUsage.owners[ReaderImageOwnerKind.Chapter] != 1) delay(1)
            }
            assertEquals(1, calls.get(), "必须真的发生邻章解码，不能只测预先跳过")
            assertEquals(0, f.resources.imageUsage.bitmapCount)
            assertEquals(0, f.resources.imageUsage.variants)
            assertNotNull(f.reader.currentPage)
            assertFalse(f.reader.cacheUsage.overBudget)
        }
    }

    @Test
    fun `重排丢弃阻塞旧代并保留内点CFI且只改DPR使用新目标`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        try {
            withOwnershipSession(sample = { bytes, width ->
                if (width == 80) {
                    started.complete(Unit); check(release.await(5, TimeUnit.SECONDS))
                }
                calls.incrementAndGet(); sampleDisplayBoxBitmap(bytes, width)
            }, entries = ownershipBookEntries().toMutableMap().apply {
                this["OPS/c0.xhtml"] = "<html><body style='margin:0'><p>前文</p><img src='picture.png' style='display:block;width:50%'/><p>后文</p></body></html>".encodeToByteArray()
            }) { f ->
                f.reader.setViewport(IntSize(200, 250), f.measurer)
                val cfi = assertNotNull(awaitDisplayBoxChapter(f.reader).flatMap { it.images }.single().cfi)
                f.reader.restoreCfi(cfi)
                awaitDisplayBoxChapter(f.reader)
                f.reader.setViewport(IntSize(160, 250), f.measurer)
                withTimeout(5_000) { started.await() }
                f.reader.setViewport(IntSize(160, 250), f.measurer, devicePixelRatio = 2f)
                awaitDisplayBoxChapter(f.reader)
                assertEquals(160, f.reader.currentPage?.images?.single()?.bitmap?.width)
                assertEquals(cfi, f.reader.readingCfi)
                assertEquals(1L, release.count, "新目标不能持worker等待旧采样")
                assertTrue(f.resources.imageUsage.retiringTasks >= 1)
                release.countDown()
            }
        } finally { release.countDown() }
    }
}

private data class OwnershipSessionFixture(
    val book: EpubBook,
    val reader: ReaderSession,
    val resources: ReaderImageResources,
    val job: Job,
    val measurer: TextMeasurer,
)

private fun withOwnershipSession(
    entries: Map<String, ByteArray> = ownershipBookEntries(),
    budget: ChapterCacheBudget = ChapterCacheBudget(),
    onPosition: (String) -> Unit = {},
    sample: (ByteArray, Int) -> ImageBitmap? = ::sampleDisplayBoxBitmap,
    test: suspend CoroutineScope.(OwnershipSessionFixture) -> Unit,
) = withEpubBook(entries) { book ->
    runBlocking {
        val directory = displayBoxCacheDirectory()
        val resources = ReaderImageResources(directory, ::decodeDisplayBoxOriginal, sampleImage = sample)
        val resolver = createFontFamilyResolver()
        val fonts = BookFonts { null }
        val job = Job(coroutineContext[Job])
        val reader = ReaderSession(book, ::decodeDisplayBoxOriginal, fonts, lazyOf(resolver),
            CoroutineScope(coroutineContext + job), onPositionChanged = onPosition, cacheBudget = budget, imageResources = resources)
        try { test(OwnershipSessionFixture(book, reader, resources, job, TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr))) }
        finally {
            job.cancelAndJoin()
            fonts.close()
            resources.close(); resources.awaitClosed()
            removeDisplayBoxCache(directory)
        }
        assertTrue(resources.imageUsage.owners.isEmpty(), "会话结束后不能残留准备或章节所有者")
        assertEquals(0, resources.imageUsage.tasks)
        assertEquals(0, resources.imageUsage.bitmapCount)
    }
}

private suspend fun awaitOwnershipChapter(reader: ReaderSession, index: Int) = withTimeout(5_000) {
    while (reader.currentChapterIndex != index || reader.currentChapterPageCount == null) delay(1)
}

internal fun ownershipBookEntries(picture: ByteArray = displayBoxPng(300, 200)): Map<String, ByteArray> = buildMap {
    put("META-INF/container.xml", "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>".encodeToByteArray())
    put("OPS/book.opf", ("<package><manifest>" + (0..3).joinToString("") {
        "<item id='c$it' href='c$it.xhtml' media-type='application/xhtml+xml'/>"
    } + "</manifest><spine>" + (0..3).joinToString("") { "<itemref idref='c$it'/>" } + "</spine></package>").encodeToByteArray())
    for (index in 0..3) {
        val image = if (index == 0 || index == 3) "<img src='picture.png' style='display:block;width:60.25px'/>" else ""
        put("OPS/c$index.xhtml", "<html><body style='margin:0'><p>章节$index</p>$image<p>后文</p></body></html>".encodeToByteArray())
    }
    put("OPS/picture.png", picture)
}
