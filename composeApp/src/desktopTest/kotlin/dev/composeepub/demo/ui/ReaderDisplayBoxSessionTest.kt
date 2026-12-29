package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.IntSize
import com.sun.net.httpserver.HttpServer
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.bitmapDestination
import dev.composeepub.demo.layout.paginateChapterWithImageMetadata
import dev.composeepub.demo.layout.withImages
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.boundsForRange
import java.util.Base64
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 正式 Session 的新 API 绿测；和 baseline-red 的旧 API 行为红测分开注入。 */
class ReaderDisplayBoxSessionTest {
    @Test
    fun 追加章尾页面不取消首屏已命中的脚注() {
        val image = CountDownLatch(1)
        val publish = CountDownLatch(1)
        val first = CompletableDeferred<ReaderFootnoteFonts>()
        val spec = DisplayBoxBookSpec(
            "<p style='break-after:page'><a role='doc-noteref' href='#fn'>注</a></p>" +
                "<img src='picture.png' style='display:block;width:60px;height:40px'/>" +
                "<aside id='fn' role='doc-footnote'>首屏注文</aside>",
            picture = displayBoxPng(300, 200),
        )
        withSampledDisplayBoxSession(spec, sample = { bytes, width ->
            check(image.await(5, TimeUnit.SECONDS))
            sampleDisplayBoxBitmap(bytes, width)
        }) { _, reader, measurer -> coroutineScope {
            try {
                reader.setViewport(IntSize(200, 80), measurer)
                withTimeout(5_000) { while (reader.currentPage == null) delay(1) }
                val page = assertNotNull(reader.currentPage)
                assertTrue(reader.currentChapterPending)
                val hit = assertNotNull(reader.hitTestCurrentPage(page.boundsForRange(0, 1).first().center))
                val request = async {
                    reader.prepareFootnoteFromHit(hit, page, 0, reader.navigationVersion) {
                        first.complete(it)
                        check(publish.await(5, TimeUnit.SECONDS))
                    }
                }
                val fonts = withTimeout(5_000) { first.await() }
                try {
                    image.countDown()
                    assertSame(page, awaitDisplayBoxChapter(reader).first())
                    publish.countDown()
                    assertEquals("首屏注文", request.await()?.resolved?.footnote?.displayText)
                } finally { fonts.close() }
            } finally { image.countDown(); publish.countDown() }
        } }
    }

    @Test
    fun `纯文首屏先发布且章尾正文图解码可稍后完成`() {
        val imageStarted = CompletableDeferred<Unit>()
        val firstPage = CompletableDeferred<ReaderPage>()
        val releaseImage = CountDownLatch(1)
        lateinit var activeReader: ReaderSession
        try {
            withSampledDisplayBoxSession(
                DisplayBoxBookSpec(
                    "<p style='break-after:page'>首屏纯文字</p><img src='picture.png' style='display:block;width:60px;height:40px'/><p>章尾文字</p>",
                    picture = displayBoxPng(300, 200),
                ),
                sample = { bytes, width ->
                    imageStarted.complete(Unit)
                    check(releaseImage.await(5, TimeUnit.SECONDS)) { "未释放章尾图片解码闸门" }
                    sampleDisplayBoxBitmap(bytes, width)
                },
                onPositionChanged = {
                    activeReader.currentPage?.let(firstPage::complete)
                },
            ) { book, reader, measurer ->
                activeReader = reader
                val viewport = IntSize(200, 80)
                reader.setViewport(viewport, measurer)
                val first = withTimeout(5_000) { firstPage.await() }
                assertTrue(first.sourceText.contains("首屏纯文字"))
                assertNull(reader.pageAt(PageTarget(0, null)), "正文图完成前不能宣告整章完整")
                withTimeout(5_000) { imageStarted.await() }
                assertSame(first, reader.currentPage)
                assertTrue(reader.currentChapterPending)
                releaseImage.countDown()
                val pages = awaitDisplayBoxChapter(reader)
                assertSame(first, pages.first(), "章尾图交付不应替换已发布的首屏")
                assertDisplayBoxGeometry(referenceDisplayBoxPages(book, measurer, viewport), pages)
                assertTrue(pages.any { page -> page.images.any { it.bitmap != null } })
                assertTrue(pages.joinToString("") { it.sourceText }.contains("章尾文字"))
            }
        } finally {
            releaseImage.countDown()
        }
    }

