package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubImageMetadata
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.progressBookEntries
import java.util.Base64
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** common 假计划只验证准入、页面消费和真实任务生命周期，不代表 Android BitmapFactory 验收。 */
class ReaderPixelDecodeAdmissionTest {
    @Test
    fun `未知归档尺寸先走bounds计划且像素预算拒绝时不调用旧解码`() {
        withPixelResources(limit = 0) { f ->
            val owner = f.lease()
            val prepared = f.prepare(owner, probe = { key ->
                EpubImageMetadata(key, entryExists = true, headerReadable = false, intrinsicSize = null)
            })
            assertTrue(f.plans.get() > 0, "未知尺寸应先由无分配 planner 探测 bounds")
            val image = f.bind(prepared).flatMap { it.images }.single()
            assertNull(image.bitmap, "像素预算为零时不应交给旧解码器分配")
            assertEquals(0, f.legacyCalls.get())
        }
    }

    @Test
    fun `延迟头JPEG按planner bounds受像素预算控制`() {
        val spec = ownershipSpec().copy(picture = displayBoxLateHeaderJpeg())
        val planner: (ByteArray, Int?) -> ReaderImageDecodePlan? = { _, width ->
            readerImageDecodeRequest(IntSize(120, 80), width)?.let { request ->
                PixelTestPlan(request.expectedSourceSize, request.outputSize, request.peakEstimatedPixelBytes) { bytes ->
                    if (width == null) decodeDisplayBoxOriginal(bytes) else sampleDisplayBoxBitmap(bytes, request.outputSize.width)
                }
            }
        }
        for (limit in listOf(0L, 1024L * 1024L)) {
            withPixelResources(spec, limit, planner = planner) { f ->
                val prepared = f.prepare(f.lease())
                val image = f.bind(prepared).flatMap { it.images }.single()
                if (limit == 0L) assertNull(image.bitmap) else assertNotNull(image.bitmap)
                assertEquals(0, f.legacyCalls.get())
            }
        }
    }

    @Test
    fun 正文默认像素预算与原字节预算独立() {
        val limits = dev.composeepub.engine.EpubImageLimits()
        assertEquals(128L * 1024 * 1024, limits.maxEstimatedPixelBytes)
        assertEquals(limits.maxEstimatedPixelBytes, ReaderImagePolicy().maxEstimatedPixelBytes)
        assertEquals(64L * 1024 * 1024, limits.maxEncodedImageBytes)
        assertEquals(64L * 1024 * 1024, BookshelfCoverPolicy().maxEstimatedPixelBytes)
    }

    @Test
    fun 大图采样按向上取整的中间图与输出图预留且原图解码保持保守() {
        val source = IntSize(3562, 5362)
        val request = assertNotNull(readerImageDecodeRequest(source, 306, nativeSampling = true))
        assertEquals(8, request.sampleSize)
        assertEquals(IntSize(306, 461), request.outputSize)
        assertEquals(4L * (446 * 671 + 306 * 461), request.peakEstimatedPixelBytes)
        assertEquals(4L * (3562 * 5362 + 306 * 461), readerImageDecodeRequest(source, 306)?.peakEstimatedPixelBytes)
        assertEquals(4L * 3562 * 5362, readerImageDecodeRequest(source, null, nativeSampling = true)?.peakEstimatedPixelBytes)
    }

    @Test
    fun 原生采样直接命中目标时仅预留一张图() {
        val exact = assertNotNull(readerImageDecodeRequest(IntSize(4096, 2048), 512, nativeSampling = true))
        assertEquals(8, exact.sampleSize)
        assertEquals(4L * 512 * 256, exact.peakEstimatedPixelBytes)
    }

    @Test
    fun `单帧画廊能容纳原图时不重复预留原图或缩小输出`() {
        val spec = DisplayBoxBookSpec("<div class='duokan-image-gallery'>" +
            "<div class='duokan-image-gallery-cell'><img src='picture.png'/></div></div>")
        withPixelResources(spec, limit = 48_000L) { f ->
            withDisplayBoxSession(f.book, f.resources) { reader, measurer ->
                reader.setViewport(IntSize(200, 250), measurer)
                assertEquals(120, displayBoxImages(listOf(reader.awaitPage())).single().bitmap?.width)
                assertEquals(1, f.decodes.get())
            }
        }
    }

    @Test
    fun `高密度画廊的多帧均能在预算内绘制且保留原布局`() {
        val cells = listOf("picture", "second", "third").joinToString("") {
            "<div class='duokan-image-gallery-cell'><img src='$it.png' width='50'/></div>"
        }
        val spec = DisplayBoxBookSpec("<div class='duokan-image-gallery'>$cells</div>")
        withPixelResources(spec, limit = 60_000L) { f ->
            withDisplayBoxSession(f.book, f.resources) { reader, measurer ->
                reader.setViewport(IntSize(200, 250), measurer, devicePixelRatio = 2f)
                val page = reader.awaitPage()
                val images = displayBoxImages(listOf(page))
                assertEquals(3, images.size)
                assertTrue(images.all { it.contentRect.width == 50f })
                val width = images.map { assertNotNull(it.bitmap).width }.distinct().single()
                assertTrue(width in 50..99)
                assertTrue(f.resources.imageUsage.estimatedBitmapBytes <= 60_000L - 38_400L)
                assertEquals(3, f.decodes.get())
                assertEquals(0, f.legacyCalls.get())
            }
        }
    }

