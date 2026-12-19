package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubImageMetadata
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderImage
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.Source

/** S84a：通过正式 prepare/bind/Session 观察原字节预算；不代表像素或物理内存预算。 */
class ReaderEncodedImageBudgetTest {
    @Test
    fun `多源累计耗尽在完整读取前拒绝且Session正文CFI几何与complete不变`() {
        val picture = displayBoxPng()
        val spec = DisplayBoxBookSpec("<p>前文</p>" + encodedImages("first", "second", "third") + "<p>后文</p>", picture)
        var reference: List<EncodedPageFact>? = null
        assertEquals(64L * 1024 * 1024, ReaderImagePolicy().maxEncodedImageBytes)
        for (count in listOf(3, 2)) withEncodedBudget(spec, picture.size.toLong() * count) { f ->
            val opens = observeEncodedSources(f.book)
            withEncodedSession(f) { s ->
                s.reader.setViewport(IntSize(200, 250), s.measurer)
                s.complete()
                val pages = s.pages()
                val images = displayBoxImages(pages)
                assertEquals(count, images.count { it.bitmap != null })
                assertTrue(pages.joinToString { it.sourceText }.contains("后文"))
                assertNotNull(s.reader.currentCfi)
                assertTrue(images.all { it.cfi != null })
                assertFalse(s.reader.currentChapterPending)
                assertEquals(pages.size, s.reader.currentChapterPageCount)
                val facts = pages.map(::encodedPageFact)
                if (count == 3) reference = facts else assertEquals(reference, facts)
                assertEquals(count + 3, opens.size, "三个头探测之外，只允许已准入的完整 ZIP source")
                assertEquals(count, f.samples.get())
                if (count == 2) {
                    val denied = images.single { it.bitmap == null }
                    assertEquals(1, opens.count { it == denied.resourcePath }, "预算拒图只能探头，不能完整读取")
                }
            }
            assertEquals(0L, f.resources.encodedImageBytes)
        }
    }

    @Test
    fun `并存准备同key同内容的独立读取分别计费且clear后立即可重试`() =
        withEncodedBudget(ownershipSpec(), displayBoxPng().size.toLong() * 2) { f ->
            val one = f.prepare()
            val two = f.prepare()
            val size = f.book.probeImageResource("OPS/picture.png").uncompressedBytes!!
            assertEquals(size * 2, f.resources.encodedImageBytes)
            assertEquals(2, f.reads.get(), "不按 key 或内容哈希合并独立读取分配")
            assertNotNull(ownershipBind(f.book, one).single().images.single().bitmap)
            assertNotNull(ownershipBind(f.book, two).single().images.single().bitmap)
            val denied = f.prepare()
            assertNull(ownershipBind(f.book, denied).single().images.single().bitmap)
            assertEquals(2, f.reads.get())
            one.displayBoxes?.clear()
            one.displayBoxes?.clear()
            assertEquals(size, f.resources.encodedImageBytes)
            val retry = f.prepare()
            assertNotNull(ownershipBind(f.book, retry).single().images.single().bitmap)
            assertEquals(3, f.reads.get())
        }

    @Test
    fun `规范别名正文与原图装饰只计同一个数组且保持自然装饰尺寸`() {
        val picture = displayBoxPng()
        val originalBytes = AtomicReference<ByteArray>()
        val spec = DisplayBoxBookSpec("<p>前文</p><img src='PICTURE.PNG' width='30'/>" +
            "<img src='picture.png' width='30'/><p>后文</p>", picture,
            bodyStyle = "background-image:url(picture.png);border:6px solid;border-image:url(PICTURE.PNG) 12 repeat")
        withEncodedBudget(spec, picture.size.toLong(), decode = { bytes ->
            originalBytes.set(bytes); decodeDisplayBoxOriginal(bytes)
        }, sample = { bytes, width ->
            assertSame(originalBytes.get(), bytes)
            sampleDisplayBoxBitmap(bytes, width)
        }) { f ->
            val prepared = f.prepare()
            val pages = ownershipBind(f.book, prepared)
            val images = displayBoxImages(pages)
            assertEquals(1, f.reads.get())
            assertEquals(picture.size.toLong(), f.resources.encodedImageBytes)
            assertEquals(2, images.size)
            assertSame(assertNotNull(images[0].bitmap), images[1].bitmap)
            assertEquals(30, images[0].bitmap?.width)
            assertEquals(120, pages.first().authorPageBackgroundImage?.bitmap?.width)
            prepared.displayBoxes?.clear()
            assertEquals(0L, f.resources.encodedImageBytes)
        }
    }

