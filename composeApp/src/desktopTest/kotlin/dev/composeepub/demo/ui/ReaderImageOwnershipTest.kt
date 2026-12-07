package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapterWithImageMetadata
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 资源与状态行为探针；RememberObserver测试不代替Android真实Compose消费者验收。 */
class ReaderImageOwnershipTest {
    @Test
    fun `原图小图精确目标隔离且完成态只活到最后所有者`() {
        val originals = AtomicInteger()
        val samples = AtomicInteger()
        withOwnershipResources(DisplayBoxBookSpec("<p>前文</p><img src='picture.png' width='30'/><p>后文</p>",
            bodyStyle = "background-image:url('PICTURE.PNG');border:6px solid;border-image:url(picture.png) 12 repeat"),
            decode = { originals.incrementAndGet(); decodeDisplayBoxOriginal(it) },
            sample = { b, w -> samples.incrementAndGet(); sampleDisplayBoxBitmap(b, w) }) { book, resources ->
            val one = resources.imageLease(ReaderImageOwnerKind.Preparing)
            val two = resources.imageLease(ReaderImageOwnerKind.Preparing)
            val chapter = resources.imageLease(ReaderImageOwnerKind.Chapter)
            try {
                val first = ownershipPreparation(book, resources, one)
                val pages = ownershipBind(book, first)
                chapter.retain(pages)
                val original = assertNotNull(pages.first().authorPageBackgroundImage).bitmap
                val small = assertNotNull(pages.flatMap { it.images }.single().bitmap)
                assertNotSame(original, small)
                assertEquals(30, small.width)
                first.displayBoxes?.clear()
                one.close()
                val second = ownershipPreparation(book, resources, two)
                val again = ownershipBind(book, second)
                assertSame(original, again.first().authorPageBackgroundImage?.bitmap)
                assertSame(small, again.flatMap { it.images }.single().bitmap)
                val wider = assertNotNull(second.displayBoxes).bind(ownershipDrafts(book, second), 2f)
                assertEquals(60, wider.flatMap { it.images }.single().bitmap?.width)
                assertEquals(1, originals.get())
                assertEquals(2, samples.get())
                two.close()
                assertEquals(2, resources.imageUsage.bitmapCount, "章节仍持有原图与30px正文")
                chapter.close()
                assertEquals(0, resources.imageUsage.variants)
                assertEquals(0, resources.imageUsage.bitmapCount)
            } finally { one.close(); two.close(); chapter.close() }
        }
    }

    @Test
    fun `没有owner的旧API不常驻完成态位图`() {
        val calls = AtomicInteger()
        withOwnershipResources(ownershipSpec(), sample = { b, w ->
            calls.incrementAndGet(); sampleDisplayBoxBitmap(b, w)
        }) { book, resources ->
            repeat(2) {
                val prepared = ownershipPreparation(book, resources, null)
                ownershipBind(book, prepared)
                prepared.displayBoxes?.clear()
            }
            assertEquals(2, calls.get())
            assertEquals(0, resources.imageUsage.variants)
            assertTrue(resources.imageUsage.owners.isEmpty())
        }
    }

    @Test
    fun `仅有自然背景装饰也使用规范Archive的活跃原图共享`() {
        val calls = AtomicInteger()
        withOwnershipResources(DisplayBoxBookSpec("<p>只有文字正文</p>", bodyStyle = "background-image:url(PICTURE.PNG)"),
            decode = { calls.incrementAndGet(); decodeDisplayBoxOriginal(it) }) { book, resources ->
            val one = resources.imageLease(ReaderImageOwnerKind.Preparing)
            val two = resources.imageLease(ReaderImageOwnerKind.Preparing)
            try {
                val first = ownershipBind(book, ownershipPreparation(book, resources, one)).single()
                val second = ownershipBind(book, ownershipPreparation(book, resources, two)).single()
                assertSame(first.authorPageBackgroundImage?.bitmap, second.authorPageBackgroundImage?.bitmap)
                assertEquals(1, calls.get())
                one.close()
                assertEquals(1, resources.imageUsage.variants)
            } finally { one.close(); two.close() }
            assertEquals(0, resources.imageUsage.variants)
        }
    }