    @Test
    fun `从图集翻到下一章时各帧按显示宽度解码并给头图和行内图留下额度`() {
        val gallery = "<div class='duokan-image-gallery'>" + listOf("picture", "second").joinToString("") {
            "<div class='duokan-image-gallery-cell'><img src='$it.png' width='30'/></div>"
        } + "</div>"
        val next = "<div><img src='third.png' width='60'/></div><p>第一章<img src='note.png' width='12'/></p>"
        val entries = progressBookEntries(listOf(gallery, next)) + ("OPS/note.png" to displayBoxPng())
        // 两张原图共 76800 字节，缩到显示宽度后共 4800 字节。
        withPixelResources(limit = 58_000L, extra = entries) { f ->
            withDisplayBoxSession(f.book, f.resources) { reader, measurer ->
                reader.setViewport(IntSize(200, 250), measurer)
                val first = reader.awaitPage()
                val retained = reader.retainPresentedPages(listOf(first))
                try {
                    assertTrue(reader.turnPage(true))
                    val page = reader.awaitPage()
                    assertEquals(1, page.spineIndex)
                    assertEquals(listOf(60, 12), page.images.map { it.bitmap?.width })
                    assertEquals(listOf(30, 30), displayBoxImages(listOf(first)).map { it.bitmap?.width })
                    val banner = page.images.first().contentRect
                    val pixels = paintDisplayBoxPage(page)
                    assertEquals(0xff386641.toInt(), pixels.getRGB(banner.left.toInt() + 5, banner.center.y.toInt()))
                    assertEquals(0, f.legacyCalls.get())
                } finally { retained?.close() }
            }
        }
    }

    @Test
    fun `正文双框按内容宽采样和计费且绑定保留布局框`() {
        val targets = ConcurrentLinkedQueue<Int>()
        val peaks = ConcurrentLinkedQueue<Long>()
        withPixelResources(limit = 48_000L, planner = { bytes, width ->
            targets.add(assertNotNull(width))
            fakePixelPlan(bytes, width)?.also { peaks.add(it.peakEstimatedPixelBytes) }
        }) { f ->
            val prepared = f.prepare(f.lease())
            val drafts = f.drafts(prepared)
            val before = drafts.flatMap { it.images }.single()
            assertEquals(200f, before.rect.width)
            assertEquals(60f, before.contentRect.width)
            val pages = assertNotNull(prepared.displayBoxes).bind(drafts, 1f)
            val after = pages.flatMap { it.images }.single()
            assertEquals(listOf(60), targets.toList())
            assertEquals(listOf(48_000L), peaks.toList())
            assertEquals(IntSize(60, 40), assertNotNull(after.bitmap).let { IntSize(it.width, it.height) })
            assertEquals(9_600L, f.resources.imageUsage.estimatedBitmapBytes)
            assertPixelGeometry(drafts, pages)
            assertEquals(1, f.decodes.get())
        }
    }

    @Test
    fun `48000精确允许而47999拒绝且Session正文几何CFI与complete不变`() {
        var reference: List<ReaderPage>? = null
        for (limit in listOf(48_000L, 47_999L)) {
            withPixelResources(limit = limit) { f ->
                withDisplayBoxSession(f.book, f.resources) { reader, measurer ->
                    reader.setViewport(IntSize(200, 250), measurer)
                    val pages = awaitDisplayBoxChapter(reader)
                    val image = pages.flatMap { it.images }.single()
                    assertFalse(reader.currentChapterPending)
                    assertFalse(reader.currentChapterFailed)
                    assertEquals(pages.size, reader.currentChapterPageCount)
                    assertTrue(pages.joinToString { it.sourceText }.contains("后文"))
                    val cfi = assertNotNull(image.cfi)
                    assertEquals(DocumentPoint(assertNotNull(image.domPath), null), ChapterCfiIndex(f.book.loadChapter(0)).resolve(cfi))
                    if (limit == 48_000L) {
                        val bitmap = assertNotNull(image.bitmap)
                        assertEquals(IntSize(60, 40), IntSize(bitmap.width, bitmap.height))
                        val pixels = paintDisplayBoxPage(pages.single { image in it.images })
                        assertEquals(0xff386641.toInt(), pixels.getRGB((image.contentRect.left + image.contentRect.width / 4).toInt(), image.contentRect.center.y.toInt()))
                        assertEquals(1, f.decodes.get())
                        reference = pages
                    } else {
                        assertNull(image.bitmap)
                        assertPixelGeometry(assertNotNull(reference), pages)
                        assertEquals(0, f.plans.get(), "完整字节执行计划之前已拒绝")
                        assertEquals(0, f.decodes.get())
                    }
                    assertEquals(0, f.legacyCalls.get())
                }
            }
        }
    }

    @Test
    fun `不同来源按已交付目标累计且拒绝第二图仍保留后文与CFI`() {
        withPixelResources(twoPixelSources(), limit = 48_000) { f ->
            val owner = f.lease()
            val prepared = f.prepare(owner)
            val first = f.bind(prepared, "picture.png")
            assertNotNull(first.flatMap { it.images }.single().bitmap)
            val drafts = f.drafts(prepared, "second.png")
            val second = f.bind(prepared, "second.png")
            assertNull(second.flatMap { it.images }.single().bitmap)
            assertPixelGeometry(drafts, second)
            assertTrue(second.joinToString { it.sourceText }.contains("末文"))
            assertNotNull(second.flatMap { it.images }.single().cfi)
            assertEquals(1, f.decodes.get(), "第一图实际目标 9600 字节仍占额，不能在任务完成时归零")
        }
    }

    @Test
    fun `自然装饰和缩小正文独立计费且原尺寸正文复用原图`() {
        for ((limit, width) in listOf(79_200L to 30, 38_400L to 30, 38_400L to 120)) {
            val bytesSeen = AtomicReference<ByteArray>()
            val spec = ownershipSpec().copy(body = "<p>前文</p><img src='picture.png' width='$width'/><p>后文</p>",
                bodyStyle = "background-image:url(PICTURE.PNG);border:6px solid;border-image:url(picture.png) 12 repeat")
            withPixelResources(spec, limit, planner = { bytes, target ->
                if (target == null) bytesSeen.set(bytes) else assertSame(bytesSeen.get(), bytes)
                fakePixelPlan(bytes, target)
            }) { f ->
                val pages = f.bind(f.prepare(f.lease()))
                val original = assertNotNull(pages.first().authorPageBackgroundImage).bitmap
                assertEquals(IntSize(120, 80), IntSize(original.width, original.height))
                val borders = pages.flatMap { it.borders }.mapNotNull { it.borderImage }
                assertTrue(borders.isNotEmpty())
                assertTrue(borders.all { it.bitmap === original })
                val body = pages.flatMap { it.images }.single().bitmap
                when {
                    width == 120 -> { assertSame(original, body); assertEquals(1, f.decodes.get()) }
                    limit == 38_400L -> { assertNull(body); assertEquals(1, f.decodes.get()) }
                    else -> {
                        assertEquals(IntSize(30, 20), assertNotNull(body).let { IntSize(it.width, it.height) })
                        assertNotSame(original, body)
                        assertEquals(2, f.decodes.get())
                    }
                }
                assertEquals(0, f.legacyCalls.get())
            }
        }
    }

