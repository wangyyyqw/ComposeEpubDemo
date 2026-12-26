package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.library.BookEntry
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 桌面 Skia 使用真实图片，其余计划只验证接线和所有权，不代表 Android codec 实测。 */
class BookshelfCoverResourcesTest {
    @Test
    fun Skia封面按解码峰值准入且换库后能复用额度() = runBlocking {
        val stream = ByteArrayOutputStream()
        ImageIO.write(BufferedImage(1200, 1800, BufferedImage.TYPE_INT_RGB), "jpeg", stream)
        val bytes = stream.toByteArray()
        val thumbnail = 512L * 768 * 4
        val limit = 1200L * 1800 * 4 + thumbnail
        val pool = BookshelfCoverResources(::planSkiaCover, BookshelfCoverPolicy(maxEstimatedPixelBytes = limit))
        try {
            for (id in listOf("旧库", "新库")) {
                val owner = pool.openLibrary()
                val books = listOf(coverEntry("损坏"), coverEntry(id), coverEntry("超额"))
                pool.refresh(owner, books, { if (it.id == "损坏") byteArrayOf(1) else bytes }) { covers ->
                    assertEquals(setOf(id), covers.keys)
                    val cover = covers.getValue(id)
                    assertEquals(IntSize(512, 768), IntSize(cover.width, cover.height))
                }
                assertEquals(thumbnail, pool.usage.estimatedBitmapBytes)
                assertEquals(0, pool.usage.tasks)
                owner.close()
                assertEquals(0L, pool.usage.estimatedBitmapBytes)
            }
        } finally { closeCoverPool(pool) }
    }

    @Test
    fun `默认双轴fit保留比例且小图不放大`() = runBlocking {
        val examples = listOf(IntSize(1000, 3000) to IntSize(256, 768),
            IntSize(3000, 1000) to IntSize(512, 171), IntSize(12, 8) to IntSize(12, 8))
        for ((source, expected) in examples) {
            withCoverFixture(CoverFixture(source, BookshelfCoverPolicy())) { f ->
                f.refresh()
                val image = assertNotNull(f.published["甲"])
                assertEquals(expected, IntSize(image.width, image.height))
                assertEquals(1, f.decodes.get())
                assertEquals(expected.width.toLong() * expected.height * 4, f.pool.usage.estimatedBitmapBytes)
                assertEquals(0, f.pool.usage.tasks)
            }
        }
    }

    @Test
    fun `极长图不能容纳一个像素宽时拒绝且边界长图仍可用`() = runBlocking {
        for ((height, accepted) in listOf(769 to false, 768 to true)) {
            withCoverFixture(CoverFixture(IntSize(1, height), BookshelfCoverPolicy())) { f ->
                f.refresh()
                assertEquals(accepted, f.published.isNotEmpty())
                assertEquals(if (accepted) 1 else 0, f.decodes.get())
                assertEquals(0, f.pool.usage.tasks)
            }
        }
    }

    @Test
    fun `坏bounds输出报价及二次计划不一致均不调用像素decoder`() = runBlocking {
        for (bad in listOf("源尺寸", "输出", "低报价", "高报价", "二次源尺寸", "无计划", "异常")) {
            val decodes = AtomicInteger()
            val pool = BookshelfCoverResources({ _, width ->
                val valid = assertNotNull(testCoverPlan(IntSize(100, 300), width) { size ->
                    decodes.incrementAndGet(); ImageBitmap(size.width, size.height)
                })
                when (bad) {
                    "源尺寸" -> valid.copy(sourceSize = IntSize(0, 300))
                    "输出" -> valid.copy(outputSize = IntSize(1, 1))
                    "低报价" -> valid.copy(peakEstimatedPixelBytes = valid.peakEstimatedPixelBytes - 1)
                    "高报价" -> valid.copy(peakEstimatedPixelBytes = valid.peakEstimatedPixelBytes + 1)
                    "二次源尺寸" -> if (width == 60) valid else valid.copy(sourceSize = IntSize(101, 300))
                    "无计划" -> null
                    else -> error("模拟计划失败")
                }
            }, smallCoverPolicy())
            try {
                pool.refresh(pool.openLibrary(), listOf(coverEntry("甲")), { byteArrayOf(1) }) {
                    assertTrue(it.isEmpty(), bad)
                }
                assertEquals(0, decodes.get(), bad)
                assertEquals(0, pool.usage.bitmapCount, bad)
                assertEquals(0, pool.usage.tasks, bad)
            } finally { closeCoverPool(pool) }
        }
    }