    @Test
    fun `非视口小数盒宽乘DPR后ceil且实际页面消费采样像素`() {
        val targets = CopyOnWriteArrayList<Int>()
        val originals = AtomicInteger()
        withSampledDisplayBoxSession(DisplayBoxBookSpec(
            "<p>前文</p><img src='picture.png' style='display:block;width:60.25px'/><p>后文</p>",
            picture = displayBoxPng(300, 200),
        ), decode = { originals.incrementAndGet(); decodeDisplayBoxOriginal(it) }, sample = { bytes, width ->
            targets += width
            sampleDisplayBoxBitmap(bytes, width)
        }) { book, reader, measurer ->
            val viewport = IntSize(200, 250)
            reader.setViewport(viewport, measurer, devicePixelRatio = 2f)
            val pages = awaitDisplayBoxChapter(reader)
            val image = displayBoxImages(pages).single()
            val bitmap = assertNotNull(image.bitmap)
            assertEquals(listOf(121), targets.toList())
            assertEquals(IntSize(121, 81), IntSize(bitmap.width, bitmap.height))
            assertEquals(0, originals.get(), "可靠头的纯正文不得先完整解码")
            assertEquals(60.25f, image.contentRect.width)
            assertDisplayBoxGeometry(referenceDisplayBoxPages(book, measurer, viewport), pages)
            val cfi = ChapterCfiIndex(book.loadChapter(0))
            assertEquals(DocumentPoint(assertNotNull(image.domPath), null), cfi.resolve(assertNotNull(image.cfi)))
            val page = pages.single { image in it.images }
            assertSame(bitmap, page.images.single().bitmap)
            val pixels = paintDisplayBoxPage(page)
            assertEquals(0xff386641.toInt(), pixels.getRGB((image.contentRect.left + image.contentRect.width / 4).toInt(), image.contentRect.center.y.toInt()))
            assertEquals(0xff7353a5.toInt(), pixels.getRGB((image.contentRect.left + image.contentRect.width * 3 / 4).toInt(), image.contentRect.center.y.toInt()))
        }
    }

    @Test
    fun `目标超过原宽时封顶且默认DPR一兼容旧调用`() {
        val targets = CopyOnWriteArrayList<Int>()
        withSampledDisplayBoxSession(DisplayBoxBookSpec(
            "<p>前文</p><img src='picture.png' style='display:block;width:60.25px'/><p>后文</p>",
            picture = displayBoxPng(100, 80),
        ), sample = { bytes, width -> targets += width; sampleDisplayBoxBitmap(bytes, width) }) { _, reader, measurer ->
            val viewport = IntSize(200, 250)
            reader.setViewport(viewport, measurer)
            val first = displayBoxImages(awaitDisplayBoxChapter(reader)).single()
            assertEquals(61, assertNotNull(first.bitmap).width)
            val version = reader.navigationVersion
            reader.setViewport(viewport, measurer, devicePixelRatio = 1f)
            assertEquals(version, reader.navigationVersion)
            assertSame(first.bitmap, reader.currentPage?.images?.single()?.bitmap)
            reader.setViewport(viewport, measurer, devicePixelRatio = 3f)
            val second = displayBoxImages(awaitDisplayBoxChapter(reader)).single()
            assertEquals(listOf(61, 100), targets.toList())
            assertEquals(IntSize(100, 80), second.bitmap?.let { IntSize(it.width, it.height) })
            assertEquals(first.copy(bitmap = null), second.copy(bitmap = null))
            assertTrue(reader.navigationVersion > version)
        }
    }