    @Test
    fun `同分配跨PreparingChapter和两个Presenting只算一次且最后释放可重试`() {
        val base = twoPixelSources(40)
        val spec = base.copy(body = base.body +
            "<div style='page-break-before:always'><p>第三图</p><img src='third.png' width='60'/><p>尾文</p></div>")
        withPixelResources(spec, 48_000, extra = mapOf("OPS/second.png" to displayBoxPng(80, 60))) { f ->
            val preparing = f.lease()
            val pages = f.bind(f.prepare(preparing), "picture.png")
            val chapter = f.lease(ReaderImageOwnerKind.Chapter).also { it.retain(pages) }
            val current = f.lease(ReaderImageOwnerKind.Presenting).also { it.retain(pages) }
            val target = f.lease(ReaderImageOwnerKind.Presenting).also { it.retain(pages) }
            val secondOwner = f.lease()
            val second = f.prepare(secondOwner)
            // 第二图源 80×60，正文目标 40×30，P=24000；四份首图租约仍只占 9600。
            assertNotNull(f.bind(second, "second.png").flatMap { it.images }.single().bitmap)
            assertEquals(2, f.decodes.get())
            secondOwner.close(); preparing.close(); chapter.close(); current.onForgotten()
            awaitPixelTasks(f.resources)
            val retryOwner = f.lease()
            assertNull(f.bind(f.prepare(retryOwner), "third.png").flatMap { it.images }.single().bitmap)
            assertEquals(2, f.decodes.get())
            target.onAbandoned()
            assertNotNull(f.bind(f.prepare(retryOwner), "third.png").flatMap { it.images }.single().bitmap)
            assertEquals(3, f.decodes.get())
            retryOwner.close()
            awaitPixelTasks(f.resources)
            assertEquals(0, f.resources.imageUsage.bitmapCount)
        }
    }

    @Test
    fun `旧路已登记owner图片也阻止新受控分配`() {
        withPixelResources(twoPixelSources(), 48_000) { f ->
            val legacy = f.bind(f.prepare(null), "picture.png")
            val chapter = f.lease(ReaderImageOwnerKind.Chapter).also { it.retain(legacy) }
            val owner = f.lease()
            assertNull(f.bind(f.prepare(owner), "second.png").flatMap { it.images }.single().bitmap)
            assertEquals(0, f.decodes.get())
            assertEquals(1, f.legacyCalls.get())
            chapter.close()
            assertNotNull(f.bind(f.prepare(owner), "second.png").flatMap { it.images }.single().bitmap)
            assertEquals(1, f.decodes.get())
        }
    }