    @Test
    fun `47999拒绝48000允许且完成保留9600而非归零`() = runBlocking {
        for (limit in listOf(47_999L, 48_000L)) {
            withCoverFixture(CoverFixture(policy = smallCoverPolicy(limit))) { f ->
                f.refresh()
                assertEquals(if (limit == 48_000L) 1 else 0, f.decodes.get())
                assertEquals(if (limit == 48_000L) 9_600L else 0L, f.pool.usage.estimatedBitmapBytes)
                assertEquals(0, f.pool.usage.tasks)
            }
        }
    }

    @Test
    fun `已发布小图累积同引用复用且移除提交后可重试`() = runBlocking {
        withCoverFixture(CoverFixture(policy = smallCoverPolicy(57_600))) { f ->
            val books = listOf("甲", "乙", "丙").map(::coverEntry)
            f.refresh(books)
            val first = f.published
            assertEquals(setOf("甲", "乙"), first.keys)
            assertEquals(19_200L, f.pool.usage.estimatedBitmapBytes)
            f.refresh(books)
            assertSame(first["甲"], f.published["甲"])
            assertSame(first["乙"], f.published["乙"])
            assertEquals(2, f.decodes.get())
            f.refresh(books.drop(1))
            assertEquals(setOf("乙"), f.published.keys, "旧 map 交付前不能先还甲的额度")
            assertEquals(9_600L, f.pool.usage.estimatedBitmapBytes)
            f.refresh(books.drop(1))
            assertEquals(setOf("乙", "丙"), f.published.keys)
            assertSame(first["乙"], f.published["乙"])
            assertEquals(3, f.decodes.get())
        }
    }

    @Test
    fun `成功刷新不重复读取且publish回调用方线程异常回滚新分配`() = runBlocking {
        withCoverFixture(CoverFixture(policy = smallCoverPolicy(57_600))) { f ->
            f.refresh()
            val initialBitmap = f.published["甲"]
            f.refresh()
            val first = f.published
            assertEquals(1, f.reads.get())
            assertSame(initialBitmap, first["甲"])
            val caller = Thread.currentThread().id
            assertFailsWith<IllegalStateException> {
                f.pool.refresh(f.owner, listOf(coverEntry("甲"), coverEntry("乙")), {
                    f.bytes
                }) {
                    assertEquals(caller, Thread.currentThread().id)
                    error("模拟发布失败")
                }
            }
            assertSame(first, f.published)
            assertEquals(9_600L, f.pool.usage.estimatedBitmapBytes)
            assertEquals(1, f.pool.usage.bitmapCount)
            f.refresh(listOf(coverEntry("甲"), coverEntry("乙")))
            assertSame(first["甲"], f.published["甲"])
            assertEquals(setOf("甲", "乙"), f.published.keys)
        }
    }

    @Test
    fun `错误bitmap尺寸不发布且不留预留`() = runBlocking {
        withCoverFixture(CoverFixture(decode = { ImageBitmap(1, 1) })) { f ->
            f.refresh()
            assertTrue(f.published.isEmpty())
            assertEquals(1, f.decodes.get())
            assertEquals(0, f.pool.usage.tasks)
            assertEquals(0L, f.pool.usage.estimatedBitmapBytes)
        }
    }

    @Test
    fun `原operation停止时收尾只对账旧封面并丢弃本轮已解码未发布结果`() = runBlocking {
        val f = CoverFixture(policy = smallCoverPolicy(57_600))
        val allowed = AtomicBoolean(true)
        val owner = f.pool.openLibrary { allowed.get() }
        var published = emptyMap<String, ImageBitmap>()
        try {
            f.pool.refresh(owner, listOf(coverEntry("甲")), { f.bytes }) { published = it }
            val first = published
            f.pool.refresh(owner, listOf("甲", "乙", "丙").map(::coverEntry), {
                if (it.id == "丙") allowed.set(false)
                f.bytes
            }) { published = it }
            assertEquals(setOf("甲"), published.keys)
            assertSame(first["甲"], published["甲"])
            assertEquals(2, f.decodes.get(), "乙已解码但取消收尾不能将其发布")
            assertEquals(9_600L, f.pool.usage.estimatedBitmapBytes)
            assertEquals(0, f.pool.usage.tasks)
        } finally { closeCoverPool(f.pool) }
    }

    @Test
    fun `已准入但尚未decode取消不调用decoder也不留租约`() = runBlocking {
        val f = CoverFixture()
        lateinit var request: Job
        val owner = f.pool.openLibrary {
            if (f.pool.usage.tasks > 0) request.cancel()
            true
        }
        try {
            request = launch(start = CoroutineStart.LAZY) {
                f.pool.refresh(owner, listOf(coverEntry("甲")), { f.bytes }) { error("取消后不能发布") }
            }
            request.start()
            withTimeout(5_000) { request.join() }
            assertTrue(request.isCancelled)
            assertEquals(0, f.decodes.get())
            assertEquals(0, f.pool.usage.tasks)
            assertEquals(0, f.pool.usage.bitmapCount)
        } finally { closeCoverPool(f.pool) }
    }

