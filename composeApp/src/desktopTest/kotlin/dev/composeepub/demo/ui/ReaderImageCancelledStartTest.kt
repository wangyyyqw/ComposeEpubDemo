package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.layout.cssDensity
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** IR-01：真实消费端驱动，只在测试内替换硬编码资源scope的dispatcher，保留原Job。 */
class ReaderImageCancelledStartTest {
    @Test
    fun `无人再请求时未进入主体的完成任务也清除零waiter槽`() = withQueuedImages { f ->
        val owner = f.resources.imageLease(ReaderImageOwnerKind.Preparing)
        try {
            val prepared = ownershipPreparation(f.book, f.resources, owner)
            val request = async(start = CoroutineStart.UNDISPATCHED) { ownershipBind(f.book, prepared) }
            f.queue.awaitSize(1)
            request.cancelAndJoin(); owner.close()
            f.queue.runAll()
            assertEquals(0, f.decodes.get())
            assertEquals(0, f.resources.imageUsage.tasks)
            assertEquals(0, f.slots(), "没有下一次请求时，完成清理也必须解除旧槽及load闭包")
        } finally { owner.close() }
    }

    @Test
    fun `完成回调在gate持有中不阻塞且awaitClosed等待异步清理`() = withQueuedImages { f ->
        val owner = f.resources.imageLease(ReaderImageOwnerKind.Preparing)
        try {
            val prepared = ownershipPreparation(f.book, f.resources, owner)
            val request = async(start = CoroutineStart.UNDISPATCHED) { ownershipBind(f.book, prepared) }
            f.queue.awaitSize(1)
            request.cancelAndJoin(); owner.close()
            lateinit var closing: Deferred<Unit>
            f.underGate {
                // 首resume以取消结束，完成回调发生在这个gate尚未释放时。
                f.queue.runAt(0)
                f.resources.close()
                closing = async(start = CoroutineStart.UNDISPATCHED) { f.resources.awaitClosed() }
                f.queue.runAll()
                assertFalse(closing.isCompleted, "gate内不能同步等待清理，也不能提前报告清理已完成")
            }
            f.queue.pumpUntil(closing); closing.await()
            assertEquals(0, f.slots())
            assertEquals(0, f.resources.imageUsage.tasks)
        } finally { owner.close() }
    }

    @Test
    fun `首次恢复前最后waiter取消后新同key可正常解码`() = withQueuedImages { f ->
        val old = f.resources.imageLease(ReaderImageOwnerKind.Preparing)
        val newest = f.resources.imageLease(ReaderImageOwnerKind.Preparing)
        try {
            val first = ownershipPreparation(f.book, f.resources, old)
            val abandoned = async(start = CoroutineStart.UNDISPATCHED) { ownershipBind(f.book, first) }
            f.queue.awaitSize(1)
            assertEquals(0, f.decodes.get(), "旧任务只排队，主体从未进入")
            abandoned.cancelAndJoin(); old.close()
            assertFalse(f.queue.firstJob().isCompleted)
            // 只放行旧首恢复；若完成处理另派清理，保持它排队，先让B真实取槽。
            f.queue.runAt(0)
            assertEquals(0, f.resources.imageUsage.tasks)
            val second = ownershipPreparation(f.book, f.resources, newest)
            val retry = async(start = CoroutineStart.UNDISPATCHED) { ownershipBind(f.book, second) }
            f.queue.pumpUntil(retry)
            assertFalse(retry.isCancelled, "有效同key请求继承了旧Deferred的CancellationException")
            val bitmap = assertNotNull(retry.await().flatMap { it.images }.single().bitmap)
            assertEquals(60, bitmap.width)
            assertEquals(1, f.decodes.get())
            assertEquals(0, f.slots())
        } finally { old.close(); newest.close() }
    }

