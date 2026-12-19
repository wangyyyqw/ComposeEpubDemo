package dev.composeepub.demo.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubImageMetadata
import dev.composeepub.demo.epub.EpubLinkKind
import dev.composeepub.demo.epub.EPUB_IMAGE_HEADER_BYTES
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okio.Buffer
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.ForwardingSource
import okio.IOException
import okio.Path
import okio.Source
import org.jetbrains.skia.Surface

/** 真包、真实分页命中和Controller；common假计划不作为Android codec证据。 */
class ReaderFootnoteImageBudgetTest {
    @Test
    fun `原字节零额及自然图精确像素边界保持路径文字和正文CFI`() {
        val picture = paddedFootnotePng(EPUB_IMAGE_HEADER_BYTES + 1024)
        val policies = listOf(
            ReaderImagePolicy(maxEncodedImageBytes = 0),
            ReaderImagePolicy(maxEstimatedPixelBytes = 38_399),
            ReaderImagePolicy(maxEstimatedPixelBytes = 38_400),
        )
        for ((index, policy) in policies.withIndex()) withFootnoteBudget(NoteBudgetSpec(
            policy = policy, pictures = mapOf("n.png" to picture),
        )) { f ->
            val popup = f.open()
            val images = f.load()
            assertEquals("注释文字", popup.resolved.footnote?.text)
            assertEquals(listOf("OPS/images/n.png"), images.map { it.path })
            if (index == 2) {
                val bitmap = assertNotNull(images.single().bitmap)
                assertEquals(IntSize(120, 80), IntSize(bitmap.width, bitmap.height))
                assertEquals(1, f.planned.get())
            } else {
                assertNull(images.single().bitmap)
                assertEquals(0, f.plans.get())
                assertEquals(listOf(EPUB_IMAGE_HEADER_BYTES.toLong()), f.reads.byteCounts("n.png"))
            }
            assertEquals(0, f.legacy.get())
            f.assertBodyUnchanged()
        }
    }

    @Test
    fun `正文原字节持有与脚注共用额度且归还后新请求成功`() {
        val picture = paddedFootnotePng(EPUB_IMAGE_HEADER_BYTES + 1024)
        withFootnoteBudget(NoteBudgetSpec(policy = ReaderImagePolicy(maxEncodedImageBytes = picture.size.toLong()),
            pictures = mapOf("n.png" to picture))) { f ->
            f.prepareBody("encoded")
            assertEquals(picture.size.toLong(), f.resources.encodedImageBytes)
            f.open(); assertNull(f.load().single().bitmap)
            assertEquals(1, f.reads.byteCounts("n.png").count { it > EPUB_IMAGE_HEADER_BYTES })
            assertEquals(0, f.plans.get())
            f.clearBody()
            f.open(); assertNotNull(f.load().single().bitmap)
            awaitFootnoteTasks(f.resources)
            assertEquals(2, f.reads.byteCounts("n.png").count { it > EPUB_IMAGE_HEADER_BYTES })
            assertEquals(0L, f.resources.encodedImageBytes)
            assertEquals(1, f.planned.get())
        }
    }

    @Test
    fun `脚注二十MiB单件边界不误用正文小cap且旧无owner接口不变`() {
        for (size in listOf(FOOTNOTE_SINGLE_LIMIT, FOOTNOTE_SINGLE_LIMIT + 1)) {
            val picture = paddedFootnotePng(size)
            withFootnoteBudget(NoteBudgetSpec(policy = ReaderImagePolicy(maxImageBytes = 512 * 1024),
                pictures = mapOf("n.png" to picture))) { f ->
                val popup = f.open()
                val owned = f.load().single()
                assertEquals(size == FOOTNOTE_SINGLE_LIMIT, owned.bitmap != null)
                assertEquals(if (size == FOOTNOTE_SINGLE_LIMIT) 1 else 0, f.planned.get())
                val beforeLegacy = f.reads.byteCounts("n.png")
                val legacy = f.reader.loadFootnoteImages(assertNotNull(popup.resolved.footnote), popup.page,
                    popup.chapterIndex, popup.navigationVersion).single()
                assertEquals(size == FOOTNOTE_SINGLE_LIMIT, legacy.bitmap != null)
                if (size == FOOTNOTE_SINGLE_LIMIT) {
                    assertEquals(120, assertNotNull(owned.bitmap).width)
                    assertEquals(beforeLegacy + size.toLong(), f.reads.byteCounts("n.png"))
                    assertEquals(1, f.legacy.get())
                } else {
                    assertEquals(beforeLegacy, f.reads.byteCounts("n.png"))
                    assertEquals(listOf(EPUB_IMAGE_HEADER_BYTES.toLong()), beforeLegacy)
                    assertEquals(0, f.legacy.get())
                }
            }
        }
    }