    @Test
    fun `自然尺寸几何仍用metadata而非采样后的像素尺寸`() = withSampledDisplayBoxSession(DisplayBoxBookSpec(
        "<p>前文</p><img src='picture.png' style='display:block'/><p>后文</p>",
    )) { book, reader, measurer ->
        val viewport = IntSize(200, 250)
        reader.setViewport(viewport, measurer, devicePixelRatio = .5f)
        val pages = awaitDisplayBoxChapter(reader)
        val image = displayBoxImages(pages).single()
        assertEquals(120f, image.contentRect.width)
        assertEquals(80f, image.contentRect.height)
        assertEquals(IntSize(60, 40), image.bitmap?.let { IntSize(it.width, it.height) })
        assertDisplayBoxGeometry(referenceDisplayBoxPages(book, measurer, viewport), pages)
    }

    @Test
    fun `批内同源取最大而后批更大升级同目标复用且已发布小图不被替换`() {
        val targets = CopyOnWriteArrayList<Int>()
        val first = "<div style='page-break-after:always'><p>前文</p>" + boxImage(40) + boxImage(20) + "</div>"
        val middle = (1..12).joinToString("") { "<p style='page-break-after:always'>中间第${it}页</p>" }
        val later = "<div style='page-break-after:always'><p>后文</p>" + boxImage(120) + boxImage(80) + "</div>"
        withSampledDisplayBoxSession(DisplayBoxBookSpec(first + middle + later + boxImage(120) + "<p>末文</p>",
            picture = displayBoxPng(300, 200)), sample = { bytes, width ->
            targets += width; sampleDisplayBoxBitmap(bytes, width)
        }) { _, reader, measurer ->
            reader.setViewport(IntSize(200, 220), measurer)
            val images = displayBoxImages(awaitDisplayBoxChapter(reader))
            assertEquals(listOf(40, 120), targets.toList())
            val small = images.single { it.contentRect.width == 40f }
            assertEquals(40, assertNotNull(small.bitmap).width)
            assertSame(small.bitmap, images.single { it.contentRect.width == 20f }.bitmap)
            val large = images.filter { it.contentRect.width == 120f }
            assertEquals(2, large.size)
            assertEquals(120, assertNotNull(large.first().bitmap).width)
            assertSame(large.first().bitmap, large.last().bitmap)
            assertSame(large.first().bitmap, images.single { it.contentRect.width == 80f }.bitmap)
            assertNotSame(small.bitmap, large.first().bitmap)
            assertEquals(5, images.map { it.cfi }.distinct().size)
        }
    }

    @Test
    fun `同源正文与自然装饰共用原字节但分离位图且发布预算包括两图`() {
        val originalBytes = AtomicReference<ByteArray>()
        val originals = AtomicInteger()
        withSampledDisplayBoxSession(DisplayBoxBookSpec(
            "<p>前文</p>" + boxImage(30) + "<p>后文</p>",
            bodyStyle = "background-image:url('picture.png');border:6px solid;border-image:url('picture.png') 12 repeat",
        ), decode = { bytes ->
            originals.incrementAndGet(); originalBytes.set(bytes); decodeDisplayBoxOriginal(bytes)
        }, sample = { bytes, width ->
            assertSame(originalBytes.get(), bytes, "两个消费者必须复用同一个原字节对象")
            sampleDisplayBoxBitmap(bytes, width)
        }) { book, reader, measurer ->
            reader.setViewport(IntSize(200, 250), measurer)
            val pages = awaitDisplayBoxChapter(reader)
            val image = displayBoxImages(pages).single()
            val body = assertNotNull(image.bitmap)
            val original = assertNotNull(pages.first().authorPageBackgroundImage).bitmap
            assertEquals(1, originals.get())
            assertEquals(IntSize(30, 20), IntSize(body.width, body.height))
            assertEquals(IntSize(120, 80), IntSize(original.width, original.height))
            assertNotSame(original, body)
            val borders = pages.flatMap { it.borders }.mapNotNull { it.borderImage }
            assertTrue(borders.isNotEmpty())
            assertTrue(borders.all { it.bitmap === original })
            val chapter = book.loadChapter(0)
            val coordinates = ChapterTextCoordinates.prepareWithCancellation(chapter, prepareChapterStyles(chapter).root) {}
            val full = estimateChapterPayload(chapter, pages, emptyMap(), coordinates.estimatedBytes)
            val withoutBody = estimateChapterPayload(chapter,
                pages.map { page -> page.withImages(page.images.map { it.copy(bitmap = null) }) }, emptyMap(), coordinates.estimatedBytes)
            assertEquals(body.width.toLong() * body.height * 4, full.bytes - withoutBody.bytes)
            assertEquals(full.bytes, reader.cacheUsage.estimatedBytes)
            assertTrue(full.bytes >= (120L * 80 + 30L * 20) * 4)
        }
    }