    @Test
    fun `B先等待retiring再放行旧首恢复不会取消B或删除新结果`() = withQueuedImages { f ->
        val old = f.resources.imageLease(ReaderImageOwnerKind.Preparing)
        val newest = f.resources.imageLease(ReaderImageOwnerKind.Preparing)
        try {
            val first = ownershipPreparation(f.book, f.resources, old)
            val abandoned = async(start = CoroutineStart.UNDISPATCHED) { ownershipBind(f.book, first) }
            f.queue.awaitSize(1)
            abandoned.cancelAndJoin(); old.close()
            assertTrue(f.queue.firstJob().isCancelled)
            assertFalse(f.queue.firstJob().isCompleted)
            val second = ownershipPreparation(f.book, f.resources, newest)
            // gate空闲；UNDISPATCHED使B同步进入retiring.join后才把控制权还给测试。
            val retry = async(start = CoroutineStart.UNDISPATCHED) { ownershipBind(f.book, second) }
            assertFalse(retry.isCompleted)
            assertEquals(1, f.queue.size)
            assertEquals(0, f.decodes.get())
            f.queue.pumpUntil(retry)
            assertFalse(retry.isCancelled, "retiring.join结束后B再次取到了旧取消槽")
            val bitmap = assertNotNull(retry.await().flatMap { it.images }.single().bitmap)
            val third = ownershipPreparation(f.book, f.resources, newest)
            assertSame(bitmap, ownershipBind(f.book, third).flatMap { it.images }.single().bitmap)
            assertEquals(1, f.decodes.get(), "旧完成清理不能删除新完成态")
            assertEquals(0, f.slots())
        } finally { old.close(); newest.close() }
    }

    @Test
    fun `Session同宽改高取消未首恢复图片后新章最终complete`() = withQueuedImages { f ->
        val resolver = createFontFamilyResolver()
        val fonts = BookFonts { null }
        val sessionJob = Job(coroutineContext[Job])
        val published = CompletableDeferred<Unit>()
        val reader = ReaderSession(f.book, ::decodeDisplayBoxOriginal, fonts, lazyOf(resolver),
            CoroutineScope(coroutineContext + sessionJob), onPositionChanged = { published.complete(Unit) },
            imageResources = f.resources)
        val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)
        try {
            reader.setViewport(IntSize(200, 250), measurer)
            f.queue.awaitSize(1)
            val oldChapter = sessionJob.children.single()
            val oldFlight = f.queue.firstJob()
            assertEquals(0, f.decodes.get())
            assertFalse(published.isCompleted)
            val previous = sessionJob.children.toSet()
            reader.setViewport(IntSize(200, 260), measurer)
            val newChapter = sessionJob.children.first { it !in previous }
            withTimeout(5_000) { oldChapter.join() }
            assertTrue(oldFlight.isCancelled)
            assertFalse(oldFlight.isCompleted, "确实在首恢复前取消，没有提前运行decoder")
            val outcome = async(start = CoroutineStart.UNDISPATCHED) {
                select<String> {
                    newChapter.onJoin { "新章任务退出：cancelled=${newChapter.isCancelled}" }
                    published.onAwait { "已发布" }
                }
            }
            f.queue.pumpUntil(outcome)
            assertEquals("已发布", outcome.await(), "同宽新代不得继承旧取消而永久Loading")
            assertEquals(1, reader.currentChapterPageCount)
            assertEquals(60, reader.currentPage?.images?.single()?.bitmap?.width)
            assertNotNull(reader.currentCfi)
            assertEquals(1, f.decodes.get())
        } finally { sessionJob.cancelAndJoin(); fonts.close() }
    }

    @Test
    fun `准备部分成功后另一来源失败取消未首恢复同胞且新准备可重试`() {
        val spec = DisplayBoxBookSpec("<p>正文</p><div style='background-image:url(first.png)'>甲</div>" +
            "<div style='background-image:url(second.png)'>乙</div><div style='background-image:url(third.png)'>丙</div>")
        withQueuedImages(spec) { f ->
            val old = f.resources.imageLease(ReaderImageOwnerKind.Preparing)
            val newest = f.resources.imageLease(ReaderImageOwnerKind.Preparing)
            try {
                val chapter = f.book.loadChapter(0)
                val styled = prepareChapterStyles(chapter)
                val preparation = async(start = CoroutineStart.UNDISPATCHED) {
                    runCatching {
                        f.resources.prepareForDisplayBoxes(chapter, styled, IntSize(200, 250), old,
                            probeArchive = { f.book.probeImageResource(it) }, readArchive = { path ->
                                if (path.endsWith("third.png")) error("测试：第三来源读取失败")
                                f.book.readResource(path)
                            })
                    }
                }
                f.queue.awaitSize(3)
                val notEntered = f.queue.jobAt(1)
                f.queue.runAt(0) // first.png真实成功；second.png仍在首次恢复前。
                assertEquals(1, f.decodes.get())
                assertEquals(1, f.resources.imageUsage.bitmapCount)
                f.queue.runAt(1) // third.png真实读取失败，取消准备中的second.png。
                withTimeout(5_000) { preparation.join() }
                assertEquals("测试：第三来源读取失败", preparation.await().exceptionOrNull()?.message)
                assertTrue(notEntered.isCancelled)
                assertFalse(notEntered.isCompleted)
                old.close()
                f.queue.runAll()
                val retry = async(start = CoroutineStart.UNDISPATCHED) {
                    f.resources.prepareForDisplayBoxes(chapter, styled, IntSize(200, 250), newest,
                        probeArchive = { f.book.probeImageResource(it) }, readArchive = { f.book.readResource(it) })
                }
                f.queue.pumpUntil(retry)
                assertFalse(retry.isCancelled, "部分失败留下的取消同胞槽毒化了新准备")
                assertEquals(3, retry.await().images.bitmaps.size)
                assertEquals(0, f.slots())
            } finally { old.close(); newest.close() }
        }
    }
}