    @Test
    fun `Preparing及两个Presenting同分配只计一次且最后呈现释放后可重试`() {
        withFootnoteBudget(NoteBudgetSpec(policy = ReaderImagePolicy(maxEstimatedPixelBytes = 38_400))) { f ->
            f.open(); val first = assertNotNull(f.load().single().bitmap)
            val current = f.present()
            val adjacent = f.present()
            assertEquals(1, f.resources.imageUsage.bitmapCount)
            assertEquals(38_400L, f.resources.imageUsage.estimatedBitmapBytes)
            f.controller.dismiss()
            f.open("p1"); assertNull(f.load().single().bitmap)
            current.onForgotten()
            f.open("p1"); assertNull(f.load().single().bitmap)
            adjacent.onAbandoned()
            f.open("p1"); val retried = assertNotNull(f.load().single().bitmap)
            assertNotSame(first, retried)
            assertEquals(2, f.planned.get())
            f.controller.onAbandoned()
            awaitFootnoteTasks(f.resources)
            assertEquals(0, f.resources.imageUsage.bitmapCount)
            f.assertBodyUnchanged()
        }
    }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun `正式Dialog真实组合重组替换及移除或dispose自动归还呈现集合`() {
        for (remove in listOf(true, false)) withFootnoteBudget(NoteBudgetSpec(
            policy = ReaderImagePolicy(maxEstimatedPixelBytes = 115_200),
            pictures = listOf("n.png", "m.png", "k.png").associateWith { displayBoxPng() },
            noteHtml = "<p>注释文字<img src='../images/n.png'/><img src='../images/m.png'/></p>",
        )) { f ->
            // 下一章预排也占用 Preparing。先等它交付末页并释放租约，再单独核对弹窗。
            withTimeout(5_000) {
                while (f.reader.pageAt(PageTarget(1, null)) == null ||
                    (f.resources.imageUsage.owners[ReaderImageOwnerKind.Preparing] ?: 0) != 0) delay(1)
            }
            f.open(); val initial = f.load()
            awaitFootnoteTasks(f.resources)
            assertEquals(2, initial.size)
            assertNotSame(assertNotNull(initial[0].bitmap), assertNotNull(initial[1].bitmap))
            val popup = assertNotNull(f.controller.popup)
            var footnote by mutableStateOf(assertNotNull(popup.resolved.footnote))
            var images by mutableStateOf(assertNotNull(popup.images))
            var visible by mutableStateOf(true)
            var revision by mutableIntStateOf(0)
            var appliedRevision = -1
            val scene = CanvasLayersComposeScene(size = IntSize(640, 800), density = cssDensity,
                coroutineContext = coroutineContext)
            var sceneClosed = false
            try {
                Surface.makeRasterN32Premul(640, 800).use { surface ->
                    // 只驱动离屏帧，不取截图；Dialog及其remember均为正式生产实现。
                    suspend fun renderRevision() = withTimeout(5_000) {
                        do {
                            scene.render(surface.canvas.asComposeCanvas(), System.nanoTime())
                            yield()
                        } while (appliedRevision != revision || scene.hasInvalidations())
                    }
                    scene.setContent {
                        val currentRevision = revision
                        MaterialTheme {
                            if (visible) ReaderFootnoteDialog(
                                footnote.copy(text = "${footnote.text} $currentRevision"), images,
                                onClose = { f.controller.dismiss() },
                            )
                        }
                        SideEffect { appliedRevision = currentRevision }
                    }
                    renderRevision()
                    assertEquals(1, f.resources.imageUsage.owners[ReaderImageOwnerKind.Preparing])
                    assertEquals(1, f.resources.imageUsage.owners[ReaderImageOwnerKind.Presenting])
                    assertEquals(2, f.resources.imageUsage.bitmapCount)
                    assertEquals(76_800L, f.resources.imageUsage.estimatedBitmapBytes)
                    repeat(3) {
                        // 改文字强制正式Dialog重组，images身份不变，不能再创建呈现租约。
                        revision++; renderRevision()
                        assertEquals(1, f.resources.imageUsage.owners[ReaderImageOwnerKind.Presenting])
                        assertEquals(2, f.resources.imageUsage.bitmapCount)
                        assertEquals(76_800L, f.resources.imageUsage.estimatedBitmapBytes)
                    }
                    f.controller.dismiss()
                    assertEquals(0, f.resources.imageUsage.owners[ReaderImageOwnerKind.Preparing] ?: 0)
                    assertEquals(1, f.resources.imageUsage.owners[ReaderImageOwnerKind.Presenting])
                    assertEquals(2, f.resources.imageUsage.bitmapCount)
                    assertEquals(76_800L, f.resources.imageUsage.estimatedBitmapBytes)

                    f.open("p2"); assertNotNull(f.load().single().bitmap)
                    awaitFootnoteTasks(f.resources)
                    assertEquals(3, f.resources.imageUsage.bitmapCount)
                    assertEquals(115_200L, f.resources.imageUsage.estimatedBitmapBytes)
                    val replacement = assertNotNull(f.controller.popup)
                    footnote = assertNotNull(replacement.resolved.footnote)
                    images = assertNotNull(replacement.images)
                    revision++; renderRevision()
                    assertEquals(1, f.resources.imageUsage.owners[ReaderImageOwnerKind.Presenting])
                    assertEquals(1, f.resources.imageUsage.bitmapCount)
                    assertEquals(38_400L, f.resources.imageUsage.estimatedBitmapBytes)
                    f.controller.dismiss()
                    assertEquals(0, f.resources.imageUsage.owners[ReaderImageOwnerKind.Preparing] ?: 0)
                    assertEquals(1, f.resources.imageUsage.owners[ReaderImageOwnerKind.Presenting])
                    assertEquals(1, f.resources.imageUsage.bitmapCount)
                    assertEquals(38_400L, f.resources.imageUsage.estimatedBitmapBytes)
                    if (remove) {
                        visible = false; revision++; renderRevision()
                    } else {
                        scene.close(); sceneClosed = true
                    }
                    assertEquals(0, f.resources.imageUsage.owners[ReaderImageOwnerKind.Presenting] ?: 0)
                    assertEquals(0, f.resources.imageUsage.bitmapCount)
                    assertEquals(0L, f.resources.imageUsage.estimatedBitmapBytes)
                    assertEquals(0L, f.resources.encodedImageBytes)
                    assertEquals(3, f.planned.get())
                    f.assertBodyUnchanged()
                }
            } finally { if (!sceneClosed) scene.close() }
        }
    }

    @Test
    fun `正文同源原图与脚注用途隔离而像素总账共同拒绝或收费`() {
        for (limit in listOf(38_400L, 76_800L)) withFootnoteBudget(NoteBudgetSpec(
            policy = ReaderImagePolicy(maxEstimatedPixelBytes = limit),
        )) { f ->
            val body = assertNotNull(f.prepareBody("body").images.bitmaps["OPS/images/n.png"])
            f.open(); val note = f.load().single().bitmap
            if (limit == 38_400L) {
                assertNull(note)
                assertEquals(1, f.planned.get())
            } else {
                val bitmap = assertNotNull(note)
                assertNotSame(body, bitmap)
                assertEquals(IntSize(120, 80), IntSize(bitmap.width, bitmap.height))
                assertEquals(2, f.resources.imageUsage.bitmapCount)
                assertEquals(76_800L, f.resources.imageUsage.estimatedBitmapBytes)
                assertEquals(2, f.planned.get())
            }
        }
    }