    @Test
    fun `取消阻塞采样并清桥后新代缺图complete直到旧真实任务退出才可重试`() {
        val picture = displayBoxPng()
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        try {
            withEncodedBudget(ownershipSpec(), picture.size.toLong(), sample = { bytes, width ->
                started.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
                sampleDisplayBoxBitmap(bytes, width)
            }) { f ->
                val owner = f.owner()
                val first = f.prepare(owner)
                val abandoned = async(start = CoroutineStart.UNDISPATCHED) { ownershipBind(f.book, first) }
                try {
                    withTimeout(5_000) { started.await() }
                    val task = f.decodeTask()
                    abandoned.cancelAndJoin(); owner.close(); first.displayBoxes?.clear()
                    assertEquals(picture.size.toLong(), f.resources.encodedImageBytes)
                    assertEquals(1, f.resources.imageUsage.retiringTasks)
                    val opens = observeEncodedSources(f.book)
                    withEncodedSession(f) { s ->
                        s.reader.setViewport(IntSize(200, 250), s.measurer)
                        s.complete()
                        assertNull(displayBoxImages(s.pages()).single().bitmap)
                        assertNotNull(s.reader.currentCfi)
                        assertTrue(s.pages().joinToString { it.sourceText }.contains("后文"))
                        assertEquals(1L, release.count)
                        assertEquals(listOf("OPS/picture.png"), opens.toList(), "新代只有头探测，无完整读取或等待腾空间")
                        release.countDown()
                        withTimeout(5_000) { task.join() }
                        assertEquals(0L, f.resources.encodedImageBytes)
                        s.reader.setViewport(IntSize(200, 260), s.measurer)
                        s.complete()
                        assertNotNull(displayBoxImages(s.pages()).single().bitmap)
                    }
                } finally { release.countDown(); abandoned.cancelAndJoin() }
            }
        } finally { release.countDown() }
    }

    @Test
    fun `准备中的正文兼装饰原图取消仍由真实decode独立pin占额`() {
        val picture = displayBoxPng()
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val spec = ownershipSpec().copy(bodyStyle = "background-image:url(picture.png)")
        try {
            withEncodedBudget(spec, picture.size.toLong(), decode = { bytes ->
                started.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
                decodeDisplayBoxOriginal(bytes)
            }) { f ->
                val owner = f.owner()
                val abandoned = async(start = CoroutineStart.UNDISPATCHED) { f.prepare(owner) }
                try {
                    withTimeout(5_000) { started.await() }
                    val task = f.decodeTask()
                    abandoned.cancelAndJoin(); owner.close()
                    assertEquals(picture.size.toLong(), f.resources.encodedImageBytes)
                    val denied = f.prepare()
                    assertNull(ownershipBind(f.book, denied).single().images.single().bitmap)
                    assertTrue(denied.images.bitmaps.isEmpty())
                    assertEquals(1, f.reads.get())
                    release.countDown()
                    withTimeout(5_000) { task.join() }
                    assertEquals(0L, f.resources.encodedImageBytes)
                    val retry = f.prepare()
                    assertEquals(120, retry.images.bitmaps["OPS/picture.png"]?.width)
                    assertEquals(60, ownershipBind(f.book, retry).single().images.single().bitmap?.width)
                } finally { release.countDown(); abandoned.cancelAndJoin() }
            }
        } finally { release.countDown() }
    }

    @Test
    fun `未首恢复取消覆盖completion释放pin且新同key可重试`() =
        withEncodedBudget(ownershipSpec(), displayBoxPng().size.toLong(), queued = true) { f ->
            val queue = assertNotNull(f.queue)
            val owner = f.owner()
            val first = f.prepare(owner)
            val abandoned = async(start = CoroutineStart.UNDISPATCHED) { ownershipBind(f.book, first) }
            try {
                queue.awaitSize(1)
                val task = f.decodeTask()
                assertEquals(0, f.samples.get())
                abandoned.cancelAndJoin(); owner.close(); first.displayBoxes?.clear()
                assertFalse(task.isCompleted)
                queue.runAll()
                withTimeout(5_000) { task.join() }
                assertEquals(0, f.samples.get())
                assertEquals(0L, f.resources.encodedImageBytes)
                val retry = f.prepare()
                val bound = async(start = CoroutineStart.UNDISPATCHED) { ownershipBind(f.book, retry) }
                queue.pumpUntil(bound)
                assertNotNull(bound.await().single().images.single().bitmap)
                assertEquals(1, f.samples.get())
            } finally { abandoned.cancelAndJoin() }
        }

