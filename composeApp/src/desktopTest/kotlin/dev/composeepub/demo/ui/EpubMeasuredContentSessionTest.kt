package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 通过正式EPUB、Session和图片准备器验证实测正文入口，不改变底层视口契约。 */
class EpubMeasuredContentSessionTest {
    @Test
    fun `实测正文分别应用宽高下限且较大正文直接传递`() = withMeasuredSession { _, reader, measurer ->
        for ((requested, effective) in listOf(
            IntSize(100, 100) to IntSize(100, 120),
            IntSize(60, 150) to IntSize(80, 150),
            IntSize(79, 100) to IntSize(80, 120),
            IntSize(200, 250) to IntSize(200, 250),
        )) {
            reader.setEpubContentSize(requested, measurer)
            val pages = awaitDisplayBoxChapter(reader)
            assertTrue(pages.all { IntSize(it.viewportWidth, it.viewportHeight) == effective })
            assertEquals("前文后文", pages.joinToString("") { it.sourceText })
        }
        reader.setViewport(IntSize(100, 100), measurer)
        assertTrue(awaitDisplayBoxChapter(reader).all { it.viewportWidth == 100 && it.viewportHeight == 100 })
    }

    @Test
    fun `零或负正文不准备图片不发布假页且有效正文之后可以恢复`() {
        val targets = CopyOnWriteArrayList<Int>()
        withMeasuredSession(sample = { bytes, width -> targets += width; sampleDisplayBoxBitmap(bytes, width) }) { _, reader, measurer ->
            val version = reader.navigationVersion
            for (size in listOf(IntSize.Zero, IntSize(0, 100), IntSize(100, 0), IntSize(-1, 100), IntSize(100, -1))) {
                reader.setEpubContentSize(size, measurer)
                yield()
                assertNull(reader.currentPage)
                assertFalse(reader.currentChapterPending)
                assertEquals(version, reader.navigationVersion)
                assertTrue(targets.isEmpty())
            }
            reader.setEpubContentSize(IntSize(60, 100), measurer)
            awaitDisplayBoxChapter(reader)
            assertEquals(listOf(80), targets.toList())
            reader.setEpubContentSize(IntSize(100, 0), measurer)
            assertNull(reader.currentPage)
            assertFalse(reader.currentChapterPending)
            reader.setEpubContentSize(IntSize(100, 100), measurer)
            assertTrue(awaitDisplayBoxChapter(reader).all { it.viewportHeight == 120 })
        }
    }

    @Test
    fun `同有效正文不再准备或重排且图片目标使用同一宽高`() {
        val targets = CopyOnWriteArrayList<Int>()
        withMeasuredSession(
            bodyStyle = "height:100vh",
            sample = { bytes, width -> targets += width; sampleDisplayBoxBitmap(bytes, width) },
        ) { book, reader, measurer ->
            reader.setEpubContentSize(IntSize(60, 100), measurer, devicePixelRatio = 2f)
            val pages = awaitDisplayBoxChapter(reader)
            val first = assertNotNull(reader.currentPage)
            val version = reader.navigationVersion
            val image = displayBoxImages(pages).single()
            assertEquals(listOf(160), targets.toList())
            assertEquals(80f, image.contentRect.width)
            assertEquals(60f, image.contentRect.height, "百分比图片高度必须使用归一化后的120px")
            assertEquals(160, assertNotNull(image.bitmap).width)
            assertNotNull(ChapterCfiIndex(book.loadChapter(0)).resolve(assertNotNull(image.cfi)))
            for (size in listOf(IntSize(79, 119), IntSize(80, 120), IntSize(60, 100))) {
                reader.setEpubContentSize(size, measurer, devicePixelRatio = 2f)
                yield()
                assertEquals(version, reader.navigationVersion)
                assertSame(first, reader.currentPage)
                pages.indices.forEach { assertSame(pages[it], reader.pageAt(PageTarget(0, it))) }
                assertEquals(listOf(160), targets.toList())
            }
            reader.setEpubContentSize(IntSize(200, 250), measurer, devicePixelRatio = 2f)
            val larger = awaitDisplayBoxChapter(reader)
            assertTrue(larger.all { it.viewportWidth == 200 && it.viewportHeight == 250 })
            assertEquals(listOf(160, 400), targets.toList())
            val largeImage = displayBoxImages(larger).single()
            assertEquals(200f, largeImage.contentRect.width)
            assertEquals(125f, largeImage.contentRect.height)
            assertEquals(400, assertNotNull(largeImage.bitmap).width)
        }
    }

    @Test
    fun `自动高度正文中的百分比图高随原图比例重排`() = withMeasuredSession { _, reader, measurer ->
        for (size in listOf(IntSize(60, 100), IntSize(200, 250))) {
            reader.setEpubContentSize(size, measurer, devicePixelRatio = 2f)
            val rect = displayBoxImages(awaitDisplayBoxChapter(reader)).single().contentRect
            assertEquals(size.width.coerceAtLeast(80).toFloat(), rect.width)
            assertEquals(rect.width * 2f / 3f, rect.height, 0.001f)
        }
    }