    @Test
    fun `改宽后阻塞旧采样再只改DPR能先发布新代且CFI不漂移`() {
        val started = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val block = AtomicBoolean(true)
        val positions = mutableListOf<String>()
        try {
            withSampledDisplayBoxSession(DisplayBoxBookSpec(
                "<p>前文</p><img src='picture.png' style='display:block;width:50%'/><p>后文</p>",
                picture = displayBoxPng(300, 200),
            ), sample = { bytes, width ->
                val blocked = width == 80 && block.compareAndSet(true, false)
                if (blocked) started.complete(Unit)
                try {
                    if (blocked) check(release.await(5, TimeUnit.SECONDS))
                    sampleDisplayBoxBitmap(bytes, width)
                } finally { if (blocked) finished.complete(Unit) }
            }, onPositionChanged = positions::add) { _, reader, measurer ->
                reader.setViewport(IntSize(200, 250), measurer)
                val cfi = assertNotNull(displayBoxImages(awaitDisplayBoxChapter(reader)).single().cfi)
                reader.restoreCfi(cfi)
                awaitDisplayBoxChapter(reader)
                reader.setViewport(IntSize(160, 250), measurer)
                withTimeout(5_000) { started.await() }
                assertNull(reader.currentPage, "旧批次不得先发布null位图页")
                reader.setViewport(IntSize(160, 250), measurer, devicePixelRatio = 2f)
                val newest = displayBoxImages(awaitDisplayBoxChapter(reader)).single()
                assertEquals(1L, release.count, "新准备完成时旧解码仍被阻塞，证明不占worker")
                assertEquals(80f, newest.contentRect.width)
                assertEquals(160, assertNotNull(newest.bitmap).width)
                assertEquals(cfi, reader.readingCfi)
                assertTrue(reader.isCfiOnCurrentPage(cfi))
                val saved = positions.toList()
                release.countDown()
                withTimeout(5_000) { finished.await() }
                yield()
                assertSame(newest.bitmap, reader.currentPage?.images?.single()?.bitmap)
                assertEquals(saved, positions)
                assertEquals(cfi, reader.readingCfi)
            }
        } finally { release.countDown() }
    }

    @Test
    fun `坏头与超窗口JPEG保留旧路坏像素仍保留原始几何和CFI`() {
        for (picture in listOf(byteArrayOf(0, 1, 2), displayBoxLateHeaderJpeg(), displayBoxPng().copyOf(24))) {
            val targets = CopyOnWriteArrayList<Int>()
            withSampledDisplayBoxSession(DisplayBoxBookSpec(
                "<p>前文</p><img src='picture.png' style='display:block'/><p>后文</p>", picture = picture,
            ), sample = { bytes, width -> targets += width; sampleDisplayBoxBitmap(bytes, width) }) { book, reader, measurer ->
                val viewport = IntSize(200, 250)
                reader.setViewport(viewport, measurer, devicePixelRatio = .5f)
                val pages = awaitDisplayBoxChapter(reader)
                val image = displayBoxImages(pages).single()
                val facts = book.probeImageResource("OPS/picture.png")
                assertDisplayBoxGeometry(referenceDisplayBoxPages(book, measurer, viewport), pages)
                assertNotNull(image.cfi)
                assertTrue(pages.joinToString { it.sourceText }.contains("后文"))
                if (facts.intrinsicSize == null) assertTrue(targets.isEmpty())
                else {
                    assertEquals(listOf(60), targets.toList())
                    assertNull(image.bitmap)
                    assertEquals(120f, image.contentRect.width)
                    assertEquals(80f, image.contentRect.height)
                }
            }
        }
    }