    @Test
    fun `部分成功后其它源抛错归还已完成桥与未首恢复装饰pin`() {
        val picture = displayBoxPng()
        val spec = DisplayBoxBookSpec("<p>前文</p><img src='first.png' width='30'/>" +
            "<div style='background-image:url(second.png)'><img src='second.png' width='30'/></div>" +
            "<img src='third.png' width='30'/><p>后文</p>", picture)
        withEncodedBudget(spec, picture.size.toLong() * 3, queued = true) { f ->
            val queue = assertNotNull(f.queue)
            val preparation = async(start = CoroutineStart.UNDISPATCHED) {
                runCatching { f.prepare(read = { path ->
                    if (path.endsWith("third.png")) error("测试：第三来源失败")
                    f.book.readResource(path)
                }) }
            }
            queue.awaitSize(1)
            withTimeout(5_000) { preparation.join() }
            assertEquals("测试：第三来源失败", preparation.await().exceptionOrNull()?.message)
            assertEquals(0, f.samples.get())
            queue.runAll()
            assertEquals(0L, f.resources.encodedImageBytes, "成功同胞与未交付装饰任务都必须归还")
            val retry = async(start = CoroutineStart.UNDISPATCHED) { f.prepare() }
            queue.pumpUntil(retry)
            val bound = async(start = CoroutineStart.UNDISPATCHED) { ownershipBind(f.book, retry.await()) }
            queue.pumpUntil(bound)
            assertTrue(bound.await().flatMap { it.images }.all { it.bitmap != null })
        }
    }

    @Test
    fun `读取空结果越界与异常都归还预留并保留metadata和后续重试`() =
        withEncodedBudget(ownershipSpec(), displayBoxPng().size.toLong()) { f ->
            val picture = assertNotNull(f.book.readResource("OPS/picture.png"))
            for (bytes in listOf(null, byteArrayOf(), picture.copyOf(picture.size + 1))) {
                val prepared = f.prepare(read = { bytes })
                assertEquals(IntSize(120, 80), prepared.images.metadata["OPS/picture.png"]?.intrinsicSize)
                val pages = ownershipBind(f.book, prepared)
                assertNull(pages.single().images.single().bitmap)
                assertNotNull(pages.single().images.single().cfi)
                assertTrue(pages.joinToString { it.sourceText }.contains("后文"))
                assertEquals(0L, f.resources.encodedImageBytes)
            }
            val failure = runCatching { f.prepare(read = { error("测试：读取失败") }) }
            assertEquals("测试：读取失败", failure.exceptionOrNull()?.message)
            assertEquals(0L, f.resources.encodedImageBytes)
            val retry = f.prepare()
            assertNotNull(ownershipBind(f.book, retry).single().images.single().bitmap)
        }

    @Test
    fun `未知条目大小仍是未知且真实ZIP大小允许小额预算读取`() =
        withEncodedBudget(ownershipSpec(), displayBoxPng().size.toLong()) { f ->
            val old = EpubImageMetadata("OPS/picture.png", true, true, IntSize(120, 80))
            assertNull(old.uncompressedBytes)
            val denied = f.prepare(probe = { old })
            assertNull(ownershipBind(f.book, denied).single().images.single().bitmap)
            assertEquals(0, f.reads.get(), "未知长度不能伪造为零后读取")
            assertEquals(old, denied.images.metadata[old.sourceKey])
            val retry = f.prepare()
            assertNotNull(ownershipBind(f.book, retry).single().images.single().bitmap)
            assertEquals(1, f.reads.get(), "真实 ZIP 大小必须支持小额预算，不保守占用20MiB")
        }