    @Test
    fun `改尺寸取消旧图片请求且仅交付新尺寸并保持原文CFI`() {
        val started = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val block = AtomicBoolean(true)
        val positions = mutableListOf<String>()
        val targets = CopyOnWriteArrayList<Int>()
        try {
            withMeasuredSession(onPositionChanged = positions::add, sample = { bytes, width ->
                targets += width
                val blocked = width == 160 && block.compareAndSet(true, false)
                if (blocked) started.complete(Unit)
                try {
                    if (blocked) check(release.await(5, TimeUnit.SECONDS)) { "旧采样未释放" }
                    sampleDisplayBoxBitmap(bytes, width)
                } finally { if (blocked) finished.complete(Unit) }
            }) { book, reader, measurer ->
                reader.setEpubContentSize(IntSize(100, 100), measurer)
                val original = awaitDisplayBoxChapter(reader)
                val cfi = assertNotNull(displayBoxImages(original).single().cfi)
                reader.restoreCfi(cfi)
                awaitDisplayBoxChapter(reader)
                val saved = positions.toList()
                val initialTargets = targets.size
                reader.setEpubContentSize(IntSize(160, 100), measurer)
                withTimeout(5_000) { started.await() }
                assertNull(reader.currentPage)
                reader.setEpubContentSize(IntSize(200, 250), measurer)
                val newest = awaitDisplayBoxChapter(reader)
                val page = assertNotNull(reader.currentPage)
                val image = displayBoxImages(newest).single()
                assertEquals(1L, release.count, "新尺寸先交付时旧采样仍在阻塞")
                assertTrue(newest.all { it.viewportWidth == 200 && it.viewportHeight == 250 })
                assertEquals(200, assertNotNull(image.bitmap).width)
                assertEquals(original.joinToString("") { it.sourceText }, newest.joinToString("") { it.sourceText })
                assertEquals(cfi, image.cfi)
                assertNotNull(ChapterCfiIndex(book.loadChapter(0)).resolve(cfi))
                assertEquals(cfi, reader.readingCfi)
                assertEquals(saved, positions)
                release.countDown()
                withTimeout(5_000) { finished.await() }
                yield()
                assertSame(page, reader.currentPage)
                assertSame(image.bitmap, displayBoxImages(awaitDisplayBoxChapter(reader)).single().bitmap)
                assertEquals(cfi, reader.readingCfi)
                assertEquals(saved, positions)
                assertEquals(listOf(160, 200), targets.drop(initialTargets))
            }
        } finally { release.countDown() }
    }

    @Test
    fun `分页和连续滚动重排均保持同一原文锚点`() {
        val text = "实测正文重排保留原文位置。".repeat(80)
        for (mode in ReadingLayoutMode.entries) withMeasuredSession(
            body = "<p>$text</p>",
        ) { book, reader, measurer ->
            reader.setReadingLayoutMode(mode)
            reader.setEpubContentSize(IntSize(100, 100), measurer)
            val original = awaitDisplayBoxChapter(reader)
            reader.commit(PageTarget(0, 2))
            val anchor = assertNotNull(reader.readingCfi)
            for (size in listOf(IntSize(60, 100), IntSize(200, 250), IntSize(100, 100))) {
                reader.setEpubContentSize(size, measurer)
                val pages = awaitDisplayBoxChapter(reader)
                assertEquals(text, pages.joinToString("") { it.sourceText })
                assertEquals(original.first().firstOffset, pages.first().firstOffset)
                assertEquals(original.last().endOffset, pages.last().endOffset)
                pages.zipWithNext().forEach { (before, after) -> assertEquals(before.endOffset, after.firstOffset) }
                assertEquals(anchor, reader.readingCfi)
                assertTrue(reader.isCfiOnCurrentPage(anchor))
                assertNotNull(ChapterCfiIndex(book.loadChapter(0)).resolve(anchor))
            }
        }
    }
}

private fun withMeasuredSession(
    body: String = "<p>前文</p><img src='picture.png' style='display:block;width:100%;height:50%'/><p>后文</p>",
    bodyStyle: String = "",
    sample: (ByteArray, Int) -> ImageBitmap? = ::sampleDisplayBoxBitmap,
    onPositionChanged: (String) -> Unit = {},
    test: suspend (EpubBook, ReaderSession, TextMeasurer) -> Unit,
) = withDisplayBoxBook(DisplayBoxBookSpec(body, picture = displayBoxPng(600, 400), bodyStyle = bodyStyle)) { book ->
    val directory = displayBoxCacheDirectory()
    val resources = ReaderImageResources(directory, ::decodeDisplayBoxOriginal, sampleImage = sample)
    try { withDisplayBoxSession(book, resources, onPositionChanged) { reader, measurer -> test(book, reader, measurer) } }
    finally { resources.close(); removeDisplayBoxCache(directory) }
}