    @Test
    fun `内嵌data图无Archive元数据保持完整旧解码`() {
        val data = Base64.getEncoder().encodeToString(displayBoxPng())
        val calls = AtomicInteger()
        withSampledDisplayBoxSession(DisplayBoxBookSpec(
            "<p>前文</p><img src='data:image/png;base64,$data' width='30'/><p>后文</p>",
        ), sample = { _, _ -> calls.incrementAndGet(); error("data不得进新采样器") }) { _, reader, measurer ->
            reader.setViewport(IntSize(200, 250), measurer, devicePixelRatio = 2f)
            val image = displayBoxImages(awaitDisplayBoxChapter(reader)).single()
            assertEquals(0, calls.get())
            assertEquals(30f, image.contentRect.width)
            assertEquals(120, assertNotNull(image.bitmap).width)
        }
    }

    @Test
    fun `远程图无Archive元数据时维持传输缓存与完整旧解码`() {
        val bytes = displayBoxPng()
        val calls = AtomicInteger()
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/image") { exchange ->
            requests.incrementAndGet()
            exchange.responseHeaders.add("Content-Type", "image/png")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
            exchange.close()
        }
        server.start()
        try {
            withSampledDisplayBoxSession(DisplayBoxBookSpec(
                "<p>前文</p><img src='http://127.0.0.1:${server.address.port}/image' width='30'/><p>后文</p>",
            ), sample = { _, _ -> calls.incrementAndGet(); error("remote不得进新采样器") }) { _, reader, measurer ->
                reader.setViewport(IntSize(200, 250), measurer, devicePixelRatio = 2f)
                val image = displayBoxImages(awaitDisplayBoxChapter(reader)).single()
                assertEquals(0, calls.get())
                assertEquals(1, requests.get())
                assertEquals(30f, image.contentRect.width)
                assertEquals(120, assertNotNull(image.bitmap).width)
            }
        } finally { server.stop(0) }
    }

    @Test
    fun 单图铺页按纸宽采样并使用图片头的原始比例() {
        val spec = DisplayBoxBookSpec("<img src='picture.png' style='width:100%;height:100%'/>",
            picture = displayBoxPng(108, 240))
        withDisplayBoxBook(spec) { book ->
            val directory = displayBoxCacheDirectory()
            val resources = ReaderImageResources(directory, ::decodeDisplayBoxOriginal,
                sampleImage = { _, _ -> error("整页图不能走正文延迟解码") },
                sampleFullPage = { bytes, width -> sampleDisplayBoxBitmap(bytes, width) })
            try {
                withDisplayBoxSession(book, resources) { reader, measurer ->
                    val paper = Rect(-5f, -10f, 88f, 140f)
                    reader.setEpubContentSize(IntSize(83, 120), measurer, null, 1f, paper, false)
                    val page = awaitDisplayBoxChapter(reader).single()
                    assertTrue(page.isCssFullPageImage)
                    val image = page.images.single()
                    val bitmap = assertNotNull(image.bitmap)
                    assertEquals(93, bitmap.width)
                    assertEquals(Rect(7.75f, -10f, 75.25f, 140f), image.bitmapDestination(bitmap, paper))
                }
            } finally {
                resources.close()
                removeDisplayBoxCache(directory)
            }
        }
    }

    @Test
    fun 普通单图和正文共用采样路径() {
        val calls = AtomicInteger()
        val spec = DisplayBoxBookSpec("<img src='picture.png'/>")
        withSampledDisplayBoxSession(spec, sample = { bytes, width ->
            calls.incrementAndGet()
            sampleDisplayBoxBitmap(bytes, width)
        }) { _, reader, measurer ->
            reader.setViewport(IntSize(200, 250), measurer, devicePixelRatio = .5f)
            val pages = awaitDisplayBoxChapter(reader)
            assertTrue(calls.get() > 0)
            assertFalse(pages.single().fullPageArtwork)
            assertNotNull(pages.single().images.single().bitmap)
        }
    }

    @Test
    fun `固定版与显式整页纵漫竖排变换和画廊整章不调用sampler`() {
        val image = "<img src='picture.png'/>"
        val ordinary = "<p>前文</p>$image<p>后文</p>"
        val cases = listOf(
            DisplayBoxBookSpec(image, layout = "fixed-page"),
            DisplayBoxBookSpec(image, flags = "duokan-page-fullscreen"),
            DisplayBoxBookSpec(ordinary, flags = "duokan-page-fitwindow"),
            DisplayBoxBookSpec(ordinary, layout = "vertical-comic"),
            DisplayBoxBookSpec(ordinary, bodyStyle = "writing-mode:vertical-rl"),
            DisplayBoxBookSpec(ordinary, bodyStyle = "transform:scale(0.5)"),
            DisplayBoxBookSpec("<p>前文</p><div class='duokan-image-gallery'><div class='duokan-image-gallery-cell'>$image</div></div><p>后文</p>"),
        )
        for (spec in cases) {
            val calls = AtomicInteger()
            withSampledDisplayBoxSession(spec, sample = { _, _ -> calls.incrementAndGet(); error("冻结分支不得调用sampler") }) { _, reader, measurer ->
                reader.setViewport(IntSize(200, 250), measurer, devicePixelRatio = .5f)
                val pages = awaitDisplayBoxChapter(reader)
                assertFalse(reader.currentChapterPending)
                assertEquals(0, calls.get(), spec.toString())
                val images = displayBoxImages(pages)
                assertTrue(images.isNotEmpty())
                assertTrue(images.all { it.bitmap?.width == 120 })
            }
        }
    }
}