    @Test
    fun `Session准备成功但尚未恢复调用者时取消也清桥归零`() =
        withEncodedBudget(ownershipSpec().copy(bodyStyle = "background-image:url(picture.png)"), displayBoxPng().size.toLong()) { f ->
            val readStarted = CompletableDeferred<Unit>()
            val releaseRead = CountDownLatch(1)
            observeEncodedSources(f.book) { path ->
                if (path.name == "picture.png" && f.resources.encodedImageBytes > 0 && !readStarted.isCompleted) {
                    readStarted.complete(Unit)
                    check(releaseRead.await(5, TimeUnit.SECONDS)) { "测试未释放已预留的包内图片读取" }
                }
            }
            withEncodedSession(f) { s ->
                val wake = readStarted.invokeOnCompletion { s.queue.wakeUp() }
                try {
                    s.reader.setViewport(IntSize(200, 250), s.measurer)
                    s.queue.pumpUntil { readStarted.isCompleted }
                    // 真实读取被挡住，调用方已挂起；放行后只等准备结果排队，不运行它。
                    releaseRead.countDown()
                    s.queue.awaitSize(1)
                    assertEquals(displayBoxPng().size.toLong(), f.resources.encodedImageBytes)
                    assertEquals(0, f.samples.get())
                    assertNull(s.reader.currentPage)
                    s.job.cancel()
                    s.queue.pumpUntil(s.job)
                    assertEquals(0L, f.resources.encodedImageBytes)
                } catch (error: TimeoutCancellationException) {
                    val reader = s.reader
                    val page = reader.currentPage
                    error.addSuppressed(IllegalStateException(
                        "图片准备交接等待超时：读取已到达=${readStarted.isCompleted}，读取未放行=${releaseRead.count > 0}，" +
                            "排队=${s.queue.pendingCount}，章=${reader.currentChapterIndex}，总页数=${reader.currentChapterPageCount}，" +
                            "待完成=${reader.currentChapterPending}，失败=${reader.currentChapterFailed}，" +
                            "页宽=${page?.viewportWidth}，页高=${page?.viewportHeight}，CFI=${reader.currentCfi}，" +
                            "原字节=${f.resources.encodedImageBytes}，采样=${f.samples.get()}，任务=${f.resources.imageUsage.tasks}",
                    ))
                    throw error
                } finally {
                    releaseRead.countDown()
                    wake.dispose()
                }
            }
        }

    @Test
    fun `纯背景边框旧解码取消后新Session不等retiring即缺图complete再恢复自然装饰`() {
        val picture = displayBoxPng()
        val spec = DisplayBoxBookSpec("<p>前文</p><div style='border:6px solid;" +
            "border-image:url(picture.png) 12 repeat'>边框正文</div><p>后文</p>", picture,
            bodyStyle = "background-image:url(PICTURE.PNG)")
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        try {
            withEncodedBudget(spec, picture.size.toLong(), decode = { bytes ->
                started.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
                decodeDisplayBoxOriginal(bytes)
            }) { f ->
                val owner = f.owner()
                val abandoned = async(start = CoroutineStart.UNDISPATCHED) { f.prepare(owner) }
                try {
                    withTimeout(5_000) { started.await() }
                    val stopped = CompletableDeferred<Unit>()
                    f.decodeTask().invokeOnCompletion { stopped.complete(Unit) }
                    withTimeout(5_000) { abandoned.cancelAndJoin() }
                    owner.close()
                    assertEquals(picture.size.toLong(), f.resources.encodedImageBytes)
                    assertEquals(1, f.resources.imageUsage.retiringTasks)
                    val opens = observeEncodedSources(f.book)
                    withEncodedSession(f) { s ->
                        s.reader.setViewport(IntSize(200, 250), s.measurer)
                        s.complete()
                        val missing = s.pages()
                        assertTrue(displayBoxImages(missing).isEmpty(), "夹具不能含正文 img")
                        assertTrue(missing.all { it.authorPageBackgroundImage == null })
                        assertTrue(missing.flatMap { it.borders }.all { it.borderImage?.bitmap == null })
                        assertTrue(missing.joinToString { it.sourceText }.contains("后文"))
                        assertNotNull(s.reader.currentCfi)
                        assertFalse(s.reader.currentChapterPending)
                        assertEquals(missing.size, s.reader.currentChapterPageCount)
                        assertEquals(1L, release.count, "旧 decoder 尚未放行，新章必须已经 complete")
                        assertEquals(picture.size.toLong(), f.resources.encodedImageBytes)
                        assertEquals(listOf("OPS/picture.png"), opens.toList(), "同一实际ZIP键只探测一次")
                        assertEquals(1, f.reads.get())
                        release.countDown()
                        withTimeout(5_000) { stopped.await() }
                        assertEquals(0L, f.resources.encodedImageBytes)
                        s.reader.setViewport(IntSize(200, 260), s.measurer)
                        s.complete()
                        val restored = s.pages()
                        assertEquals(120, restored.first().authorPageBackgroundImage?.bitmap?.width)
                        val borders = restored.flatMap { it.borders }.mapNotNull { it.borderImage }
                        assertTrue(borders.isNotEmpty())
                        assertTrue(borders.all { it.bitmap?.width == 120 })
                    }
                } finally { release.countDown(); withTimeout(5_000) { abandoned.cancelAndJoin() } }
            }
        } finally { release.countDown() }
    }