    @Test
    fun `同脚注存活与完成共享只解码一次且取消单waiter不取消存活者`() {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val picture = paddedFootnotePng(EPUB_IMAGE_HEADER_BYTES + 1024)
        try {
            withFootnoteBudget(NoteBudgetSpec(pictures = mapOf("n.png" to picture), planner = { bytes, width ->
                fakeFootnoteBudgetPlan(bytes, width)?.let { plan -> plan.copy(decoder = { encoded ->
                    entered.complete(Unit); check(release.await(5, TimeUnit.SECONDS)); plan.decode(encoded)
                }) }
            })) { f ->
                f.open()
                val first = async(start = CoroutineStart.UNDISPATCHED) { f.load() }
                val other = f.newController()
                var sharing: Job? = null
                try {
                    withTimeout(5_000) { entered.await() }
                    f.open(controller = other)
                    val second = async(start = CoroutineStart.UNDISPATCHED) { f.load(other) }
                    sharing = second
                    f.awaitWaiters(2)
                    first.cancelFootnoteRequest(); f.controller.dismiss()
                    assertFalse(second.isCompleted)
                    release.countDown()
                    val bitmap = assertNotNull(withTimeout(5_000) { second.await() }.single().bitmap)
                    val completed = f.newController()
                    f.open(controller = completed)
                    assertSame(bitmap, f.load(completed).single().bitmap)
                    assertEquals(1, f.planned.get())
                    assertEquals(1, f.reads.byteCounts("n.png").count { it > EPUB_IMAGE_HEADER_BYTES })
                    assertEquals(1, f.resources.imageUsage.bitmapCount)
                } finally { release.countDown(); first.cancelFootnoteRequest(); sharing?.cancelFootnoteRequest() }
            }
        } finally { release.countDown() }
    }