    @Test
    fun `旧无owner原图请求不能覆盖仍活跃的所有者完成态`() {
        val calls = AtomicInteger()
        withOwnershipResources(DisplayBoxBookSpec("<p>正文</p>", bodyStyle = "background-image:url(picture.png)"),
            decode = { calls.incrementAndGet(); decodeDisplayBoxOriginal(it) }) { book, resources ->
            val one = resources.imageLease(ReaderImageOwnerKind.Preparing)
            val two = resources.imageLease(ReaderImageOwnerKind.Preparing)
            try {
                val first = ownershipBind(book, ownershipPreparation(book, resources, one)).single().authorPageBackgroundImage?.bitmap
                val chapter = book.loadChapter(0)
                val legacy = resources.prepare(chapter.path, prepareChapterStyles(chapter)) { book.readResource(it) }
                assertNotSame(assertNotNull(first), legacy["OPS/picture.png"], "旧API依旧独立解码，不借用完成态")
                val second = ownershipBind(book, ownershipPreparation(book, resources, two)).single().authorPageBackgroundImage?.bitmap
                assertSame(first, second)
                assertEquals(2, calls.get(), "旧结果也不能使活跃池丢失原来的分配")
            } finally { one.close(); two.close() }
        }
    }

    @Test
    fun `同目标在途共享且取消一个所有者不影响另一个`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        try {
            withOwnershipResources(ownershipSpec(), sample = { b, w ->
                calls.incrementAndGet(); started.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS)); sampleDisplayBoxBitmap(b, w)
            }) { book, resources ->
                val one = resources.imageLease(ReaderImageOwnerKind.Preparing)
                val two = resources.imageLease(ReaderImageOwnerKind.Preparing)
                try {
                    val first = ownershipPreparation(book, resources, one)
                    val second = ownershipPreparation(book, resources, two)
                    val abandoned = async(start = CoroutineStart.UNDISPATCHED) { ownershipBind(book, first) }
                    withTimeout(5_000) { started.await() }
                    val survivor = async(start = CoroutineStart.UNDISPATCHED) { ownershipBind(book, second) }
                    try {
                        abandoned.cancelAndJoin(); one.close()
                        assertFalse(survivor.isCompleted)
                        assertEquals(0, resources.imageUsage.retiringTasks)
                        release.countDown()
                        val pages = withTimeout(5_000) { survivor.await() }
                        assertEquals(60, pages.flatMap { it.images }.single().bitmap?.width)
                        assertEquals(1, calls.get())
                        assertEquals(1, resources.imageUsage.bitmapCount)
                    } finally { release.countDown(); abandoned.cancelAndJoin(); survivor.cancelAndJoin() }
                } finally { one.close(); two.close() }
            }
        } finally { release.countDown() }
    }

    @Test
    fun `全部取消后非协作回调仍记retiring且关闭等待真实结束`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        try {
            withOwnershipResources(ownershipSpec(), sample = { b, w ->
                started.complete(Unit); check(release.await(5, TimeUnit.SECONDS)); sampleDisplayBoxBitmap(b, w)
            }) { book, resources ->
                val owner = resources.imageLease(ReaderImageOwnerKind.Preparing)
                val prepared = ownershipPreparation(book, resources, owner)
                val request = async(start = CoroutineStart.UNDISPATCHED) { ownershipBind(book, prepared) }
                try {
                    withTimeout(5_000) { started.await() }
                    request.cancelAndJoin(); owner.close()
                    assertEquals(1, resources.imageUsage.tasks)
                    assertEquals(1, resources.imageUsage.retiringTasks)
                    resources.close()
                    val stopping = async(start = CoroutineStart.UNDISPATCHED) { resources.awaitClosed() }
                    assertFalse(stopping.isCompleted, "cancel不能冒充同步decoder已经停止")
                    release.countDown()
                    withTimeout(5_000) { stopping.await() }
                    assertEquals(0, resources.imageUsage.tasks)
                    assertEquals(0, resources.imageUsage.retiringTasks)
                    assertEquals(0, resources.imageUsage.bitmapCount)
                    assertTrue(resources.imageUsage.owners.isEmpty())
                } finally { release.countDown(); request.cancelAndJoin(); owner.close() }
            }
        } finally { release.countDown() }
    }

    @Test
    fun `新同key等待旧回调停止且旧flight不删除新结果`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        try {
            withOwnershipResources(ownershipSpec(), sample = { b, w ->
                if (calls.incrementAndGet() == 1) {
                    started.complete(Unit); check(release.await(5, TimeUnit.SECONDS))
                }
                sampleDisplayBoxBitmap(b, w)
            }) { book, resources ->
                val old = resources.imageLease(ReaderImageOwnerKind.Preparing)
                val newest = resources.imageLease(ReaderImageOwnerKind.Preparing)
                try {
                    val first = ownershipPreparation(book, resources, old)
                    val abandoned = async(start = CoroutineStart.UNDISPATCHED) { ownershipBind(book, first) }
                    withTimeout(5_000) { started.await() }
                    abandoned.cancelAndJoin(); old.close()
                    val second = ownershipPreparation(book, resources, newest)
                    val replacement = async(start = CoroutineStart.UNDISPATCHED) { ownershipBind(book, second) }
                    try {
                        assertFalse(replacement.isCompleted)
                        assertEquals(1, calls.get())
                        assertEquals(1, resources.imageUsage.retiringTasks)
                        release.countDown()
                        val bitmap = assertNotNull(withTimeout(5_000) { replacement.await() }.flatMap { it.images }.single().bitmap)
                        val third = ownershipPreparation(book, resources, newest)
                        assertSame(bitmap, ownershipBind(book, third).flatMap { it.images }.single().bitmap)
                        assertEquals(2, calls.get())
                        assertEquals(1, resources.imageUsage.variants)
                    } finally { release.countDown(); replacement.cancelAndJoin() }
                } finally { old.close(); newest.close() }
            }
        } finally { release.countDown() }
    }

    @Test
    fun `失败结果不长期负缓存且新准备可以重试`() {
        val calls = AtomicInteger()
        withOwnershipResources(ownershipSpec(), sample = { b, w ->
            if (calls.incrementAndGet() == 1) null else sampleDisplayBoxBitmap(b, w)
        }) { book, resources ->
            val owner = resources.imageLease(ReaderImageOwnerKind.Preparing)
            try {
                val first = ownershipPreparation(book, resources, owner)
                assertNull(ownershipBind(book, first).flatMap { it.images }.single().bitmap)
                assertEquals(0, resources.imageUsage.bitmapCount)
                val second = ownershipPreparation(book, resources, owner)
                assertNotNull(ownershipBind(book, second).flatMap { it.images }.single().bitmap)
                assertEquals(2, calls.get())
            } finally { owner.close() }
        }
    }

    @Test
    fun `呈现租约保护跨章同分配且遗忘与废弃都能幂等归还`() = withOwnershipResources(ownershipSpec()) { book, resources ->
        val preparation = resources.imageLease(ReaderImageOwnerKind.Preparing)
        val prepared = ownershipPreparation(book, resources, preparation)
        val pages = ownershipBind(book, prepared)
        val chapter = resources.imageLease(ReaderImageOwnerKind.Chapter).also { it.retain(pages) }
        val current = resources.imageLease(ReaderImageOwnerKind.Presenting).also { it.retain(pages) }
        val target = resources.imageLease(ReaderImageOwnerKind.Presenting).also { it.retain(pages) }
        preparation.close(); chapter.close()
        assertEquals(1, resources.imageUsage.bitmapCount)
        assertEquals(2, resources.imageUsage.owners[ReaderImageOwnerKind.Presenting])
        current.onForgotten(); current.close()
        assertEquals(1, resources.imageUsage.bitmapCount)
        target.onAbandoned(); target.onForgotten()
        assertEquals(0, resources.imageUsage.bitmapCount)
        assertEquals(0, resources.imageUsage.variants)
    }

    @Test
    fun `同路径同目标不同资源实例保持会话域隔离`() {
        withOwnershipResources(ownershipSpec()) { book, resources ->
            val owner = resources.imageLease(ReaderImageOwnerKind.Preparing)
            try {
                val firstPages = ownershipBind(book, ownershipPreparation(book, resources, owner))
                val first = assertNotNull(firstPages.flatMap { it.images }.single().bitmap)
                val picture = BufferedImage(120, 80, BufferedImage.TYPE_INT_RGB).apply {
                    for (y in 0 until height) for (x in 0 until width) setRGB(x, y, 0xffc93333.toInt())
                }
                val bytes = ByteArrayOutputStream().also { check(ImageIO.write(picture, "png", it)) }.toByteArray()
                withOwnershipResources(ownershipSpec().copy(picture = bytes)) { secondBook, secondResources ->
                    val secondOwner = secondResources.imageLease(ReaderImageOwnerKind.Preparing)
                    try {
                        val pages = ownershipBind(secondBook, ownershipPreparation(secondBook, secondResources, secondOwner))
                        val image = pages.flatMap { it.images }.single()
                        assertNotSame(first, assertNotNull(image.bitmap))
                        val page = pages.single { image in it.images }
                        val secondPixel = paintDisplayBoxPage(page).getRGB(image.contentRect.center.x.toInt(), image.contentRect.center.y.toInt())
                        val old = firstPages.flatMap { it.images }.single()
                        val firstPixel = paintDisplayBoxPage(firstPages.single { old in it.images }).getRGB(old.contentRect.center.x.toInt(), old.contentRect.center.y.toInt())
                        assertEquals(0xffc93333.toInt(), secondPixel)
                        assertNotEquals(firstPixel, secondPixel)
                        assertEquals(1, resources.imageUsage.bitmapCount, "旧书仍活跃，两书域也不得混用")
                    } finally { secondOwner.close() }
                }
            } finally { owner.close() }
        }
    }
}