    @Test
    fun `四个有效装饰decoder占满许可和额度时不同来源的新Session不排队也能complete`() {
        val picture = displayBoxPng()
        val blockedSpec = DisplayBoxBookSpec(listOf("first", "second", "third", "fourth").joinToString("") {
            "<div style='background-image:url($it.png)'>阻塞装饰正文</div>"
        }, picture)
        val entries = displayBoxEntries(blockedSpec).toMutableMap().apply {
            for (name in listOf("first", "second", "third", "fourth")) put("OPS/$name.png", picture)
        }
        val release = CountDownLatch(1)
        val started = Channel<Unit>(Channel.UNLIMITED)
        try {
            withEpubBook(entries) { blockedBook ->
                withEncodedBudget(DisplayBoxBookSpec("<p>前文</p><p>后文</p>", picture,
                    bodyStyle = "background-image:url(picture.png)"), picture.size.toLong() * 4, decode = { bytes ->
                    started.trySend(Unit)
                    check(release.await(5, TimeUnit.SECONDS))
                    decodeDisplayBoxOriginal(bytes)
                }) { f ->
                    val owner = f.owner()
                    val reads = AtomicInteger()
                    val blocked = async(start = CoroutineStart.UNDISPATCHED) {
                        val chapter = blockedBook.loadChapter(0)
                        f.resources.prepareForDisplayBoxes(chapter, prepareChapterStyles(chapter), IntSize(200, 250), owner,
                            probeArchive = { blockedBook.probeImageResource(it) }, readArchive = {
                                reads.incrementAndGet(); blockedBook.readResource(it, f.resources.archiveImageByteLimit)
                            })
                    }
                    try {
                        withTimeout(5_000) { repeat(4) { started.receive() } }
                        assertEquals(4, reads.get())
                        assertEquals(4, f.resources.imageUsage.tasks)
                        assertEquals(0, f.resources.imageUsage.retiringTasks)
                        assertEquals(picture.size.toLong() * 4, f.resources.encodedImageBytes)
                        val opens = observeEncodedSources(f.book)
                        withEncodedSession(f) { s ->
                            s.reader.setViewport(IntSize(200, 250), s.measurer)
                            s.complete()
                            val pages = s.pages()
                            assertTrue(displayBoxImages(pages).isEmpty())
                            assertTrue(pages.all { it.authorPageBackgroundImage == null })
                            assertTrue(pages.joinToString { it.sourceText }.contains("后文"))
                            assertNotNull(s.reader.currentCfi)
                            assertEquals(pages.size, s.reader.currentChapterPageCount)
                            assertEquals(1L, release.count, "四个有效 decoder 仍占着许可，拒图不能排许可队列")
                            assertEquals(listOf("OPS/picture.png"), opens.toList(), "新来源只能探头")
                            assertEquals(picture.size.toLong() * 4, f.resources.encodedImageBytes)
                            assertEquals(4, f.resources.imageUsage.tasks, "预算拒绝不应再创建第五个任务")
                        }
                    } finally {
                        release.countDown()
                        withTimeout(5_000) { blocked.cancelAndJoin() }
                        if (!blocked.isCancelled) blocked.await().displayBoxes?.clear()
                        owner.close()
                    }
                }
            }
        } finally { release.countDown(); started.close() }
    }