    @Test
    fun `旧false原图flight阻塞不能绕过true的零额度且旧请求仍成功`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        try {
            withPixelResources(DisplayBoxBookSpec("<p>只有正文</p>", bodyStyle = "background-image:url(picture.png)"), 0,
                legacyDecode = { bytes ->
                    started.complete(Unit); check(release.await(5, TimeUnit.SECONDS)); decodeDisplayBoxOriginal(bytes)
                }) { f ->
                val legacy = async(start = CoroutineStart.UNDISPATCHED) { f.prepare(null) }
                try {
                    withTimeout(5_000) { started.await() }
                    val controlled = withTimeout(5_000) { f.prepare(f.lease()) }
                    assertTrue(controlled.images.bitmaps.isEmpty())
                    assertNull(f.bind(controlled).single().authorPageBackgroundImage)
                    assertFalse(legacy.isCompleted)
                    assertEquals(0, f.plans.get())
                    assertEquals(0, f.decodes.get())
                    release.countDown()
                    assertEquals(120, withTimeout(5_000) { legacy.await() }.images.bitmaps.getValue("OPS/picture.png").width)
                    assertEquals(1, f.legacyCalls.get())
                } finally { release.countDown(); legacy.cancelAndJoin() }
            }
        } finally { release.countDown() }
    }

    @Test
    fun `未首恢复已占额且取消真实完成后新准备才能解码`() {
        withPixelResources(twoPixelSources(), 48_000, queued = true) { f ->
            val queue = assertNotNull(f.queue)
            val old = f.lease()
            val first = f.prepare(old)
            val abandoned = async(start = CoroutineStart.UNDISPATCHED) { f.bind(first, "picture.png") }
            try {
                queue.awaitSize(1)
                val survivor = f.lease()
                assertNull(f.bind(f.prepare(survivor), "second.png").flatMap { it.images }.single().bitmap)
                assertEquals(1, queue.size, "拒绝的请求不应排入 decoder 队列")
                assertEquals(0, f.plans.get())
                val task = queue.firstJob()
                abandoned.cancelAndJoin(); old.close()
                assertFalse(task.isCompleted)
                assertNull(f.bind(f.prepare(survivor), "picture.png").flatMap { it.images }.single().bitmap)
                queue.runAll()
                assertEquals(0, f.decodes.get(), "取消任务主体从未进入")
                val retry = async(start = CoroutineStart.UNDISPATCHED) { f.bind(f.prepare(survivor), "second.png") }
                queue.pumpUntil(retry)
                assertNotNull(retry.await().flatMap { it.images }.single().bitmap)
                assertEquals(1, f.decodes.get())
            } finally { abandoned.cancelAndJoin(); old.close(); queue.runAll() }
        }
    }

    @Test
    fun `同步返回目标在gate交接前已有真实身份持有`() {
        withPixelResources(limit = 48_000, queued = true) { f ->
            val queue = assertNotNull(f.queue)
            val prepared = f.prepare(f.lease())
            val request = async(start = CoroutineStart.UNDISPATCHED) { f.bind(prepared) }
            queue.awaitSize(1)
            f.underGate {
                queue.runAt(0)
                assertFalse(request.isCompleted)
                assertEquals(0, f.resources.imageUsage.variants, "尚未进入完成态交接")
                assertEquals(1, f.resources.imageUsage.bitmapCount)
                assertEquals(9_600L, f.resources.imageUsage.estimatedBitmapBytes)
            }
            queue.pumpUntil(request)
            assertEquals(60, assertNotNull(request.await().flatMap { it.images }.single().bitmap).width)
            assertEquals(1, f.decodes.get())
        }
    }

    @Test
    fun `部分成功再读取失败取消未首恢复同胞且额度真实归还后可重试`() {
        val spec = DisplayBoxBookSpec("<p>正文</p><div style='background-image:url(picture.png)'>甲</div>" +
            "<div style='background-image:url(second.png)'>乙</div><div style='background-image:url(third.png)'>丙</div>")
        withPixelResources(spec, 115_200, queued = true) { f ->
            val queue = assertNotNull(f.queue)
            val old = f.lease()
            val preparation = async(start = CoroutineStart.UNDISPATCHED) {
                runCatching { f.prepare(old, read = { path ->
                    if (path.endsWith("third.png")) error("测试：第三来源读取失败")
                    f.book.readResource(path)
                }) }
            }
            try {
                queue.awaitSize(3)
                val notEntered = queue.jobAt(1)
                queue.runAt(0)
                assertEquals(1, f.decodes.get())
                queue.runAt(1)
                withTimeout(5_000) { preparation.join() }
                assertEquals("测试：第三来源读取失败", preparation.await().exceptionOrNull()?.message)
                assertTrue(notEntered.isCancelled)
                assertFalse(notEntered.isCompleted)
                old.close(); queue.runAll()
                val retry = async(start = CoroutineStart.UNDISPATCHED) { f.prepare(f.lease()) }
                queue.pumpUntil(retry)
                assertEquals(3, retry.await().images.bitmaps.size)
                assertEquals(4, f.decodes.get())
                assertEquals(0, f.legacyCalls.get())
            } finally { preparation.cancelAndJoin(); old.close(); queue.runAll() }
        }
    }

    @Test
    fun `同步阻塞全部取消时同key与不同key先缺图且Session发布完整后文CFI`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val first = AtomicBoolean(true)
        try {
            withPixelResources(limit = 48_000, planner = { bytes, width ->
                fakePixelPlan(bytes, width)?.let { plan -> plan.copy(decoder = { encoded ->
                    if (first.compareAndSet(true, false)) {
                        started.complete(Unit); check(release.await(5, TimeUnit.SECONDS))
                    }
                    plan.decode(encoded)
                }) }
            }) { f ->
                withDisplayBoxSession(f.book, f.resources) { reader, measurer ->
                    try {
                        reader.setViewport(IntSize(200, 250), measurer)
                        withTimeout(5_000) { started.await() }
                        reader.setViewport(IntSize(200, 260), measurer)
                        val same = awaitDisplayBoxChapter(reader)
                        val missing = same.flatMap { it.images }.single()
                        assertNull(missing.bitmap, "同 key 的受控 retiring 请求不能等待旧同步回调")
                        assertFalse(reader.currentChapterPending)
                        assertTrue(same.joinToString { it.sourceText }.contains("后文"))
                        val cfi = assertNotNull(missing.cfi)
                        reader.restoreCfi(cfi)
                        awaitDisplayBoxChapter(reader)
                        reader.setViewport(IntSize(200, 270), measurer, devicePixelRatio = 2f)
                        val different = awaitDisplayBoxChapter(reader)
                        assertNull(different.flatMap { it.images }.single().bitmap, "不同 key 仍受旧真实任务峰值阻挡")
                        assertEquals(cfi, reader.readingCfi)
                        assertEquals(missing.copy(bitmap = null), different.flatMap { it.images }.single().copy(bitmap = null))
                        assertEquals(1L, release.count)
                        assertEquals(1, f.decodes.get())
                        release.countDown()
                        awaitPixelTasks(f.resources)
                        reader.setViewport(IntSize(200, 280), measurer)
                        assertNotNull(awaitDisplayBoxChapter(reader).flatMap { it.images }.single().bitmap)
                        assertEquals(cfi, reader.readingCfi)
                        assertEquals(2, f.decodes.get())
                    } finally { release.countDown() }
                }
            }
        } finally { release.countDown() }
    }

    @Test
    fun `四个许可全占仍先拒绝第五图且存活共享和完成共享不重复解码`() {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val running = AtomicInteger()
        val body = (0..4).joinToString("") { index ->
            "<div style='page-break-after:always'><p>图片$index</p><img src='image$index.png' width='60'/><p>后文$index</p></div>"
        }
        val extras = (0..4).associate { "OPS/image$it.png" to displayBoxPng() }
        try {
            withPixelResources(DisplayBoxBookSpec(body), 192_000, extra = extras, planner = { bytes, width ->
                fakePixelPlan(bytes, width)?.let { plan -> plan.copy(decoder = { encoded ->
                    if (running.incrementAndGet() == 4) entered.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS)); plan.decode(encoded)
                }) }
            }) { f ->
                val owners = (0..3).map { f.lease() }
                val preparations = owners.map { f.prepare(it) }
                val requests = preparations.mapIndexed { index, prepared ->
                    async(start = CoroutineStart.UNDISPATCHED) { f.bind(prepared, "image$index.png") }
                }
                try {
                    withTimeout(5_000) { entered.await() }
                    val fifth = withTimeout(5_000) { f.bind(f.prepare(f.lease()), "image4.png") }
                    assertNull(fifth.flatMap { it.images }.single().bitmap)
                    assertEquals(4, f.decodes.get())
                    requests[0].cancelAndJoin(); owners[0].close()
                    assertNull(withTimeout(5_000) { f.bind(f.prepare(f.lease()), "image0.png") }.flatMap { it.images }.single().bitmap)
                    val shared = f.prepare(f.lease())
                    val sharing = async(start = CoroutineStart.UNDISPATCHED) { f.bind(shared, "image1.png") }
                    try {
                        assertFalse(sharing.isCompleted)
                        assertEquals(4, f.decodes.get())
                        requests[1].cancelAndJoin(); owners[1].close()
                        assertFalse(sharing.isCompleted, "同 flight 取消一个 waiter 不取消存活共享者")
                        release.countDown()
                        val one = assertNotNull(withTimeout(5_000) { sharing.await() }.flatMap { it.images }.single().bitmap)
                        for (request in requests.drop(2)) withTimeout(5_000) { request.await() }
                        val completed = f.bind(f.prepare(f.lease()), "image1.png")
                        assertSame(one, completed.flatMap { it.images }.single().bitmap)
                        assertEquals(4, f.decodes.get())
                    } finally { release.countDown(); sharing.cancelAndJoin() }
                } finally { release.countDown(); requests.forEach { it.cancelAndJoin() } }
            }
        } finally { release.countDown() }
    }

    @Test
    fun `close非阻塞且awaitClosed仍等待受控同步decoder真实结束`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        try {
            withPixelResources(limit = 48_000, planner = { bytes, width ->
                fakePixelPlan(bytes, width)?.let { plan -> plan.copy(decoder = { encoded ->
                    started.complete(Unit); check(release.await(5, TimeUnit.SECONDS)); plan.decode(encoded)
                }) }
            }) { f ->
                val owner = f.lease()
                val prepared = f.prepare(owner)
                val request = async(start = CoroutineStart.UNDISPATCHED) { f.bind(prepared) }
                try {
                    withTimeout(5_000) { started.await() }
                    request.cancelAndJoin(); owner.close()
                    f.resources.close()
                    val closing = async(start = CoroutineStart.UNDISPATCHED) { f.resources.awaitClosed() }
                    assertFalse(closing.isCompleted)
                    assertEquals(1, f.resources.imageUsage.tasks)
                    release.countDown()
                    withTimeout(5_000) { closing.await() }
                    assertEquals(0, f.resources.imageUsage.tasks)
                    assertEquals(0, f.resources.imageUsage.bitmapCount)
                } finally { release.countDown(); request.cancelAndJoin() }
            }
        } finally { release.countDown() }
    }

    @Test
    fun `空计划尺寸峰值不一致坏输出及失败均不fallback且新准备可重试`() {
        val failures = listOf("空计划", "源不一致", "目标不一致", "坏尺寸", "峰值过大", "峰值为零", "计划异常", "空像素", "解码异常", "错误输出")
        for (failure in failures) {
            val first = AtomicBoolean(true)
            withPixelResources(limit = 48_000, planner = { bytes, width ->
                val plan = fakePixelPlan(bytes, width)
                if (!first.compareAndSet(true, false) || plan == null) plan else when (failure) {
                    "空计划" -> null
                    "源不一致" -> plan.copy(sourceSize = IntSize(121, 80))
                    "目标不一致" -> plan.copy(outputSize = IntSize(59, 40))
                    "坏尺寸" -> plan.copy(sourceSize = IntSize(0, 80))
                    "峰值过大" -> plan.copy(peakEstimatedPixelBytes = 48_001)
                    "峰值为零" -> plan.copy(peakEstimatedPixelBytes = 0)
                    "计划异常" -> error("测试计划失败")
                    "空像素" -> plan.copy(decoder = { null })
                    "解码异常" -> plan.copy(decoder = { error("测试解码失败") })
                    else -> plan.copy(decoder = { ImageBitmap(61, 40) })
                }
            }) { f ->
                val owner = f.lease()
                val prepared = f.prepare(owner)
                val pages = f.bind(prepared)
                assertNull(pages.flatMap { it.images }.single().bitmap, failure)
                assertPixelGeometry(ownershipDrafts(f.book, prepared), pages)
                assertEquals(0, f.legacyCalls.get(), failure)
                awaitPixelTasks(f.resources)
                assertNotNull(f.bind(f.prepare(owner)).flatMap { it.images }.single().bitmap, failure)
                assertEquals(0, f.legacyCalls.get(), failure)
            }
        }
    }

    @Test
    fun `计划decoder的CancellationException继续传播并在完成后可重试`() {
        val first = AtomicBoolean(true)
        withPixelResources(limit = 48_000, planner = { bytes, width ->
            fakePixelPlan(bytes, width)?.let { plan -> plan.copy(decoder = { encoded ->
                if (first.compareAndSet(true, false)) throw CancellationException("测试解码取消")
                plan.decode(encoded)
            }) }
        }) { f ->
            val owner = f.lease()
            val prepared = f.prepare(owner)
            val outcome = runCatching { f.bind(prepared) }
            assertIs<CancellationException>(outcome.exceptionOrNull())
            assertEquals(0, f.legacyCalls.get())
            awaitPixelTasks(f.resources)
            assertNotNull(f.bind(f.prepare(owner)).flatMap { it.images }.single().bitmap)
        }
    }

    @Test
    fun `正式Session普通data图片遵守像素预算且缺图不改变正文几何与CFI`() {
        val data = "data:image/png;base64,${Base64.getEncoder().encodeToString(displayBoxPng())}"
        val spec = DisplayBoxBookSpec("<p>前文</p><img src='$data' width='60'/><p>后文</p>")
        var admittedPages: List<ReaderPage>? = null
        for (limit in listOf(48_000L, 47_999L)) {
            withPixelResources(spec, limit) { f ->
                withDisplayBoxSession(f.book, f.resources) { reader, measurer ->
                    reader.setViewport(IntSize(200, 250), measurer)
                    val pages = awaitDisplayBoxChapter(reader)
                    val image = displayBoxImages(pages).single()
                    assertFalse(reader.currentChapterPending)
                    assertFalse(reader.currentChapterFailed)
                    assertEquals(pages.size, reader.currentChapterPageCount)
                    assertTrue(pages.joinToString { it.sourceText }.contains("后文"))
                    assertNotNull(image.cfi)
                    assertEquals(0, f.legacyCalls.get(), "有owner与planner时不得走旧无owner解码")
                    if (limit == 48_000L) {
                        assertEquals(IntSize(60, 40), assertNotNull(image.bitmap).let { IntSize(it.width, it.height) })
                        assertEquals(1, f.decodes.get())
                        assertEquals(9_600L, f.resources.imageUsage.estimatedBitmapBytes)
                        admittedPages = pages
                    } else {
                        assertNull(image.bitmap, "低于48000峰值时保留占位")
                        assertPixelGeometry(assertNotNull(admittedPages), pages)
                        assertEquals(0, f.decodes.get())
                        assertEquals(1, f.plans.get(), "只检查data头部尺寸，不执行真实decode计划")
                    }
                }
            }
        }
    }

    @Test
    fun `无显式宽高data图按bounds自然尺寸分页且预算拒绝保持基准几何`() {
        val bytes = displayBoxPng(120, 80)
        val data = "data:image/png;base64,${Base64.getEncoder().encodeToString(bytes)}"
        val spec = DisplayBoxBookSpec("<p>前文</p><img src='$data'/><p>后文</p>")
        lateinit var baseline: List<ReaderPage>
        withPixelResources(spec, limit = 0, planner = null, encodedLimit = 0) { f ->
            withDisplayBoxSession(f.book, f.resources) { reader, measurer ->
                reader.setViewport(IntSize(200, 250), measurer)
                baseline = awaitDisplayBoxChapter(reader)
                val image = displayBoxImages(baseline).single()
                assertEquals(120f, image.contentRect.width)
                assertEquals(80f, image.contentRect.height)
                assertEquals(120, assertNotNull(image.bitmap).width)
            }
        }
        val cases = listOf(Triple(38_400L, bytes.size.toLong(), true),
            Triple(38_399L, bytes.size.toLong(), false), Triple(38_400L, 0L, false))
        for ((pixelLimit, encodedLimit, admitted) in cases) {
            withPixelResources(spec, limit = pixelLimit, encodedLimit = encodedLimit) { f ->
                withDisplayBoxSession(f.book, f.resources) { reader, measurer ->
                    reader.setViewport(IntSize(200, 250), measurer)
                    val pages = awaitDisplayBoxChapter(reader)
                    assertPixelGeometry(baseline, pages)
                    val image = displayBoxImages(pages).single()
                    assertEquals(120f, image.contentRect.width)
                    assertEquals(80f, image.contentRect.height)
                    assertNotNull(image.cfi)
                    assertEquals(admitted, image.bitmap != null)
                    assertFalse(reader.currentChapterPending)
                    assertFalse(reader.currentChapterFailed)
                    assertTrue(pages.joinToString { it.sourceText }.contains("后文"))
                    assertEquals(if (admitted) 1 else 0, f.decodes.get())
                    assertEquals(if (admitted) 2 else if (encodedLimit == 0L) 0 else 1, f.plans.get())
                    assertEquals(0, f.legacyCalls.get())
                    if (encodedLimit == 0L) assertEquals(0L, f.resources.imageUsage.estimatedBitmapBytes)
                }
            }
        }
    }

    @Test
    fun `正式Session的data原字节精确额度允许而不同源累计超额只占位`() {
        val first = displayBoxPng()
        val second = displayBoxPng(121, 80)
        val cases = listOf(listOf(first) to first.size.toLong(),
            listOf(first, second) to maxOf(first.size, second.size).toLong(), listOf(first) to 0L)
        for ((pictures, cap) in cases) {
            val sources = pictures.joinToString("") { "<img src='data:image/png;base64,${Base64.getEncoder().encodeToString(it)}' width='60'/>" }
            val heldAtDecode = ConcurrentLinkedQueue<Long>()
            val heldAtPlan = ConcurrentLinkedQueue<Long>()
            lateinit var resources: ReaderImageResources
            withPixelResources(DisplayBoxBookSpec("<p>前文</p>$sources<p>后文</p>"), encodedLimit = cap,
                planner = { bytes, width ->
                    heldAtPlan.add(resources.inlineEncodedImageBytes)
                    fakePixelPlan(bytes, width)?.let { plan -> plan.copy(decoder = { encoded ->
                        heldAtDecode.add(resources.inlineEncodedImageBytes)
                        plan.decode(encoded)
                    }) }
                }) { f ->
                resources = f.resources
                withDisplayBoxSession(f.book, resources) { reader, measurer ->
                    reader.setViewport(IntSize(200, 250), measurer)
                    val pages = awaitDisplayBoxChapter(reader)
                    val images = displayBoxImages(pages)
                    val admitted = if (cap == 0L) 0 else 1
                    assertEquals(pictures.size, images.size)
                    assertEquals(admitted, images.count { it.bitmap != null })
                    assertEquals(pictures.size - admitted, images.count { it.bitmap == null })
                    assertTrue(images.all { it.rect.width > 0f && it.rect.height > 0f && it.cfi != null })
                    assertFalse(reader.currentChapterPending)
                    assertFalse(reader.currentChapterFailed)
                    assertEquals(pages.size, reader.currentChapterPageCount)
                    assertTrue(pages.joinToString { it.sourceText }.contains("后文"))
                    assertEquals(admitted, f.decodes.get(), "拒绝来源不得执行decode")
                    assertEquals(admitted * 2, f.plans.get(), "拒绝来源不执行bounds或decode计划")
                    assertEquals(0, f.legacyCalls.get())
                    assertEquals(admitted, heldAtDecode.size)
                    assertEquals(admitted * 2, heldAtPlan.size)
                    assertTrue(heldAtPlan.all { it in 1L..cap }, "预留后载荷分配与bounds期间总额不超cap")
                    assertTrue(heldAtDecode.all { it in 1L..cap }, "同Resources内全部inline留存字节不得超额")
                    assertTrue(resources.inlineEncodedImageBytes in 0L..cap)
                    assertEquals(0L, resources.encodedImageBytes, "不得混入Archive读取额度")
                }
                awaitPixelTasks(resources)
                assertEquals(0L, resources.inlineEncodedImageBytes)
            }
        }
    }

    @Test
    fun `保守原尺寸项及Long乘法累加溢出均在执行计划前拒绝`() {
        val cases = listOf(
            Triple(IntSize(6000, 4000), 64L * 1024 * 1024, 1f),
            Triple(IntSize(Int.MAX_VALUE, Int.MAX_VALUE), Long.MAX_VALUE, 1f),
            Triple(IntSize(1_500_000_000, 1_500_000_000), Long.MAX_VALUE, 10_000_000f),
        )
        for ((size, limit, ratio) in cases) {
            withPixelResources(limit = limit) { f ->
                val prepared = f.prepare(f.lease(), probe = { path -> f.book.probeImageResource(path).copy(intrinsicSize = size) })
                val pages = assertNotNull(prepared.displayBoxes).bind(ownershipDrafts(f.book, prepared), ratio)
                assertNull(pages.flatMap { it.images }.single().bitmap)
                assertEquals(0, f.plans.get())
                assertEquals(0, f.decodes.get())
                assertEquals(0, f.legacyCalls.get())
            }
        }
    }

    @Test
    fun `自然装饰有效完成共享不重读原字节或重新预留`() {
        val reads = AtomicInteger()
        withPixelResources(DisplayBoxBookSpec("<p>正文</p>", bodyStyle = "background-image:url(picture.png)"), 38_400) { f ->
            val one = f.prepare(f.lease(), read = { path -> reads.incrementAndGet(); f.book.readResource(path) })
            val two = f.prepare(f.lease(), read = { path -> reads.incrementAndGet(); f.book.readResource(path) })
            val original = one.images.bitmaps.getValue("OPS/picture.png")
            assertSame(original, two.images.bitmaps.getValue("OPS/picture.png"))
            assertSame(original, f.bind(two).single().authorPageBackgroundImage?.bitmap)
            assertEquals(1, f.decodes.get())
            assertEquals(1, reads.get())
        }
    }

    @Test
    fun `无planner无owner未知头data及固定页保持兼容旧路`() {
        withPixelResources(limit = 0, planner = null) { f ->
            assertEquals(60, f.bind(f.prepare(f.lease())).flatMap { it.images }.single().bitmap?.width)
            assertEquals(1, f.legacyCalls.get())
            assertEquals(0, f.plans.get())
        }
        withPixelResources(limit = 0) { f ->
            assertEquals(60, f.bind(f.prepare(null)).flatMap { it.images }.single().bitmap?.width)
            assertEquals(1, f.legacyCalls.get())
            assertEquals(0, f.plans.get())
        }
        val cases = listOf(DisplayBoxBookSpec("<img src='picture.png'/>", layout = "fixed-page"))
        for (spec in cases) withPixelResources(spec, 0) { f ->
            withDisplayBoxSession(f.book, f.resources) { reader, measurer ->
                reader.setViewport(IntSize(200, 250), measurer)
                val pages = awaitDisplayBoxChapter(reader)
                assertFalse(reader.currentChapterPending)
                assertEquals(120, displayBoxImages(pages).single().bitmap?.width)
                assertTrue(f.legacyCalls.get() > 0)
                assertEquals(0, f.plans.get())
            }
        }
        val data = "data:image/png;base64,${Base64.getEncoder().encodeToString(displayBoxPng())}"
        val inline = DisplayBoxBookSpec("<p>前文</p><img src='$data' width='60'/><p>后文</p>")
        withPixelResources(inline, 0, planner = null, encodedLimit = 0) { f ->
            withDisplayBoxSession(f.book, f.resources) { reader, measurer ->
                reader.setViewport(IntSize(200, 250), measurer)
                assertEquals(120, displayBoxImages(awaitDisplayBoxChapter(reader)).single().bitmap?.width)
                assertEquals(1, f.legacyCalls.get())
                assertEquals(0, f.plans.get())
            }
        }
        withPixelResources(inline, 0, encodedLimit = 0) { f ->
            val prepared = f.prepare(null)
            assertEquals(120, prepared.images.bitmaps.getValue(data).width)
            assertEquals(1, f.legacyCalls.get())
            assertEquals(0, f.plans.get())
        }
    }
}