private class ImageStartQueue : CoroutineDispatcher() {
    private data class Entry(val job: Job, val block: Runnable)
    private val entries = ConcurrentLinkedQueue<Entry>()
    private val signals = Channel<Unit>(Channel.UNLIMITED)
    val size get() = entries.size
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        entries.add(Entry(checkNotNull(context[Job]), block))
        signals.trySend(Unit)
    }
    fun firstJob(): Job = entries.first().job
    fun jobAt(index: Int): Job = entries.toList()[index].job
    fun runAt(index: Int) {
        val entry = entries.toList()[index]
        check(entries.remove(entry))
        entry.block.run()
    }
    fun runAll() {
        while (true) (entries.poll() ?: return).block.run()
    }
    suspend fun awaitSize(count: Int) = withTimeout(5_000) {
        while (size < count) signals.receive()
    }
    suspend fun pumpUntil(job: Job) = withTimeout(5_000) {
        while (!job.isCompleted) {
            runAll()
            if (!job.isCompleted) select<Unit> { job.onJoin { }; signals.onReceive { } }
        }
        runAll()
    }
}

private class QueuedImages(val book: EpubBook, val resources: ReaderImageResources,
    val queue: ImageStartQueue, val decodes: AtomicInteger) {
    suspend fun underGate(body: () -> Unit) {
        val gate = ReaderImageResources::class.java.getDeclaredField("gate").apply { isAccessible = true }.get(resources) as Mutex
        gate.withLock { body() }
    }
    /** 只观察真实消费者留下的槽，不构造/修改flight或调用生产私有方法。 */
    suspend fun slots(): Int {
        val gate = ReaderImageResources::class.java.getDeclaredField("gate").apply { isAccessible = true }.get(resources) as Mutex
        return gate.withLock {
            val flights = ReaderImageResources::class.java.getDeclaredField("flights").apply { isAccessible = true }.get(resources) as Map<*, *>
            flights.size
        }
    }
}

private fun withQueuedImages(
    spec: DisplayBoxBookSpec = ownershipSpec(),
    test: suspend CoroutineScope.(QueuedImages) -> Unit,
) {
    val entries = displayBoxEntries(spec).toMutableMap().apply {
        for (name in listOf("first.png", "second.png", "third.png")) put("OPS/$name", spec.picture)
    }
    dev.composeepub.demo.epub.withEpubBook(entries) { book ->
        kotlinx.coroutines.runBlocking {
            val directory = displayBoxCacheDirectory()
            val decodes = AtomicInteger()
            val resources = ReaderImageResources(directory, { decodes.incrementAndGet(); decodeDisplayBoxOriginal(it) },
                sampleImage = { b, w -> decodes.incrementAndGet(); sampleDisplayBoxBitmap(b, w) })
            val queue = ImageStartQueue()
            val field = ReaderImageResources::class.java.getDeclaredField("scope").apply { isAccessible = true }
            val original = field.get(resources) as CoroutineScope
            field.set(resources, CoroutineScope(original.coroutineContext + queue))
            assertSame(original.coroutineContext[Job], (field.get(resources) as CoroutineScope).coroutineContext[Job])
            val fixture = QueuedImages(book, resources, queue, decodes)
            try { test(fixture) }
            finally {
                resources.close()
                val closing = async(start = CoroutineStart.UNDISPATCHED) { resources.awaitClosed() }
                queue.pumpUntil(closing); closing.await()
                assertEquals(0, fixture.slots())
                assertEquals(0, resources.imageUsage.tasks)
                assertTrue(resources.imageUsage.owners.isEmpty())
                removeDisplayBoxCache(directory)
            }
        }
    }
}