    @Test
    fun `纯装饰有效在途及完成态共享在额度满时不重复预留或完整读取`() {
        val picture = displayBoxPng()
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        try {
            withEpubBook(displayBoxEntries(ownershipSpec())) { bodyBook ->
                withEncodedBudget(DisplayBoxBookSpec("<p>装饰正文</p>", picture,
                    bodyStyle = "background-image:url(picture.png)"), picture.size.toLong(), decode = { bytes ->
                    started.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS))
                    decodeDisplayBoxOriginal(bytes)
                }) { f ->
                    val first = async(start = CoroutineStart.UNDISPATCHED) { f.prepare() }
                    val queue = EncodedQueue()
                    val shared = async(queue) { f.prepare() }
                    try {
                        withTimeout(5_000) { started.await() }
                        queue.runAll()
                        assertFalse(shared.isCompleted, "有效在途请求应等待原任务，不能因重复预留而拒图")
                        assertEquals(1, f.resources.imageUsage.tasks)
                        assertEquals(1, f.reads.get())
                        assertEquals(picture.size.toLong(), f.resources.encodedImageBytes)
                        release.countDown()
                        queue.pumpUntil(shared)
                        val original = assertNotNull(withTimeout(5_000) { first.await() }.images.bitmaps["OPS/picture.png"])
                        assertSame(original, shared.await().images.bitmaps["OPS/picture.png"])
                        assertEquals(1, f.reads.get())
                        assertEquals(0L, f.resources.encodedImageBytes)
                        val chapter = bodyBook.loadChapter(0)
                        val body = f.resources.prepareForDisplayBoxes(chapter, prepareChapterStyles(chapter), IntSize(200, 250),
                            f.owner(), probeArchive = { bodyBook.probeImageResource(it) },
                            readArchive = { bodyBook.readResource(it, f.resources.archiveImageByteLimit) })
                        try {
                            assertEquals(picture.size.toLong(), f.resources.encodedImageBytes)
                            val cached = f.prepare()
                            assertSame(original, cached.images.bitmaps["OPS/picture.png"], "预算满时也必须复用有效完成态")
                            assertEquals(1, f.reads.get(), "两次共享命中都不得额外完整读取装饰")
                            assertEquals(picture.size.toLong(), f.resources.encodedImageBytes)
                        } finally { body.displayBoxes?.clear() }
                    } finally {
                        release.countDown()
                        withTimeout(5_000) { first.cancelAndJoin() }
                        shared.cancel()
                        queue.pumpUntil(shared)
                    }
                }
            }
        } finally { release.countDown() }
    }

    @Test
    fun `纯装饰首次恢复前及retiring等待取消与失败均归还预留且可重试`() {
        val picture = displayBoxPng()
        val decodes = AtomicInteger()
        val rejectDecode = AtomicBoolean(false)
        withEncodedBudget(DisplayBoxBookSpec("<p>装饰正文</p>", picture,
            bodyStyle = "background-image:url(picture.png)"), picture.size.toLong() * 2, queued = true, decode = { bytes ->
            decodes.incrementAndGet()
            if (rejectDecode.get()) null else decodeDisplayBoxOriginal(bytes)
        }) { f ->
            val queue = assertNotNull(f.queue)
            val owner = f.owner()
            val abandoned = async(start = CoroutineStart.UNDISPATCHED) { f.prepare(owner) }
            try {
                queue.awaitSize(1)
                val task = f.decodeTask()
                assertEquals(picture.size.toLong(), f.resources.encodedImageBytes, "未首恢复时已经实际预留")
                assertEquals(0, f.reads.get())
                withTimeout(5_000) { abandoned.cancelAndJoin() }
                owner.close()
                assertFalse(task.isCompleted)
                val waiterQueue = EncodedQueue()
                val waitingOwner = f.owner()
                val waiting = async(waiterQueue) { f.prepare(waitingOwner) }
                try {
                    waiterQueue.runAll()
                    assertFalse(waiting.isCompleted)
                    assertEquals(picture.size.toLong() * 2, f.resources.encodedImageBytes,
                        "有额度时等待 retiring 也必须真实持有预留")
                } finally {
                    waiting.cancel()
                    waiterQueue.pumpUntil(waiting)
                    waitingOwner.close()
                }
                assertEquals(picture.size.toLong(), f.resources.encodedImageBytes,
                    "取消等待者只归还自己的预留，旧真实任务 pin 仍占额")
                val survivorOwner = f.owner()
                val survivor = async(waiterQueue) { f.prepare(survivorOwner) }
                try {
                    waiterQueue.runAll()
                    assertEquals(picture.size.toLong() * 2, f.resources.encodedImageBytes)
                    queue.runAll() // 旧任务取消后真正完成，只留下新请求的预留。
                    assertEquals(0, f.reads.get())
                    assertEquals(0, decodes.get())
                    assertEquals(picture.size.toLong(), f.resources.encodedImageBytes)
                    waiterQueue.runAll() // 同一预留转交新 flight，不得再次 reserve。
                    assertEquals(picture.size.toLong(), f.resources.encodedImageBytes)
                    queue.runAll()
                    waiterQueue.pumpUntil(survivor)
                    assertEquals(120, survivor.await().images.bitmaps["OPS/picture.png"]?.width)
                    assertEquals(0L, f.resources.encodedImageBytes)
                } finally { survivor.cancel(); waiterQueue.pumpUntil(survivor); survivorOwner.close() }
                for (bytes in listOf(null, byteArrayOf(), picture.copyOf(picture.size + 1))) {
                    val failed = async(start = CoroutineStart.UNDISPATCHED) { f.prepare(read = { bytes }) }
                    queue.pumpUntil(failed)
                    assertTrue(failed.await().images.bitmaps.isEmpty())
                    assertEquals(0L, f.resources.encodedImageBytes)
                }
                val thrown = async(start = CoroutineStart.UNDISPATCHED) {
                    runCatching { f.prepare(read = { error("测试：纯装饰读取失败") }) }
                }
                queue.pumpUntil(thrown)
                assertEquals("测试：纯装饰读取失败", thrown.await().exceptionOrNull()?.message)
                assertEquals(0L, f.resources.encodedImageBytes)
                rejectDecode.set(true)
                val undecodable = async(start = CoroutineStart.UNDISPATCHED) { f.prepare() }
                queue.pumpUntil(undecodable)
                assertTrue(undecodable.await().images.bitmaps.isEmpty())
                assertEquals(0L, f.resources.encodedImageBytes)
                rejectDecode.set(false)
                val retry = async(start = CoroutineStart.UNDISPATCHED) { f.prepare() }
                queue.pumpUntil(retry)
                assertEquals(120, retry.await().images.bitmaps["OPS/picture.png"]?.width)
                assertEquals(0L, f.resources.encodedImageBytes)
            } finally { withTimeout(5_000) { abandoned.cancelAndJoin() } }
        }
    }
}