    @Test
    fun `脚注共享完整读取失败向所有waiter发布Unreadable且取消一方仍保留任务`() {
        withFootnoteBudget(NoteBudgetSpec()) { f ->
            val owner = f.resources.imageLease(ReaderImageOwnerKind.Preparing)
            val entered = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            val reads = AtomicInteger()
            val metadata = EpubImageMetadata(
                sourceKey = "OPS/images/n.png", entryExists = true,
                headerReadable = false, intrinsicSize = null, uncompressedBytes = 3,
            )
            try {
                suspend fun read(): ReaderImageResult = f.resources.footnoteCandidateImage(
                    "OPS/images/n.png", owner, metadata, f.resources.archiveImageByteLimit.toInt(),
                ) {
                    reads.incrementAndGet(); entered.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS))
                    throw IOException("测试：完整读取失败")
                }
                val first = async(start = CoroutineStart.UNDISPATCHED) { read() }
                withTimeout(5_000) { entered.await() }
                val second = async(start = CoroutineStart.UNDISPATCHED) { read() }
                f.awaitWaiters(2)
                first.cancelFootnoteRequest()
                assertFalse(second.isCompleted)
                release.countDown()
                assertIs<ReaderImageResult.Unreadable>(withTimeout(5_000) { second.await() })
                assertEquals(1, reads.get())
                awaitFootnoteTasks(f.resources)
            } finally {
                release.countDown(); owner.close()
            }
        }
    }

    @Test
    fun `脚注取得字节后解码失败共享Settled空图且不继续读取`() {
        withFootnoteBudget(NoteBudgetSpec()) { f ->
            val owner = f.resources.imageLease(ReaderImageOwnerKind.Preparing)
            val entered = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            val reads = AtomicInteger()
            val metadata = EpubImageMetadata(
                sourceKey = "OPS/images/n.png", entryExists = true,
                headerReadable = false, intrinsicSize = null, uncompressedBytes = 3,
            )
            try {
                suspend fun read(): ReaderImageResult = f.resources.footnoteCandidateImage(
                    "OPS/images/n.png", owner, metadata, f.resources.archiveImageByteLimit.toInt(),
                ) {
                    reads.incrementAndGet(); entered.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS))
                    ReaderImageReadResult.Bytes(byteArrayOf(1, 2, 3))
                }
                val first = async(start = CoroutineStart.UNDISPATCHED) { read() }
                withTimeout(5_000) { entered.await() }
                val second = async(start = CoroutineStart.UNDISPATCHED) { read() }
                f.awaitWaiters(2)
                release.countDown()
                val firstResult = withTimeout(5_000) { first.await() }
                val secondResult = withTimeout(5_000) { second.await() }
                assertIs<ReaderImageResult.Settled>(firstResult)
                assertIs<ReaderImageResult.Settled>(secondResult)
                assertSame(firstResult, secondResult)
                assertNull(firstResult.bitmap)
                assertNull(secondResult.bitmap)
                assertEquals(1, reads.get())
                awaitFootnoteTasks(f.resources)
            } finally {
                release.countDown(); owner.close()
            }
        }
    }

    @Test
    fun `未首恢复先占额且取消在真实完成后才允许新请求`() {
        withFootnoteBudget(NoteBudgetSpec(policy = ReaderImagePolicy(maxEstimatedPixelBytes = 38_400), queued = true)) { f ->
            val queue = assertNotNull(f.queue)
            f.open()
            val abandoned = async(start = CoroutineStart.UNDISPATCHED) { f.load() }
            try {
                queue.awaitSize(1)
                val task = queue.firstJob()
                val other = f.newController()
                f.open("p1", other)
                assertNull(withTimeout(5_000) { f.load(other) }.single().bitmap)
                assertEquals(1, queue.size)
                abandoned.cancelFootnoteRequest(); f.controller.dismiss()
                assertFalse(task.isCompleted)
                assertTrue(f.resources.encodedImageBytes > 0)
                f.open(controller = other)
                assertNull(withTimeout(5_000) { f.load(other) }.single().bitmap)
                queue.runAll()
                assertEquals(0, f.planned.get())
                assertEquals(0L, f.resources.encodedImageBytes)
                f.open("p1", other)
                val retry = async(start = CoroutineStart.UNDISPATCHED) { f.load(other) }
                queue.pumpUntil(retry)
                assertNotNull(retry.await().single().bitmap)
            } finally { abandoned.cancelFootnoteRequest(); f.controller.dismiss(); queue.runAll() }
        }
    }

    @Test
    fun `同步目标在gate交接前已持有且及时取消不会遗失清理`() {
        for (cancel in listOf(false, true)) withFootnoteBudget(NoteBudgetSpec(queued = true)) { f ->
            val queue = assertNotNull(f.queue)
            f.open()
            val request = async(start = CoroutineStart.UNDISPATCHED) { f.load() }
            try {
                queue.awaitSize(1)
                f.underGate {
                    queue.runAt(0)
                    assertFalse(request.isCompleted)
                    assertEquals(0, f.resources.imageUsage.variants)
                    assertEquals(1, f.resources.imageUsage.bitmapCount)
                    assertEquals(38_400L, f.resources.imageUsage.estimatedBitmapBytes)
                }
                if (cancel) {
                    request.cancel(); f.controller.dismiss(); queue.pumpUntil(request)
                    assertEquals(0, f.resources.imageUsage.bitmapCount)
                    assertEquals(0L, f.resources.encodedImageBytes)
                } else {
                    queue.pumpUntil(request)
                    assertEquals(120, assertNotNull(request.await().single().bitmap).width)
                }
            } finally { request.cancel(); queue.pumpUntil(request) }
        }
    }

    @Test
    fun `四图耗尽像素预算时第五图与受控retiring仍先缺图`() {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val running = AtomicInteger()
        val pictures = (0..4).associate { "image$it.png" to displayBoxPng() }
        try {
            withFootnoteBudget(NoteBudgetSpec(policy = ReaderImagePolicy(maxEstimatedPixelBytes = 153_600),
                pictures = pictures, planner = { bytes, width ->
                    fakeFootnoteBudgetPlan(bytes, width)?.let { plan -> plan.copy(decoder = { encoded ->
                        if (running.incrementAndGet() == 4) entered.complete(Unit)
                        check(release.await(5, TimeUnit.SECONDS)); plan.decode(encoded)
                    }) }
                })) { f ->
                val controllers = (0..3).map { f.newController() }
                val requests = mutableListOf<Deferred<List<ReaderFootnoteImage>>>()
                try {
                    for ((index, controller) in controllers.withIndex()) {
                        f.open("p$index", controller)
                        requests.add(async(start = CoroutineStart.UNDISPATCHED) { f.load(controller) })
                    }
                    withTimeout(5_000) { entered.await() }
                    val fifth = f.newController()
                    f.open("p4", fifth)
                    assertNull(withTimeout(5_000) { f.load(fifth) }.single().bitmap)
                    requests[0].cancelFootnoteRequest(); controllers[0].dismiss()
                    f.open("p0", fifth)
                    assertNull(withTimeout(5_000) { f.load(fifth) }.single().bitmap)
                    assertEquals(4, f.planned.get())
                    release.countDown()
                    for (request in requests.drop(1)) withTimeout(5_000) { request.await() }
                } finally { release.countDown(); requests.forEach { it.cancelFootnoteRequest() } }
            }
        } finally { release.countDown() }
    }

    @Test
    fun `五图均已准入占额而第五decoder等待四许可中一个真实完成`() {
        val entered = Channel<Int>(Channel.UNLIMITED)
        val releases = List(5) { CountDownLatch(1) }
        val running = AtomicInteger()
        val picture = displayBoxPng()
        val pictures = (0..4).associate { "image$it.png" to picture }
        try {
            withFootnoteBudget(NoteBudgetSpec(queued = true, pictures = pictures,
                policy = ReaderImagePolicy(maxEncodedImageBytes = picture.size.toLong() * 5,
                    maxEstimatedPixelBytes = 38_400L * 5),
                planner = { bytes, width -> fakeFootnoteBudgetPlan(bytes, width)?.let { plan ->
                    plan.copy(decoder = { encoded ->
                        val index = running.getAndIncrement()
                        check(entered.trySend(index).isSuccess)
                        check(releases[index].await(5, TimeUnit.SECONDS))
                        plan.decode(encoded)
                    })
                } })) { f ->
                val queue = assertNotNull(f.queue)
                val controllers = (0..4).map { f.newController() }
                val requests = mutableListOf<Deferred<List<ReaderFootnoteImage>>>()
                val drivers = mutableListOf<Deferred<Unit>>()
                try {
                    for (index in 0..3) {
                        f.open("p$index", controllers[index])
                        requests.add(async(start = CoroutineStart.UNDISPATCHED) { f.load(controllers[index]) })
                        queue.awaitSize(1)
                        drivers.add(async(Dispatchers.IO) { queue.runAt(0) })
                        assertEquals(index, withTimeout(5_000) { entered.receive() })
                    }
                    f.open("p4", controllers[4])
                    requests.add(async(start = CoroutineStart.UNDISPATCHED) { f.load(controllers[4]) })
                    queue.awaitSize(1)
                    assertEquals(5, f.resources.imageUsage.tasks)
                    assertEquals(picture.size.toLong() * 5, f.resources.encodedImageBytes)
                    assertEquals(0, f.resources.imageUsage.bitmapCount)
                    // 实际运行第五Task的首恢复；四许可下必须在withPermit挂起，而非仅尚未调度。
                    queue.runAt(0)
                    assertEquals(4, running.get())
                    assertEquals(4, f.planned.get())
                    assertTrue(entered.tryReceive().isFailure)
                    assertFalse(requests[4].isCompleted)
                    assertEquals(5, f.resources.imageUsage.tasks)
                    assertEquals(picture.size.toLong() * 5, f.resources.encodedImageBytes)
                    assertTrue(releases.all { it.count == 1L })

                    releases[0].countDown()
                    withTimeout(5_000) { drivers[0].await() }
                    val first = assertNotNull(withTimeout(5_000) { requests[0].await() }.single().bitmap)
                    assertEquals(IntSize(120, 80), IntSize(first.width, first.height))
                    assertEquals(4, f.resources.imageUsage.tasks)
                    assertEquals(picture.size.toLong() * 4, f.resources.encodedImageBytes)
                    assertEquals(4, running.get())
                    queue.awaitSize(1)
                    drivers.add(async(Dispatchers.IO) { queue.runAll() })
                    assertEquals(4, withTimeout(5_000) { entered.receive() })
                    assertEquals(5, f.planned.get())
                    assertEquals(4, f.resources.imageUsage.tasks)
                    assertTrue(releases.drop(1).all { it.count == 1L })
                    releases.forEach { it.countDown() }
                    for (driver in drivers) withTimeout(5_000) { driver.await() }
                    for (request in requests) {
                        queue.pumpUntil(request)
                        val bitmap = assertNotNull(request.await().single().bitmap)
                        assertEquals(IntSize(120, 80), IntSize(bitmap.width, bitmap.height))
                    }
                    queue.runAll()
                    assertEquals(0, f.resources.imageUsage.tasks)
                    assertEquals(0L, f.resources.encodedImageBytes)
                    assertEquals(5, f.resources.imageUsage.bitmapCount)
                    assertEquals(192_000L, f.resources.imageUsage.estimatedBitmapBytes)
                    f.assertBodyUnchanged()
                } finally {
                    releases.forEach { it.countDown() }
                    withContext(NonCancellable) {
                        for (driver in drivers) withTimeout(5_000) { driver.join() }
                        requests.forEach { it.cancelFootnoteRequest() }
                        queue.runAll()
                    }
                }
            }
        } finally { releases.forEach { it.countDown() }; entered.close() }
    }

    @Test
    fun `阻塞decoder取消及dismiss遗忘废弃都不提前归还执行中额度`() {
        for (mode in listOf("dismiss", "forgotten", "abandoned")) {
            val entered = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            val first = AtomicBoolean(true)
            try {
                withFootnoteBudget(NoteBudgetSpec(policy = ReaderImagePolicy(maxEstimatedPixelBytes = 38_400),
                    planner = { bytes, width -> fakeFootnoteBudgetPlan(bytes, width)?.let { plan ->
                        plan.copy(decoder = { encoded ->
                            if (first.compareAndSet(true, false)) {
                                entered.complete(Unit); check(release.await(5, TimeUnit.SECONDS))
                            }
                            plan.decode(encoded)
                        })
                    } })) { f ->
                    f.open()
                    val request = async(start = CoroutineStart.UNDISPATCHED) { f.load() }
                    try {
                        withTimeout(5_000) { entered.await() }
                        request.cancelFootnoteRequest()
                        when (mode) {
                            "forgotten" -> f.controller.onForgotten()
                            "abandoned" -> f.controller.onAbandoned()
                            else -> f.controller.dismiss()
                        }
                        assertEquals(1, f.resources.imageUsage.tasks)
                        assertTrue(f.resources.encodedImageBytes > 0)
                        val fresh = f.newController()
                        f.open(controller = fresh)
                        assertNull(withTimeout(5_000) { f.load(fresh) }.single().bitmap)
                        f.open("p1", fresh)
                        assertNull(withTimeout(5_000) { f.load(fresh) }.single().bitmap)
                        assertEquals(1L, release.count)
                        f.assertBodyUnchanged()
                        release.countDown(); awaitFootnoteTasks(f.resources)
                        f.open(controller = fresh)
                        assertNotNull(f.load(fresh).single().bitmap)
                        assertEquals(2, f.planned.get())
                    } finally { release.countDown(); request.cancelFootnoteRequest() }
                }
            } finally { release.countDown() }
        }
    }

    @Test
    fun `重排及导航代次失效时迟到图不发布且准备owner清理`() {
        for (mode in listOf("viewport", "cfi", "chapter")) {
            val entered = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            try {
                withFootnoteBudget(NoteBudgetSpec(planner = { bytes, width ->
                    fakeFootnoteBudgetPlan(bytes, width)?.let { plan -> plan.copy(decoder = { encoded ->
                        entered.complete(Unit); check(release.await(5, TimeUnit.SECONDS)); plan.decode(encoded)
                    }) }
                })) { f ->
                    f.open()
                    val request = async(start = CoroutineStart.UNDISPATCHED) { f.load() }
                    try {
                        withTimeout(5_000) { entered.await() }
                        when (mode) {
                            "viewport" -> f.reader.setViewport(IntSize(360, 510), f.measurer)
                            "cfi" -> f.reader.restoreCfi(assertNotNull(f.reader.currentCfi))
                            else -> f.reader.jumpToChapter(1)
                        }
                        withTimeout(5_000) { while (f.controller.visiblePopup(true) != null) delay(1) }
                        release.countDown()
                        withTimeout(5_000) { request.join() }
                        assertTrue(request.isCancelled)
                        assertNull(f.controller.popup?.images)
                        awaitFootnoteTasks(f.resources)
                        assertEquals(0, f.resources.imageUsage.bitmapCount)
                    } finally { release.countDown(); request.cancelFootnoteRequest() }
                }
            } finally { release.countDown() }
        }
    }

    @Test
    fun `关书非阻塞而awaitClosed等待脚注同步decoder真实完成`() {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        try {
            withFootnoteBudget(NoteBudgetSpec(planner = { bytes, width ->
                fakeFootnoteBudgetPlan(bytes, width)?.let { plan -> plan.copy(decoder = { encoded ->
                    entered.complete(Unit); check(release.await(5, TimeUnit.SECONDS)); plan.decode(encoded)
                }) }
            })) { f ->
                f.open()
                val request = async(start = CoroutineStart.UNDISPATCHED) { f.load() }
                try {
                    withTimeout(5_000) { entered.await() }
                    request.cancelFootnoteRequest(); f.controller.onForgotten(); f.resources.close()
                    val closing = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { f.resources.awaitClosed() } }
                    assertFalse(closing.isCompleted)
                    assertEquals(1, f.resources.imageUsage.tasks)
                    assertTrue(f.resources.encodedImageBytes > 0)
                    release.countDown()
                    withTimeout(5_000) { closing.await() }
                    assertEquals(0, f.resources.imageUsage.tasks)
                    assertEquals(0L, f.resources.encodedImageBytes)
                } finally { release.countDown(); request.cancelFootnoteRequest() }
            }
        } finally { release.countDown() }
    }

    @Test
    fun `计划或解码失败不fallback而CancellationException传播且新请求可重试`() {
        for (failure in listOf("null-plan", "source", "output", "peak", "zero", "plan-error", "null-pixels", "decode-error", "bad-pixels", "cancel")) {
            val first = AtomicBoolean(true)
            withFootnoteBudget(NoteBudgetSpec(planner = { bytes, width ->
                val plan = fakeFootnoteBudgetPlan(bytes, width)
                if (!first.compareAndSet(true, false) || plan == null) plan else when (failure) {
                    "null-plan" -> null
                    "source" -> plan.copy(sourceSize = IntSize(121, 80))
                    "output" -> plan.copy(outputSize = IntSize(119, 80))
                    "peak" -> plan.copy(peakEstimatedPixelBytes = 38_401)
                    "zero" -> plan.copy(peakEstimatedPixelBytes = 0)
                    "plan-error" -> error("测试：计划异常")
                    "null-pixels" -> plan.copy(decoder = { null })
                    "decode-error" -> plan.copy(decoder = { error("测试：解码异常") })
                    "bad-pixels" -> plan.copy(decoder = { ImageBitmap(121, 80) })
                    else -> plan.copy(decoder = { throw CancellationException("测试：解码取消") })
                }
            })) { f ->
                f.open()
                val outcome = runCatching { f.load() }
                if (failure == "cancel") assertIs<CancellationException>(outcome.exceptionOrNull())
                else assertNull(outcome.getOrThrow().single().bitmap, failure)
                assertEquals(0, f.legacy.get(), failure)
                awaitFootnoteTasks(f.resources)
                f.open(); assertNotNull(f.load().single().bitmap, failure)
                assertEquals(0, f.legacy.get(), failure)
                f.assertBodyUnchanged()
            }
        }
    }

    @Test
    fun `部分成功再读取失败保持顺序占位及真实owner并可重试`() {
        withFootnoteBudget(NoteBudgetSpec(noteHtml = "<p>注释文字<img src='../images/n.png'/><img src='../images/m.png'/></p>")) { f ->
            f.reads.failPayloadPath = "OPS/images/m.png"
            f.open()
            val images = f.load()
            assertEquals(listOf("OPS/images/n.png", "OPS/images/m.png"), images.map { it.path })
            assertNotNull(images[0].bitmap); assertNull(images[1].bitmap)
            assertEquals(1, f.resources.imageUsage.bitmapCount)
            assertEquals(1, f.planned.get())
            f.controller.onAbandoned(); awaitFootnoteTasks(f.resources)
            assertEquals(0, f.resources.imageUsage.bitmapCount)
            assertEquals(0L, f.resources.encodedImageBytes)
            f.reads.failPayloadPath = null
            f.open(); assertTrue(f.load().all { it.bitmap != null })
            f.assertBodyUnchanged()
        }
    }

    @Test
    fun `跨目录别名顺序尾注属性图及缺图保持真实地址`() {
        withFootnoteBudget(NoteBudgetSpec(noteHtml = "<p>注释文字<img src='../images/N.PNG'/>" +
            "<img src='../images/n.png'/><img src='../images/n.png'/><img src='../images/missing.png'/></p>")) { f ->
            f.open()
            val images = f.load()
            assertEquals(listOf("OPS/images/N.PNG", "OPS/images/n.png", "OPS/images/missing.png"), images.map { it.path })
            assertSame(assertNotNull(images[0].bitmap), images[1].bitmap)
            assertNull(images[2].bitmap)
            assertEquals(1, f.planned.get())
            f.open("other")
            assertEquals(EpubLinkKind.Endnote, f.controller.popup?.resolved?.footnote?.kind)
            assertEquals("OPS/images/m.png", f.load().single().path)
            f.open("attribute")
            assertEquals("OPS/images/n.png", f.load().single().path)
            f.assertBodyUnchanged()
        }
    }

    @Test
    fun `无planner未知尺寸及旧无owner无Resources保留各自兼容边界`() {
        for (spec in listOf(
            NoteBudgetSpec(policy = ReaderImagePolicy(maxEstimatedPixelBytes = 0), planner = null),
            NoteBudgetSpec(policy = ReaderImagePolicy(maxEstimatedPixelBytes = 0),
                pictures = mapOf("n.png" to displayBoxLateHeaderJpeg())),
        )) withFootnoteBudget(spec) { f ->
            f.open(); assertEquals(120, assertNotNull(f.load().single().bitmap).width)
            assertEquals(0, f.plans.get()); assertEquals(1, f.legacy.get())
            assertEquals(1, f.resources.imageUsage.bitmapCount)
        }
        val zero = NoteBudgetSpec(policy = ReaderImagePolicy(maxEncodedImageBytes = 0, maxEstimatedPixelBytes = 0))
        withFootnoteBudget(zero) { f ->
            val popup = f.open()
            val images = f.reader.loadFootnoteImages(assertNotNull(popup.resolved.footnote), popup.page,
                popup.chapterIndex, popup.navigationVersion)
            assertNotNull(images.single().bitmap)
            assertEquals(1, f.legacy.get()); assertEquals(0, f.plans.get())
            assertEquals(0, f.resources.imageUsage.bitmapCount)
        }
        withFootnoteBudget(zero, withResources = false) { f ->
            f.open(); assertNotNull(f.load().single().bitmap)
            assertNull(f.controller.popup?.images?.presentingLease())
            assertEquals(1, f.legacy.get()); assertEquals(0, f.plans.get())
        }
        withFootnoteBudget(zero.copy(planner = null)) { f ->
            f.open(); assertNull(f.load().single().bitmap)
            assertEquals(0, f.legacy.get())
        }
    }
}