private fun twoPixelSources(secondWidth: Int = 60) = DisplayBoxBookSpec(
    "<div style='page-break-after:always'><p>前文</p><img src='picture.png' width='60'/><p>后文</p></div>" +
        "<div><p>第二图</p><img src='second.png' width='$secondWidth'/><p>末文</p></div>",
)

private data class PixelTestPlan(
    override val sourceSize: IntSize,
    override val outputSize: IntSize,
    override val peakEstimatedPixelBytes: Long,
    val decoder: (ByteArray) -> ImageBitmap?,
) : ReaderImageDecodePlan {
    override fun decode(bytes: ByteArray): ImageBitmap? = decoder(bytes)
}

/** PNG 尺寸只读头，不在 fake plan 中先分配像素。真实 Android codec 由主代理另验。 */
private fun fakePixelPlan(bytes: ByteArray, targetWidth: Int?): PixelTestPlan? {
    if (bytes.size < 24) return null
    fun dimension(offset: Int): Int {
        var value = 0
        for (index in offset until offset + 4) value = (value shl 8) or (bytes[index].toInt() and 0xff)
        return value
    }
    val request = readerImageDecodeRequest(IntSize(dimension(16), dimension(20)), targetWidth) ?: return null
    return PixelTestPlan(request.expectedSourceSize, request.outputSize, request.peakEstimatedPixelBytes) { encoded ->
        if (targetWidth == null) decodeDisplayBoxOriginal(encoded) else sampleDisplayBoxBitmap(encoded, request.outputSize.width)
    }
}