private fun encodedImages(vararg names: String): String = names.joinToString("") { "<img src='$it.png' width='30'/>" }

private class EncodedFixture(val book: EpubBook, val resources: ReaderImageResources, val queue: EncodedQueue?,
    val samples: AtomicInteger) {
    val reads = AtomicInteger()
    private val preparations = mutableListOf<ReaderPageImagePreparation>()
    private val owners = mutableListOf<ReaderImageOwnership.Lease>()
    fun owner() = resources.imageLease(ReaderImageOwnerKind.Preparing).also { owners += it }
    suspend fun prepare(
        owner: ReaderImageOwnership.Lease = this.owner(),
        read: suspend (String) -> ByteArray? = { book.readResource(it, resources.archiveImageByteLimit) },
        probe: suspend (String) -> EpubImageMetadata = { book.probeImageResource(it) },
    ): ReaderPageImagePreparation {
        val chapter = book.loadChapter(0)
        return resources.prepareForDisplayBoxes(chapter, prepareChapterStyles(chapter), IntSize(200, 250), owner,
            probeArchive = probe, readArchive = { reads.incrementAndGet(); read(it) }).also { preparations += it }
    }
    fun clear() {
        preparations.forEach { it.displayBoxes?.clear() }
        owners.forEach { it.close() }
    }
    fun decodeTask(): Deferred<*> = encodedResourceScope(resources).coroutineContext[Job]!!.children
        .filterIsInstance<Deferred<*>>().single()
}

private fun withEncodedBudget(
    spec: DisplayBoxBookSpec,
    limit: Long,
    queued: Boolean = false,
    decode: (ByteArray) -> ImageBitmap? = ::decodeDisplayBoxOriginal,
    sample: (ByteArray, Int) -> ImageBitmap? = ::sampleDisplayBoxBitmap,
    test: suspend CoroutineScope.(EncodedFixture) -> Unit,
) {
    val entries = displayBoxEntries(spec).toMutableMap().apply {
        for (name in listOf("first", "second", "third")) put("OPS/$name.png", spec.picture)
    }
    withEpubBook(entries) { book -> runBlocking {
        val directory = displayBoxCacheDirectory()
        val samples = AtomicInteger()
        val resources = ReaderImageResources(directory, decode, ReaderImagePolicy(maxEncodedImageBytes = limit),
            sampleImage = { bytes, width -> samples.incrementAndGet(); sample(bytes, width) })
        val queue = if (queued) EncodedQueue() else null
        if (queue != null) {
            val field = ReaderImageResources::class.java.getDeclaredField("scope").apply { isAccessible = true }
            val original = encodedResourceScope(resources)
            field.set(resources, CoroutineScope(original.coroutineContext + queue))
            assertSame(original.coroutineContext[Job], encodedResourceScope(resources).coroutineContext[Job])
        }
        val fixture = EncodedFixture(book, resources, queue, samples)
        try { test(fixture) }
        finally {
            fixture.clear()
            resources.close()
            val closing = async(start = CoroutineStart.UNDISPATCHED) { resources.awaitClosed() }
            if (queue != null) queue.pumpUntil(closing)
            withTimeout(5_000) { closing.await() }
            assertEquals(0L, resources.encodedImageBytes)
            assertEquals(0, resources.imageUsage.tasks)
            removeDisplayBoxCache(directory)
        }
    } }
}