private const val FOOTNOTE_SINGLE_LIMIT = 20 * 1024 * 1024

private data class NoteBudgetSpec(
    val policy: ReaderImagePolicy = ReaderImagePolicy(),
    val pictures: Map<String, ByteArray> = mapOf("n.png" to displayBoxPng(), "m.png" to displayBoxPng()),
    val noteHtml: String = "<p>注释文字<img src='../images/n.png'/></p>",
    val planner: ((ByteArray, Int?) -> ReaderImageDecodePlan?)? = ::fakeFootnoteBudgetPlan,
    val queued: Boolean = false,
)

private data class FootnoteBudgetPlan(
    override val sourceSize: IntSize,
    override val outputSize: IntSize,
    override val peakEstimatedPixelBytes: Long,
    val decoder: (ByteArray) -> ImageBitmap? = ::decodeDisplayBoxOriginal,
) : ReaderImageDecodePlan {
    override fun decode(bytes: ByteArray): ImageBitmap? = decoder(bytes)
}

/** 只读PNG尺寸，不提前解码；实际像素在plan.decode才分配。 */
private fun fakeFootnoteBudgetPlan(bytes: ByteArray, width: Int?): FootnoteBudgetPlan? {
    if (bytes.size < 24) return null
    fun dimension(start: Int): Int {
        var value = 0
        for (index in start until start + 4) value = (value shl 8) or (bytes[index].toInt() and 0xff)
        return value
    }
    val request = readerImageDecodeRequest(IntSize(dimension(16), dimension(20)), width) ?: return null
    return FootnoteBudgetPlan(request.expectedSourceSize, request.outputSize, request.peakEstimatedPixelBytes)
}