private fun boxImage(width: Int): String = "<img src='picture.png' style='display:block;width:${width}px'/>"

private fun withSampledDisplayBoxSession(
    spec: DisplayBoxBookSpec,
    decode: (ByteArray) -> ImageBitmap? = ::decodeDisplayBoxOriginal,
    sample: (ByteArray, Int) -> ImageBitmap? = ::sampleDisplayBoxBitmap,
    onPositionChanged: (String) -> Unit = {},
    test: suspend (EpubBook, ReaderSession, TextMeasurer) -> Unit,
) = withDisplayBoxBook(spec) { book ->
    val directory = displayBoxCacheDirectory()
    val resources = ReaderImageResources(directory, decode, sampleImage = sample)
    try { withDisplayBoxSession(book, resources, onPositionChanged) { reader, measurer -> test(book, reader, measurer) } }
    finally { resources.close(); removeDisplayBoxCache(directory) }
}

private fun referenceDisplayBoxPages(book: EpubBook, measurer: TextMeasurer, viewport: IntSize): List<ReaderPage> {
    val chapter = book.loadChapter(0)
    return paginateChapterWithImageMetadata(chapter, prepareChapterStyles(chapter).root, viewport.width, viewport.height,
        measurer, checkCancellation = {}, imageMetadataFor = { book.probeImageResource(it) }) {
        book.readResource(it)?.let(::decodeDisplayBoxOriginal)
    }
}

private fun assertDisplayBoxGeometry(expected: List<ReaderPage>, actual: List<ReaderPage>) {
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