internal fun ownershipSpec() = DisplayBoxBookSpec("<p>前文</p><img src='picture.png' width='60'/><p>后文</p>")

internal fun withOwnershipResources(
    spec: DisplayBoxBookSpec,
    decode: (ByteArray) -> ImageBitmap? = ::decodeDisplayBoxOriginal,
    sample: (ByteArray, Int) -> ImageBitmap? = ::sampleDisplayBoxBitmap,
    test: suspend CoroutineScope.(EpubBook, ReaderImageResources) -> Unit,
) = withDisplayBoxBook(spec) { book ->
    val directory = displayBoxCacheDirectory()
    val resources = ReaderImageResources(directory, decode, sampleImage = sample)
    try { test(book, resources) }
    finally { resources.close(); resources.awaitClosed(); removeDisplayBoxCache(directory) }
}

internal suspend fun ownershipPreparation(
    book: EpubBook,
    resources: ReaderImageResources,
    owner: ReaderImageOwnership.Lease?,
): ReaderPageImagePreparation {
    val chapter = book.loadChapter(0)
    val styled = prepareChapterStyles(chapter)
    return resources.prepareForDisplayBoxes(chapter, styled, IntSize(200, 250), owner,
        probeArchive = { book.probeImageResource(it) }, readArchive = { book.readResource(it) })
}

internal fun ownershipDrafts(book: EpubBook, prepared: ReaderPageImagePreparation): List<ReaderPage> {
    val chapter = book.loadChapter(0)
    val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    return paginateChapterWithImageMetadata(chapter, prepareChapterStyles(chapter).root, 200, 250, measurer,
        checkCancellation = {}, imageMetadataFor = prepared.images.metadata::get,
        fullscreenVariant = prepared.images.fullscreenVariant, imageFor = prepared.images.bitmaps::get)
}

internal suspend fun ownershipBind(book: EpubBook, prepared: ReaderPageImagePreparation): List<ReaderPage> =
    assertNotNull(prepared.displayBoxes).bind(ownershipDrafts(book, prepared), 1f)