private fun paddedFootnotePng(size: Int): ByteArray {
    val png = displayBoxPng()
    val padding = ByteArray(size - png.size - 12)
    val kind = "raNd".encodeToByteArray()
    val crc = CRC32().apply { update(kind); update(padding) }.value.toInt()
    return Buffer().write(png, 0, png.size - 12).writeInt(padding.size).write(kind).write(padding).writeInt(crc)
        .write(png, png.size - 12, 12).readByteArray().also { check(it.size == size) }
}

private fun footnoteBudgetEntries(spec: NoteBudgetSpec): Map<String, ByteArray> {
    val links = spec.pictures.keys.mapIndexed { index, _ -> "<a epub:type='noteref' href='../notes/n.xhtml#p$index'>[图$index]</a>" }.joinToString(" ")
    val notes = spec.pictures.keys.mapIndexed { index, name ->
        "<aside id='p$index' epub:type='footnote'><p>注释$index<img src='../images/$name'/></p></aside>"
    }.joinToString("")
    return mapOf(
        "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>".encodeToByteArray(),
        "OPS/book.opf" to ("<package><manifest><item id='c' href='text/chapter.xhtml' media-type='application/xhtml+xml'/>" +
            "<item id='next' href='text/next.xhtml' media-type='application/xhtml+xml'/>" +
            "<item id='n' href='notes/n.xhtml' media-type='application/xhtml+xml'/>" +
            "<item id='b' href='notes/body.xhtml' media-type='application/xhtml+xml'/>" +
            "<item id='e' href='notes/encoded.xhtml' media-type='application/xhtml+xml'/>" +
            "</manifest><spine><itemref idref='c'/><itemref idref='next'/></spine></package>").encodeToByteArray(),
        "OPS/text/chapter.xhtml" to ("<html xmlns:epub='http://www.idpf.org/2007/ops'><head><style>" +
            "body{margin:0;font-size:16px;line-height:22px}p{margin:0}</style></head><body><p>前文 " +
            "<a epub:type='noteref' href='../notes/n.xhtml#n'>[1]</a> " + links +
            " <a epub:type='noteref' href='../notes/n.xhtml#other'>[尾注]</a> " +
            "<a data-wr-footernote='file:../images/n.png'>[属性]</a> 后文</p></body></html>").encodeToByteArray(),
        "OPS/text/next.xhtml" to "<html><body><p>下一章正文</p></body></html>".encodeToByteArray(),
        "OPS/notes/n.xhtml" to ("<html xmlns:epub='http://www.idpf.org/2007/ops'><body>" +
            "<aside id='n' epub:type='footnote'>${spec.noteHtml}</aside>" + notes +
            "<aside id='other' epub:type='endnote'><p>尾注<img src='../images/m.png'/></p></aside></body></html>").encodeToByteArray(),
        "OPS/notes/body.xhtml" to "<html><body style='background-image:url(../images/n.png)'><p>正文背景</p></body></html>".encodeToByteArray(),
        "OPS/notes/encoded.xhtml" to "<html><body><p>正文</p><img src='../images/n.png' width='60'/><p>后文</p></body></html>".encodeToByteArray(),
    ) + spec.pictures.mapKeys { "OPS/images/${it.key}" }
}

