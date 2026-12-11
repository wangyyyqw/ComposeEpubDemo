package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapterWithImageMetadata
import dev.composeepub.demo.layout.withImages
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ReaderDisplayBoxResourcesTest {
    @Test
    fun `真实缺图的displayBox准备与布局保留键内字符且裁外侧空白`() {
        val raw = "  /Wrong\\Missing%20Card.PNG?rev=1#part  "
        val expected = raw.trim()
        withDisplayBoxBook(DisplayBoxBookSpec("<p>前文</p><img src='$raw'/><p>后文</p>")) { book ->
            val directory = displayBoxCacheDirectory()
            val resources = ReaderImageResources(directory, { error("缺图不应解码") },
                sampleImage = { _, _ -> error("缺图不应采样") })
            var prepared: ReaderPageImagePreparation? = null
            try {
                val probes = mutableListOf<String>()
                val chapter = book.loadChapter(0)
                val result = resources.prepareForDisplayBoxes(chapter, prepareChapterStyles(chapter), IntSize(200, 250),
                    probeArchive = { probes += it; book.probeImageResource(it) }) { book.readResource(it) }
                prepared = result
                assertEquals(listOf(expected), probes)
                assertEquals(setOf(expected), result.images.metadata.keys)
                assertTrue(result.images.bitmaps.isEmpty())
                val pages = layoutDisplayBoxResources(book, result)
                assertEquals(expected, pages.flatMap { it.images }.single().resourcePath)
            } finally { prepared?.displayBoxes?.clear(); resources.close(); removeDisplayBoxCache(directory) }
        }
    }

    @Test
    fun `同源有效内容不向零宽非有限内容绑定位图`() {
        val targets = CopyOnWriteArrayList<Int>()
        withOwnershipResources(ownershipSpec(), sample = { bytes, width ->
            targets += width
            sampleDisplayBoxBitmap(bytes, width)
        }) { book, resources ->
            val prepared = ownershipPreparation(book, resources, null)
            try {
                val draft = ownershipDrafts(book, prepared).single { it.images.isNotEmpty() }
                val image = draft.images.single()
                val content = image.contentRect
                for (right in listOf(content.left, Float.NaN, Float.POSITIVE_INFINITY)) {
                    val invalid = image.copy(drawRect = Rect(content.left, content.top, right, content.bottom))
                    val before = draft.withImages(listOf(image, invalid))
                    val after = assertNotNull(prepared.displayBoxes).bind(listOf(before), 1f).single()
                    assertEquals(200f, invalid.rect.width)
                    assertEquals(60, assertNotNull(after.images.first().bitmap).width)
                    assertSame(invalid, after.images.last(), "有效同源已解码也不能绕过内容框绑定校验")
                    assertDisplayBoxCopyFields(before, after)
                }
                assertEquals(listOf(60), targets.toList())
            } finally { prepared.displayBoxes?.clear() }
        }
    }

    @Test
    fun `内容有效时采样绑定不受零宽布局框误拒绝`() {
        val targets = CopyOnWriteArrayList<Int>()
        withOwnershipResources(ownershipSpec(), sample = { bytes, width ->
            targets += width
            sampleDisplayBoxBitmap(bytes, width)
        }) { book, resources ->
            val prepared = ownershipPreparation(book, resources, null)
            try {
                val draft = ownershipDrafts(book, prepared).single { it.images.isNotEmpty() }
                val image = draft.images.single()
                val layout = image.rect
                val placed = image.copy(rect = Rect(layout.left, layout.top, layout.left, layout.bottom),
                    drawRect = image.contentRect)
                val before = draft.withImages(listOf(placed))
                val after = assertNotNull(prepared.displayBoxes).bind(listOf(before), 1f).single()
                assertEquals(listOf(60), targets.toList())
                assertEquals(60, assertNotNull(after.images.single().bitmap).width)
                assertDisplayBoxCopyFields(before, after)
            } finally { prepared.displayBoxes?.clear() }
        }
    }

    @Test
    fun `Archive别名正文背景边框只读一次原字节且绑定保留全部页面字段`() =
        withDisplayBoxBook(DisplayBoxBookSpec(
            "<p><ruby>前<rt>qian</rt></ruby>文</p><img src='picture.png' style='display:block;width:30px'/>" +
                "<table><tr><td>表格正文</td></tr></table><p>后文</p>",
            bodyStyle = "background-image:url('PICTURE.PNG');border:6px solid;border-image:url('picture.png') 12 repeat",
        )) { book ->
            val directory = displayBoxCacheDirectory()
            val reads = CopyOnWriteArrayList<String>()
            val originalBytes = AtomicReference<ByteArray>()
            val resources = ReaderImageResources(directory, { bytes ->
                originalBytes.set(bytes); decodeDisplayBoxOriginal(bytes)
            }, sampleImage = { bytes, width ->
                assertSame(originalBytes.get(), bytes)
                sampleDisplayBoxBitmap(bytes, width)
            })
            var prepared: ReaderPageImagePreparation? = null
            try {
                val result = prepareDisplayBoxResources(book, resources) { reads += it }
                prepared = result
                assertEquals(listOf("OPS/picture.png"), reads.toList())
                val original = assertNotNull(result.images.bitmaps["OPS/picture.png"])
                assertEquals(setOf("OPS/picture.png"), result.images.bitmaps.keys)
                val drafts = layoutDisplayBoxResources(book, result)
                val pages = assertNotNull(result.displayBoxes).bind(drafts, 1f)
                val before = drafts.single { it.images.isNotEmpty() }
                val after = pages.single { it.images.isNotEmpty() }
                assertSame(original, before.authorPageBackgroundImage?.bitmap)
                val borderImages = before.borders.mapNotNull { it.borderImage }
                assertTrue(borderImages.isNotEmpty())
                assertEquals(listOf("OPS/picture.png"), borderImages.map { it.spec.url }.distinct())
                assertTrue(borderImages.all { it.bitmap === original })
                assertSame(original, before.images.single().bitmap, "不能原地修改已构造的页面")
                assertNotSame(before, after)
                assertEquals(30, assertNotNull(after.images.single().bitmap).width)
                assertNotSame(original, after.images.single().bitmap)
                assertDisplayBoxCopyFields(before, after)
                assertEquals(listOf("OPS/picture.png"), reads.toList(), "封页绑定不再读取ZIP")
                val a = paintDisplayBoxPage(before)
                val b = paintDisplayBoxPage(after)
                assertEquals(a.getRGB(90, 50), b.getRGB(90, 50), "自然瓦片像素不因正文小图而变化")
            } finally { prepared?.displayBoxes?.clear(); resources.close(); removeDisplayBoxCache(directory) }
        }

    @Test
    fun `同源同目标在途共享且取消一个准备不误杀另一个等待者`() = withDisplayBoxBook(DisplayBoxBookSpec(
        "<p>前文</p><img src='picture.png' width='60'/><p>后文</p>",
    )) { book ->
        val directory = displayBoxCacheDirectory()
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val resources = ReaderImageResources(directory, ::decodeDisplayBoxOriginal, sampleImage = { bytes, width ->
            calls.incrementAndGet()
            started.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS))
            sampleDisplayBoxBitmap(bytes, width)
        })
        var one: ReaderPageImagePreparation? = null
        var two: ReaderPageImagePreparation? = null
        try {
            val first = prepareDisplayBoxResources(book, resources).also { one = it }
            val second = prepareDisplayBoxResources(book, resources).also { two = it }
            val firstPages = layoutDisplayBoxResources(book, first)
            val secondPages = layoutDisplayBoxResources(book, second)
            val firstBinding = assertNotNull(first.displayBoxes)
            val secondBinding = assertNotNull(second.displayBoxes)
            val abandoned = async(start = CoroutineStart.UNDISPATCHED) { firstBinding.bind(firstPages, 1f) }
            withTimeout(5_000) { started.await() }
            val survivor = async(start = CoroutineStart.UNDISPATCHED) { secondBinding.bind(secondPages, 1f) }
            try {
                assertFalse(survivor.isCompleted)
                abandoned.cancelAndJoin()
                release.countDown()
                val pages = withTimeout(5_000) { survivor.await() }
                assertTrue(abandoned.isCancelled)
                assertEquals(1, calls.get())
                assertEquals(60, assertNotNull(displayBoxImages(pages).single().bitmap).width)
            } finally { release.countDown(); abandoned.cancelAndJoin(); survivor.cancelAndJoin() }
        } finally {
            release.countDown(); one?.displayBoxes?.clear(); two?.displayBoxes?.clear()
            resources.close(); removeDisplayBoxCache(directory)
        }
    }

    @Test
    fun `旧Original在途不会冒充新Body目标宽也不会阻塞新采样`() = withDisplayBoxBook(DisplayBoxBookSpec(
        "<p>前文</p><img src='picture.png' width='60'/><p>后文</p>",
    )) { book ->
        val directory = displayBoxCacheDirectory()
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val resources = ReaderImageResources(directory, { bytes ->
            started.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS))
            decodeDisplayBoxOriginal(bytes)
        }, sampleImage = ::sampleDisplayBoxBitmap)
        var prepared: ReaderPageImagePreparation? = null
        try {
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter)
            val legacy = async(start = CoroutineStart.UNDISPATCHED) {
                resources.prepare(chapter.path, styled) { book.readResource(it) }
            }
            try {
                withTimeout(5_000) { started.await() }
                val result = prepareDisplayBoxResources(book, resources).also { prepared = it }
                val pages = assertNotNull(result.displayBoxes).bind(layoutDisplayBoxResources(book, result), 1f)
                assertEquals(1L, release.count)
                assertEquals(60, assertNotNull(displayBoxImages(pages).single().bitmap).width)
                release.countDown()
                assertEquals(120, assertNotNull(withTimeout(5_000) { legacy.await() }["OPS/picture.png"]).width)
            } finally { release.countDown(); legacy.cancelAndJoin() }
        } finally { release.countDown(); prepared?.displayBoxes?.clear(); resources.close(); removeDisplayBoxCache(directory) }
    }
}