private fun encodedResourceScope(resources: ReaderImageResources): CoroutineScope =
    ReaderImageResources::class.java.getDeclaredField("scope").apply { isAccessible = true }.get(resources) as CoroutineScope

private class EncodedSession(val reader: ReaderSession, val measurer: TextMeasurer, val job: Job, val queue: EncodedQueue) {
    suspend fun complete() = queue.pumpUntil {
        check(!reader.currentChapterFailed) { "测试章节准备失败" }
        reader.pageAt(PageTarget(0, null)) != null
    }
    fun pages(): List<ReaderPage> = List(checkNotNull(reader.currentChapterPageCount)) {
        checkNotNull(reader.pageAt(PageTarget(0, it)))
    }
}

private suspend fun CoroutineScope.withEncodedSession(f: EncodedFixture, test: suspend (EncodedSession) -> Unit) {
    val queue = EncodedQueue()
    val resolver = createFontFamilyResolver()
    val fonts = BookFonts { null }
    val job = Job(coroutineContext[Job])
    val reader = ReaderSession(f.book, { error("必须经过正式资源准备器") }, fonts, lazyOf(resolver),
        CoroutineScope(coroutineContext + job + queue), imageResources = f.resources)
    try { test(EncodedSession(reader, TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr), job, queue)) }
    finally { job.cancel(); queue.pumpUntil(job); fonts.close() }
}

/** 受控 dispatcher 用派发信号驱动真实调用者；不靠 sleep、GC 或无限轮询。 */
private class EncodedQueue : CoroutineDispatcher() {
    private val entries = ConcurrentLinkedQueue<Runnable>()
    private val signals = Channel<Unit>(Channel.UNLIMITED)
    val pendingCount: Int get() = entries.size
    fun wakeUp() { signals.trySend(Unit) }
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        entries.add(block)
        signals.trySend(Unit)
    }
    fun runAt(index: Int) {
        val entry = entries.toList()[index]
        check(entries.remove(entry))
        entry.run()
    }
    fun runAll() { while (true) (entries.poll() ?: return).run() }
    suspend fun awaitSize(size: Int) = withTimeout(5_000) {
        while (entries.size < size) signals.receive()
    }
    suspend fun pumpUntil(job: Job) = withTimeout(5_000) {
        while (!job.isCompleted) {
            runAll()
            if (!job.isCompleted) select<Unit> { job.onJoin { }; signals.onReceive { } }
        }
        runAll()
    }
    suspend fun pumpUntil(done: () -> Boolean) = withTimeout(5_000) {
        while (!done()) {
            runAll()
            if (!done()) signals.receive()
        }
        runAll()
    }
}

private fun observeEncodedSources(book: EpubBook, beforeRead: (Path) -> Unit = {}): CopyOnWriteArrayList<String> {
    val opens = CopyOnWriteArrayList<String>()
    val field = EpubBook::class.java.getDeclaredField("archive").apply { isAccessible = true }
    val archive = field.get(book) as FileSystem
    field.set(book, object : ForwardingFileSystem(archive) {
        override fun source(file: Path): Source {
            if (file.name.endsWith(".png")) beforeRead(file)
            val source = super.source(file)
            if (file.name.endsWith(".png")) opens += file.toString().trimStart('/')
            return source
        }
    })
    return opens
}

private data class EncodedPageFact(val text: String, val offsets: Pair<Int, Int>, val cfis: Pair<String?, String?>,
    val lines: List<Rect>, val images: List<ReaderImage>)

private fun encodedPageFact(page: ReaderPage) = EncodedPageFact(page.sourceText, page.firstOffset to page.endOffset,
    page.firstCfi to page.endCfi, page.lines.map { it.rect }, page.images.map { it.copy(bitmap = null) })