private fun withFootnoteBudget(
    spec: NoteBudgetSpec = NoteBudgetSpec(),
    withResources: Boolean = true,
    test: suspend CoroutineScope.(FootnoteBudgetFixture) -> Unit,
) = withEpubBook(footnoteBudgetEntries(spec)) { book ->
    runBlocking {
        val fixture = FootnoteBudgetFixture(book, this, spec, withResources)
        try { fixture.start(); test(fixture) }
        finally { fixture.close() }
    }
}

private class FootnoteBudgetFixture(
    val book: EpubBook,
    private val scope: CoroutineScope,
    spec: NoteBudgetSpec,
    withResources: Boolean,
) {
    val reads = FootnoteBudgetReads(book)
    val plans = AtomicInteger()
    val planned = AtomicInteger()
    val legacy = AtomicInteger()
    private val directory = displayBoxCacheDirectory()
    private val decode: (ByteArray) -> ImageBitmap? = { bytes -> legacy.incrementAndGet(); decodeDisplayBoxOriginal(bytes) }
    val resources = ReaderImageResources(directory, decode, policy = spec.policy,
        sampleImage = { bytes, width -> legacy.incrementAndGet(); sampleDisplayBoxBitmap(bytes, width) },
        planImageDecode = spec.planner?.let { factory -> { bytes, width ->
            plans.incrementAndGet()
            factory(bytes, width)?.let { plan -> object : ReaderImageDecodePlan by plan {
                override fun decode(bytes: ByteArray): ImageBitmap? { planned.incrementAndGet(); return plan.decode(bytes) }
            } }
        } })
    val queue = if (spec.queued) FootnoteBudgetQueue().also { dispatcher ->
        val field = ReaderImageResources::class.java.getDeclaredField("scope").apply { isAccessible = true }
        val original = field.get(resources) as CoroutineScope
        field.set(resources, CoroutineScope(original.coroutineContext + dispatcher))
        assertSame(original.coroutineContext[Job], (field.get(resources) as CoroutineScope).coroutineContext[Job])
    } else null
    private val resolver = createFontFamilyResolver()
    private val fonts = BookFonts { null }
    private val sessionJob = Job(scope.coroutineContext[Job])
    val reader = ReaderSession(book, decode, fonts, lazyOf(resolver), CoroutineScope(scope.coroutineContext + sessionJob),
        imageResources = resources.takeIf { withResources })
    val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)
    private val controllers = mutableListOf<ReaderFootnoteController>()
    private val presenting = mutableListOf<ReaderImageOwnership.Lease>()
    private val bodyOwners = mutableListOf<ReaderImageOwnership.Lease>()
    private val bodyPreparations = mutableListOf<ReaderPageImagePreparation>()
    val controller = newController()
    private var cfi: String? = null
    private var bodyPages = emptyList<ReaderPage>()

    suspend fun start() {
        reader.setViewport(IntSize(360, 500), measurer)
        bodyPages = awaitDisplayBoxChapter(reader)
        cfi = assertNotNull(reader.currentCfi)
    }

    fun newController() = ReaderFootnoteController(reader, PageTurn(reader, scope), scope).also { controllers.add(it) }

    suspend fun open(fragment: String = "n", controller: ReaderFootnoteController = this.controller): ReaderFootnotePopup {
        controller.dismiss()
        awaitDisplayBoxChapter(reader)
        val page = assertNotNull(reader.currentPage)
        val link = book.loadChapter(0).links.single {
            if (fragment == "attribute") it.href == null && it.inlineNote?.startsWith("file:") == true
            else it.href?.endsWith("#$fragment") == true
        }
        val hit = page.lines.asSequence().flatMap { line -> line.sourceRuns.asSequence().flatMap { run ->
            (run.layoutStart until run.layoutEnd).asSequence().mapNotNull { offset ->
                val bounds = line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin)
                if (bounds.isEmpty) null else reader.hitTestCurrentPage(bounds.center)
            }
        } }.first { it.point.sourcePath.take(link.sourcePath.size) == link.sourcePath }
        controller.tap(hit.rect.center, IntSize(360, 500), Offset.Zero, 1f,
            fullScreenNext = false, enabled = true, openMenu = { error("脚注触点不应落到默认菜单") })
        return withTimeout(5_000) { while (controller.popup == null) delay(1); assertNotNull(controller.popup) }
    }

    suspend fun load(controller: ReaderFootnoteController = this.controller): List<ReaderFootnoteImage> {
        controller.loadPopupImages()
        return assertNotNull(controller.popup?.images).values
    }

    fun present(): ReaderImageOwnership.Lease = assertNotNull(controller.popup?.images?.presentingLease())
        .also { presenting.add(it); it.onRemembered() }

    suspend fun prepareBody(name: String): ReaderPageImagePreparation {
        val chapter = assertNotNull(book.linkedDocument(book.loadChapter(0), "../notes/$name.xhtml")).first
        val owner = resources.imageLease(ReaderImageOwnerKind.Preparing).also { bodyOwners.add(it) }
        return resources.prepareForDisplayBoxes(chapter, prepareChapterStyles(chapter), IntSize(360, 500), owner,
            probeArchive = { book.probeImageResource(it) },
            readArchive = { book.readResource(it, resources.archiveImageByteLimit) }).also { bodyPreparations.add(it) }
    }

    fun clearBody() {
        bodyPreparations.forEach { it.displayBoxes?.clear() }; bodyPreparations.clear()
        bodyOwners.forEach { it.close() }; bodyOwners.clear()
    }

    fun assertBodyUnchanged() {
        val actual = bodyPages.indices.map { assertNotNull(reader.pageAt(PageTarget(0, it))) }
        assertEquals(cfi, reader.currentCfi)
        assertEquals(bodyPages.map { it.sourceText }, actual.map { it.sourceText })
        assertEquals(bodyPages.map { it.firstOffset to it.endOffset }, actual.map { it.firstOffset to it.endOffset })
        assertEquals(bodyPages.map { it.firstCfi to it.endCfi }, actual.map { it.firstCfi to it.endCfi })
        assertEquals(bodyPages.flatMap { it.lines }.map { it.rect }, actual.flatMap { it.lines }.map { it.rect })
        assertEquals(bodyPages.flatMap { it.lines }.map { it.sourceRuns }, actual.flatMap { it.lines }.map { it.sourceRuns })
        assertEquals(bodyPages.map { it.images }, actual.map { it.images })
        assertTrue(actual.joinToString { it.sourceText }.contains("后文"))
        assertFalse(reader.currentChapterPending)
        assertFalse(reader.currentChapterFailed)
    }

    private fun field(name: String): Any = ReaderImageResources::class.java.getDeclaredField(name)
        .apply { isAccessible = true }.get(resources)

    suspend fun underGate(block: () -> Unit) { (field("gate") as Mutex).withLock { block() } }

    /** 只读waiter作确定性闸门，实际共享仍从两个Controller请求进入。 */
    suspend fun awaitWaiters(count: Int) = withTimeout(5_000) {
        val gate = field("gate") as Mutex
        while (gate.withLock {
            (field("flights") as Map<*, *>).values.sumOf { flight ->
                checkNotNull(flight).javaClass.getDeclaredField("waiters").apply { isAccessible = true }.getInt(flight)
            }
        } < count) delay(1)
    }

    suspend fun close() = withContext(NonCancellable) {
        controllers.forEach { it.onForgotten() }
        presenting.forEach { it.close() }
        clearBody(); resources.close()
        try {
            coroutineScope {
                val closing = async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5_000) { sessionJob.cancelAndJoin(); resources.awaitClosed() }
                }
                queue?.pumpUntil(closing)
                withTimeout(5_000) { closing.await() }
            }
            assertEquals(0, resources.imageUsage.tasks)
            assertEquals(0, resources.imageUsage.bitmapCount)
            assertEquals(0L, resources.encodedImageBytes)
            assertTrue(resources.imageUsage.owners.isEmpty())
        } finally { fonts.close(); removeDisplayBoxCache(directory) }
    }
}