private suspend fun prepareDisplayBoxResources(
    book: EpubBook,
    resources: ReaderImageResources,
    onRead: (String) -> Unit = {},
): ReaderPageImagePreparation {
    val chapter = book.loadChapter(0)
    return resources.prepareForDisplayBoxes(chapter, prepareChapterStyles(chapter), IntSize(200, 250),
        probeArchive = { book.probeImageResource(it) }) { path -> onRead(path); book.readResource(path) }
}

private fun layoutDisplayBoxResources(book: EpubBook, prepared: ReaderPageImagePreparation): List<ReaderPage> {
    val chapter = book.loadChapter(0)
    val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    return paginateChapterWithImageMetadata(chapter, prepareChapterStyles(chapter).root, 200, 250, measurer,
        checkCancellation = {}, imageMetadataFor = prepared.images.metadata::get,
        fullscreenVariant = prepared.images.fullscreenVariant, imageFor = prepared.images.bitmaps::get)
}

private fun assertDisplayBoxCopyFields(before: ReaderPage, after: ReaderPage) {
    assertEquals(before.spineIndex, after.spineIndex)
    assertEquals(before.chapterPath, after.chapterPath)
    assertEquals(before.viewportWidth to before.viewportHeight, after.viewportWidth to after.viewportHeight)
    assertEquals(before.firstOffset to before.endOffset, after.firstOffset to after.endOffset)
    assertEquals(before.sourceText, after.sourceText)
    assertEquals(before.firstCfi to before.endCfi, after.firstCfi to after.endCfi)
    assertEquals(before.images.map { it.copy(bitmap = null) }, after.images.map { it.copy(bitmap = null) })
    assertSame(before.lines, after.lines)
    assertSame(before.backgrounds, after.backgrounds)
    assertSame(before.textSlices, after.textSlices)
    assertSame(before.borders, after.borders)
    assertEquals(before.authorPageBackground, after.authorPageBackground)
    assertSame(before.authorPageGradient, after.authorPageGradient)
    assertSame(before.authorPageBackgroundImage, after.authorPageBackgroundImage)
    assertSame(before.rubies, after.rubies)
    assertSame(before.tableLines, after.tableLines)
    assertSame(before.paintGroups, after.paintGroups)
    assertEquals(before.authorPageOpacity, after.authorPageOpacity)
    assertSame(before.galleries, after.galleries)
}