    @Test
    fun `同步decode返回时已取消的合法结果不发布且待交付租约归还`() = runBlocking {
        lateinit var request: Job
        val calls = AtomicInteger()
        withCoverFixture(CoverFixture(policy = smallCoverPolicy(57_600), decode = { size ->
            if (calls.incrementAndGet() == 2) request.cancel()
            ImageBitmap(size.width, size.height)
        })) { f ->
            f.refresh()
            val first = f.published
            request = launch(start = CoroutineStart.LAZY) { f.refresh(listOf(coverEntry("甲"), coverEntry("乙"))) }
            request.start()
            withTimeout(5_000) { request.join() }
            assertTrue(request.isCancelled)
            assertSame(first, f.published)
            assertSame(first["甲"], f.published["甲"])
            assertEquals(2, f.decodes.get())
            assertEquals(0, f.pool.usage.tasks)
            assertEquals(9_600L, f.pool.usage.estimatedBitmapBytes)
        }
    }

    @Test
    fun `关闭不等待同步decoder且awaitClosed直到真实退出才完成`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val f = CoverFixture(decode = { size ->
            entered.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS)) { "测试未释放同步封面解码" }
            ImageBitmap(size.width, size.height)
        })
        val request = launch { f.refresh() }
        try {
            withTimeout(5_000) { entered.await() }
            request.cancel()
            f.owner.close()
            f.pool.close()
            assertEquals(1, f.pool.usage.tasks, "cancel/close 已返回，但同步 callback 尚未返回")
            assertEquals(1, f.pool.usage.retiringTasks)
            val drained = async(start = CoroutineStart.UNDISPATCHED) { f.pool.awaitClosed() }
            assertFalse(drained.isCompleted)
            assertTrue(f.published.isEmpty())
            release.countDown()
            withTimeout(5_000) { request.join(); drained.await() }
            assertEquals(0, f.pool.usage.tasks)
            assertEquals(0, f.pool.usage.bitmapCount)
        } finally {
            release.countDown()
            withTimeout(5_000) { request.cancelAndJoin() }
            closeCoverPool(f.pool)
        }
    }
}

private class CoverFixture(
    source: IntSize = IntSize(120, 80),
    policy: BookshelfCoverPolicy = smallCoverPolicy(),
    decode: (IntSize) -> ImageBitmap? = { ImageBitmap(it.width, it.height) },
) {
    val bytes = byteArrayOf(1, 2, 3)
    val reads = AtomicInteger()
    val decodes = AtomicInteger()
    val pool = BookshelfCoverResources({ original, width ->
        assertSame(bytes, original)
        testCoverPlan(source, width) { size -> decodes.incrementAndGet(); decode(size) }
    }, policy)
    val owner = pool.openLibrary()
    var published = emptyMap<String, ImageBitmap>()

    suspend fun refresh(books: List<BookEntry> = listOf(coverEntry("甲"))) {
        pool.refresh(owner, books, { reads.incrementAndGet(); bytes }) { published = it }
    }
}

private data class CoverTestPlan(
    override val sourceSize: IntSize,
    override val outputSize: IntSize,
    override val peakEstimatedPixelBytes: Long,
    private val render: (IntSize) -> ImageBitmap?,
) : ReaderImageDecodePlan {
    override fun decode(bytes: ByteArray): ImageBitmap? = render(outputSize)
}

private fun testCoverPlan(source: IntSize, width: Int?, decode: (IntSize) -> ImageBitmap?): CoverTestPlan? {
    val request = readerImageDecodeRequest(source, width) ?: return null
    return CoverTestPlan(source, request.outputSize, request.peakEstimatedPixelBytes, decode)
}

private fun coverEntry(id: String) = BookEntry(id, id, "作者", true)

private fun smallCoverPolicy(limit: Long = 48_000) = BookshelfCoverPolicy(IntSize(60, 40), limit)

private suspend fun closeCoverPool(pool: BookshelfCoverResources) {
    pool.close()
    withTimeout(5_000) { pool.awaitClosed() }
}

private suspend fun CoroutineScope.withCoverFixture(fixture: CoverFixture, test: suspend (CoverFixture) -> Unit) {
    try { test(fixture) } finally { closeCoverPool(fixture.pool) }
}