private class PixelFixture(
    val book: EpubBook,
    val resources: ReaderImageResources,
    val plans: AtomicInteger,
    val decodes: AtomicInteger,
    val legacyCalls: AtomicInteger,
    val queue: PixelStartQueue?,
) {
    private val owners = mutableListOf<ReaderImageOwnership.Lease>()
    private val preparations = mutableListOf<ReaderPageImagePreparation>()

    fun lease(kind: ReaderImageOwnerKind = ReaderImageOwnerKind.Preparing) = resources.imageLease(kind).also { owners.add(it) }

    suspend fun prepare(
        owner: ReaderImageOwnership.Lease?,
        probe: suspend (String) -> EpubImageMetadata = { book.probeImageResource(it) },
        read: suspend (String) -> ByteArray? = { book.readResource(it) },
    ): ReaderPageImagePreparation {
        val chapter = book.loadChapter(0)
        return resources.prepareForDisplayBoxes(chapter, prepareChapterStyles(chapter), IntSize(200, 250), owner,
            probeArchive = probe, readArchive = read)
            .also { preparations.add(it) }
    }

    fun drafts(prepared: ReaderPageImagePreparation, name: String? = null): List<ReaderPage> {
        val pages = ownershipDrafts(book, prepared)
        return if (name == null) pages else pages.filter { page -> page.images.any { it.resourcePath?.endsWith(name) == true } }
            .also { assertTrue(it.isNotEmpty(), "缺少 $name 的真实分页批次") }
    }

    suspend fun bind(prepared: ReaderPageImagePreparation, name: String? = null): List<ReaderPage> =
        assertNotNull(prepared.displayBoxes).bind(drafts(prepared, name), 1f)

    suspend fun underGate(block: () -> Unit) {
        val field = ReaderImageResources::class.java.getDeclaredField("gate").apply { isAccessible = true }
        (field.get(resources) as Mutex).withLock { block() }
    }

    fun release() {
        preparations.forEach { it.displayBoxes?.clear() }
        owners.forEach { it.close() }
    }
}