private class FootnoteBudgetReads(book: EpubBook) {
    private data class Read(val path: String, val bytes: AtomicLong = AtomicLong(), @Volatile var closed: Boolean = false)
    private val reads = CopyOnWriteArrayList<Read>()
    @Volatile var failPayloadPath: String? = null
    init {
        val field = EpubBook::class.java.getDeclaredField("archive").apply { isAccessible = true }
        val original = field.get(book) as FileSystem
        field.set(book, object : ForwardingFileSystem(original) {
            override fun source(file: Path): Source {
                val source = super.source(file)
                val path = file.toString().trimStart('/')
                if (!path.startsWith("OPS/images/")) return source
                val ordinal = reads.count { it.path == path } + 1
                val event = Read(path).also { reads.add(it) }
                return object : ForwardingSource(source) {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        if (path == failPayloadPath && ordinal % 2 == 0) throw IOException("测试：完整图片读取失败")
                        return super.read(sink, byteCount).also { if (it > 0) event.bytes.addAndGet(it) }
                    }
                    override fun close() { try { super.close() } finally { event.closed = true } }
                }
            }
        })
    }
    fun byteCounts(name: String): List<Long> = reads.filter { it.path == "OPS/images/$name" }
        .map { assertTrue(it.closed); it.bytes.get() }
}

private suspend fun awaitFootnoteTasks(resources: ReaderImageResources) = withTimeout(5_000) {
    while (resources.imageUsage.tasks != 0) delay(1)
}

private suspend fun Job.cancelFootnoteRequest() = withTimeout(5_000) { cancelAndJoin() }

/** 只替换资源dispatcher并保留原Job；不改Task、flight或预算状态。 */
private class FootnoteBudgetQueue : CoroutineDispatcher() {
    private data class Entry(val job: Job, val runnable: Runnable)
    private val entries = ConcurrentLinkedQueue<Entry>()
    private val signals = Channel<Unit>(Channel.UNLIMITED)
    val size: Int get() = entries.size
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        entries.add(Entry(checkNotNull(context[Job]), block)); signals.trySend(Unit)
    }
    fun firstJob(): Job = entries.first().job
    fun runAt(index: Int) {
        val entry = entries.toList()[index]
        check(entries.remove(entry)); entry.runnable.run()
    }
    fun runAll() { while (true) (entries.poll() ?: return).runnable.run() }
    suspend fun awaitSize(count: Int) = withTimeout(5_000) { while (size < count) signals.receive() }
    suspend fun pumpUntil(job: Job) = withTimeout(5_000) {
        while (!job.isCompleted) {
            runAll()
            if (!job.isCompleted) select<Unit> { job.onJoin { }; signals.onReceive { } }
        }
        runAll()
    }
}