private fun withPixelResources(
    spec: DisplayBoxBookSpec = ownershipSpec(),
    limit: Long = 64L * 1024 * 1024,
    extra: Map<String, ByteArray> = emptyMap(),
    queued: Boolean = false,
    planner: ((ByteArray, Int?) -> ReaderImageDecodePlan?)? = ::fakePixelPlan,
    legacyDecode: (ByteArray) -> ImageBitmap? = ::decodeDisplayBoxOriginal,
    encodedLimit: Long = 64L * 1024 * 1024,
    test: suspend CoroutineScope.(PixelFixture) -> Unit,
) {
    val entries = displayBoxEntries(spec) + mapOf("OPS/second.png" to spec.picture, "OPS/third.png" to spec.picture) + extra
    withEpubBook(entries) { book ->
        runBlocking {
            val directory = displayBoxCacheDirectory()
            val plans = AtomicInteger()
            val decodes = AtomicInteger()
            val legacyCalls = AtomicInteger()
            val resources = ReaderImageResources(directory, { bytes -> legacyCalls.incrementAndGet(); legacyDecode(bytes) },
                policy = ReaderImagePolicy(maxEncodedImageBytes = encodedLimit, maxEstimatedPixelBytes = limit),
                sampleImage = { bytes, width -> legacyCalls.incrementAndGet(); sampleDisplayBoxBitmap(bytes, width) },
                planImageDecode = planner?.let { makePlan -> { bytes, width ->
                    plans.incrementAndGet()
                    makePlan(bytes, width)?.let { plan -> object : ReaderImageDecodePlan by plan {
                        override fun decode(bytes: ByteArray): ImageBitmap? {
                            decodes.incrementAndGet()
                            return plan.decode(bytes)
                        }
                    } }
                } })
            val queue = if (queued) PixelStartQueue().also { dispatcher ->
                val field = ReaderImageResources::class.java.getDeclaredField("scope").apply { isAccessible = true }
                val original = field.get(resources) as CoroutineScope
                field.set(resources, CoroutineScope(original.coroutineContext + dispatcher))
                assertSame(original.coroutineContext[Job], (field.get(resources) as CoroutineScope).coroutineContext[Job])
            } else null
            val fixture = PixelFixture(book, resources, plans, decodes, legacyCalls, queue)
            try { test(fixture) }
            finally {
                fixture.release(); resources.close()
                try {
                    val closing = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { resources.awaitClosed() } }
                    if (queue != null) queue.pumpUntil(closing)
                    withTimeout(5_000) { closing.await() }
                    assertEquals(0, resources.imageUsage.tasks)
                    assertEquals(0, resources.imageUsage.bitmapCount)
                    assertTrue(resources.imageUsage.owners.isEmpty())
                } finally { removeDisplayBoxCache(directory) }
            }
        }
    }
}

private suspend fun awaitPixelTasks(resources: ReaderImageResources) = withTimeout(5_000) {
    while (resources.imageUsage.tasks != 0) delay(1)
}

private fun assertPixelGeometry(expected: List<ReaderPage>, actual: List<ReaderPage>) {
    assertEquals(expected.size, actual.size)
    for ((before, after) in expected.zip(actual)) {
        assertEquals(before.sourceText, after.sourceText)
        assertEquals(before.firstOffset to before.endOffset, after.firstOffset to after.endOffset)
        assertEquals(before.firstCfi to before.endCfi, after.firstCfi to after.endCfi)
        assertEquals(before.lines.map { it.rect }, after.lines.map { it.rect })
        assertEquals(before.lines.map { it.sourceRuns }, after.lines.map { it.sourceRuns })
        assertEquals(before.images.map { it.copy(bitmap = null) }, after.images.map { it.copy(bitmap = null) })
    }
}

/** 与既有未首恢复夹具相同，只替换资源 dispatcher，不改 Job、flight 或预算状态。 */
private class PixelStartQueue : CoroutineDispatcher() {
    private data class Entry(val job: Job, val block: Runnable)
    private val entries = ConcurrentLinkedQueue<Entry>()
    private val signals = Channel<Unit>(Channel.UNLIMITED)
    val size: Int get() = entries.size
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
