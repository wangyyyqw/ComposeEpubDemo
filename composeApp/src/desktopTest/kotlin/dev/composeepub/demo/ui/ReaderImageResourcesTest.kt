package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.IntSize
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.drawReaderPage
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.DocumentPoint
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 使用本机 HTTP 服务与真实平台传输、Skia 解码、磁盘缓存，不请求公网资源。 */
class ReaderImageResourcesTest {
    @Test
    fun 自动封面区分色块相同但构图相反的窄版() = withFixture { fixture ->
        fun cover(width: Int, reversed: Boolean): ByteArray {
            val image = BufferedImage(width, 200, BufferedImage.TYPE_INT_RGB)
            for (y in 0 until image.height) for (x in 0 until width) {
                image.setRGB(x, y, if ((y < 100) != reversed) 0x183455 else 0xffeedc)
            }
            return ByteArrayOutputStream().also { check(ImageIO.write(image, "png", it)) }.toByteArray()
        }
        for (reversed in listOf(false, true)) {
            val entries = mapOf(
                "OPS/book.opf" to """
                    <package><manifest>
                      <item id="c" href="a.xhtml" media-type="application/xhtml+xml"/>
                      <item id="art" href="a.png" media-type="image/png" properties="cover-image"/>
                    </manifest><spine><itemref idref="c"/></spine></package>
                """.trimIndent().encodeToByteArray(),
                "OPS/a.xhtml" to """<html><body><img src="a.png"/></body></html>""".encodeToByteArray(),
                "OPS/a.png" to cover(148, false),
                "OPS/a~slim.png" to cover(100, reversed),
            )
            fixture.withSession(entries) { reader, measurer ->
                reader.setViewport(IntSize(100, 200), measurer)
                awaitSessionPage(reader)
                val expected = if (reversed) "OPS/a.png" else "OPS/a~slim.png"
                assertEquals(expected, reader.currentPage!!.images.single().resourcePath)
            }
        }
    }

    @Test
    fun `正式会话消费已准备远程图且失败回退保留原文位置`() = withFixture { fixture ->
        fixture.http.respond("/image", fixture.png)
        fixture.withSession(imageBook(fixture.http.url("/image"), fixture.png)) { reader, measurer ->
            reader.setViewport(IntSize(200, 200), measurer)
            awaitSessionPage(reader)
            val images = reader.currentPage!!.images
            assertEquals(3, images.size)
            assertTrue(images.all { it.bitmap?.width == 2 && it.bitmap?.height == 1 })
            assertSame(images[0].bitmap, images[1].bitmap)
            assertEquals(1, fixture.http.requests.get())
        }
        fixture.http.respond("/missing", fixture.png, status = 404)
        val missingEntries = imageBook(fixture.http.url("/missing"), fixture.png)
        fixture.withSession(missingEntries) { reader, measurer ->
            reader.setViewport(IntSize(200, 200), measurer)
            awaitSessionPage(reader)
            assertNotNull(reader.currentCfi)
            val pages = collectSessionPages(reader)
            val images = pages.flatMap { it.images }
            assertEquals(3, images.size)
            assertTrue(images.take(2).all { it.bitmap == null && it.cfi != null })
            assertNotNull(images.last().bitmap)
            assertTrue(pages.size > 1)
            assertEquals("A\uFFFCB", pages.joinToString("") { it.sourceText })
            assertEquals(0, pages.first().firstOffset)
            assertEquals(3, pages.last().endOffset)
            for ((before, after) in pages.zipWithNext()) assertEquals(before.endOffset, after.firstOffset)
            withEpubBook(missingEntries) { book ->
                val cfi = ChapterCfiIndex(book.loadChapter(0))
                for (image in images) assertNotNull(cfi.resolve(assertNotNull(image.cfi)))
                for (page in pages) {
                    assertNotNull(cfi.resolve(assertNotNull(page.firstCfi)))
                    assertNotNull(cfi.resolve(assertNotNull(page.endCfi)))
                }
            }
            assertTrue(images.take(2).all { kotlin.math.abs(it.rect.height - 200f * .6f) <= .5f })
            assertEquals(2, fixture.http.requests.get())
        }
    }

    @Test
    fun `慢图预取不占章节锁且导航可先提交远章`() = withFixture { fixture ->
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        fixture.http.blockedImage("/slow", fixture.png, started, release)
        val entries = imageBook(fixture.http.url("/slow"), fixture.png).toMutableMap()
        entries["OPS/book.opf"] = ("<package><manifest>" + (0..3).joinToString("") {
            "<item id=\"c$it\" href=\"c$it.xhtml\" media-type=\"application/xhtml+xml\"/>"
        } + "</manifest><spine>" + (0..3).joinToString("") { "<itemref idref=\"c$it\"/>" } + "</spine></package>").encodeToByteArray()
        for (chapter in 0..3) entries["OPS/c$chapter.xhtml"] = ("<html><body><p>章节$chapter</p>" +
            if (chapter == 1) "<img src=\"${fixture.http.url("/slow")}\"/></body></html>" else "</body></html>").encodeToByteArray()
        try {
            fixture.withSession(entries) { reader, measurer ->
                reader.setViewport(IntSize(200, 200), measurer)
                awaitSessionPage(reader)
                withTimeout(3_000) { started.await() }
                reader.jumpToChapter(3)
                withTimeout(2_000) { while (reader.currentChapterIndex != 3 || reader.currentPage == null) delay(1) }
                assertEquals("OPS/c3.xhtml", reader.currentPage?.chapterPath)
                assertNotNull(reader.currentCfi)
                assertNull(reader.pageAt(PageTarget(1, 0)))
            }
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `正式EPUB远程与包内图共用来源键绘制与CFI`() = withFixture { fixture ->
        fixture.http.respond("/image", fixture.png)
        withEpubBook(imageBook(fixture.http.url("/image"), fixture.png)) { book ->
            runBlocking {
                val chapter = book.loadChapter(0)
                val styled = prepareChapterStyles(chapter)
                val reads = mutableListOf<String>()
                val resources = fixture.resources()
                val images = resources.prepare(chapter.path, styled) { reads.add(it); book.readResource(it) }
                val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
                val fallback = paginateChapter(chapter, styled.root, 200, 100, measurer)
                val pages = paginateChapter(chapter, styled.root, 200, 100, measurer, imageFor = images::get)
                assertEquals(listOf("OPS/local.png"), reads)
                assertEquals(1, fixture.http.requests.get())
                assertEquals("A\uFFFCB", pages.joinToString("") { it.sourceText })
                assertEquals(fallback.flatMap { it.images }.map { it.cfi }, pages.flatMap { it.images }.map { it.cfi })
                assertEquals(fallback.flatMap { it.images }.map { it.domPath }, pages.flatMap { it.images }.map { it.domPath })
                val placed = pages.flatMap { it.images }
                assertEquals(3, placed.size)
                assertSame(placed[0].bitmap, placed[1].bitmap)
                assertTrue(placed.all { it.bitmap?.width == 2 && it.bitmap?.height == 1 })
                val first = placed.first()
                assertEquals(2f, first.contentRect.width / first.contentRect.height)
                assertEquals(0xffef2319.toInt(), paint(pages.first()).getRGB(first.contentRect.center.x.toInt(), first.contentRect.center.y.toInt()))
                resources.close()
            }
        }
    }

    @Test
    fun `正式资源准备识别object与SVG图并保持回退叶CFI和缺图`() = withFixture { fixture ->
        val entries = mapOf(
            "OPS/book.opf" to """
                <package><manifest>
                  <item id="object" href="object.xhtml" media-type="application/xhtml+xml"/>
                  <item id="svg" href="svg.xhtml" media-type="application/xhtml+xml"/>
                  <item id="missing" href="missing.xhtml" media-type="application/xhtml+xml"/>
                </manifest><spine>
                  <itemref idref="object"/><itemref idref="svg"/><itemref idref="missing"/>
                </spine></package>
            """.trimIndent().encodeToByteArray(),
            "OPS/object.xhtml" to """
                <html><body><object id="main" data="main.png" width="100" height="100">
                  备用文字<img id="backup" src="backup.png"/>
                </object></body></html>
            """.trimIndent().encodeToByteArray(),
            "OPS/svg.xhtml" to """
                <html><body><svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink">
                  <image id="preferred" xlink:href="preferred.png" href="ignored.png"/>
                </svg></body></html>
            """.trimIndent().encodeToByteArray(),
            "OPS/missing.xhtml" to """
                <html><body><object id="missing-main" data="absent.png">
                  不应显示的备用文字<img src="backup.png"/>
                </object></body></html>
            """.trimIndent().encodeToByteArray(),
            "OPS/main.png" to fixture.png,
            "OPS/preferred.png" to fixture.png,
            "OPS/ignored.png" to fixture.png,
            "OPS/backup.png" to fixture.png,
        )

        withEpubBook(entries) { book ->
            runBlocking {
                val resources = fixture.resources()
                val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
                val reads = mutableListOf<String>()
                suspend fun render(index: Int): Pair<dev.composeepub.demo.epub.EpubChapter, ReaderPage> {
                    val chapter = book.loadChapter(index)
                    val styled = prepareChapterStyles(chapter)
                    val images = resources.prepare(chapter.path, styled) { path ->
                        reads.add(path)
                        book.readResource(path)
                    }
                    val page = paginateChapter(chapter, styled.root, 200, 200, measurer, imageFor = images::get).single()
                    return chapter to page
                }

                try {
                    val (objectChapter, objectPage) = render(0)
                    val objectImage = objectPage.images.single()
                    assertEquals(listOf("OPS/main.png"), reads)
                    assertEquals("", objectPage.sourceText)
                    assertEquals("OPS/main.png", objectImage.resourcePath)
                    assertNotNull(objectImage.bitmap)
                    assertEquals(
                        DocumentPoint(objectChapter.resolveFragment("main"), null),
                        ChapterCfiIndex(objectChapter).resolve(assertNotNull(objectImage.cfi)),
                    )

                    val (svgChapter, svgPage) = render(1)
                    val svgImage = svgPage.images.single()
                    assertEquals(listOf("OPS/main.png", "OPS/preferred.png"), reads)
                    assertEquals("OPS/preferred.png", svgImage.resourcePath)
                    assertNotNull(svgImage.bitmap)
                    assertEquals(
                        DocumentPoint(svgChapter.resolveFragment("preferred"), null),
                        ChapterCfiIndex(svgChapter).resolve(assertNotNull(svgImage.cfi)),
                    )

                    val (missingChapter, missingPage) = render(2)
                    val missingImage = missingPage.images.single()
                    assertEquals(listOf("OPS/main.png", "OPS/preferred.png", "absent.png"), reads)
                    assertEquals("", missingPage.sourceText)
                    assertEquals("absent.png", missingImage.resourcePath)
                    assertNull(missingImage.bitmap)
                    assertTrue(missingImage.drawMissingPlaceholder)
                    assertEquals(
                        DocumentPoint(missingChapter.resolveFragment("missing-main"), null),
                        ChapterCfiIndex(missingChapter).resolve(assertNotNull(missingImage.cfi)),
                    )
                } finally {
                    resources.close()
                }
            }
        }
    }

    @Test
    fun `章节背景图随正文资源预取并用于分页`() = withFixture { fixture ->
        withEpubBook(backgroundImageBook(fixture.png)) { book ->
            runBlocking {
                val chapter = book.loadChapter(0)
                val styled = prepareChapterStyles(chapter)
                val reads = mutableListOf<String>()
                val resources = fixture.resources()
                val images = resources.prepare(chapter.path, styled) { reads.add(it); book.readResource(it) }
                val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
                val page = paginateChapter(chapter, styled.root, 200, 100, measurer, imageFor = images::get).single()
                assertEquals(listOf("OPS/paper.png"), reads)
                assertNotNull(page.authorPageBackgroundImage)
                assertEquals(2, page.authorPageBackgroundImage.bitmap.width)
                assertEquals(1, page.authorPageBackgroundImage.bitmap.height)
                resources.close()
            }
        }
    }

    @Test
    fun `表格与Flex背景图由正式资源预取解码且复用同一位图`() = withFixture { fixture ->
        val entries = backgroundImageBook(fixture.png).toMutableMap()
        entries["OPS/a.xhtml"] = """
            <html><head><style>
              html,body,table,caption,td,div{margin:0;padding:0}
              table{width:180px;border-spacing:0} caption,td{height:24px}
              caption,td,.flex>div{background-image:url(paper.png)}
              .flex{display:flex} .flex>div{width:80px;height:24px}
            </style></head><body><table><caption>说明</caption><tr><td>甲</td><td>乙</td></tr></table>
            <div class="flex"><div>丙</div><div>丁</div></div></body></html>
        """.trimIndent().encodeToByteArray()
        withEpubBook(entries) { book ->
            runBlocking {
                val chapter = book.loadChapter(0)
                val styled = prepareChapterStyles(chapter)
                val reads = mutableListOf<String>()
                val resources = fixture.resources()
                try {
                    val images = resources.prepare(chapter.path, styled) { reads.add(it); book.readResource(it) }
                    val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
                    val page = paginateChapter(chapter, styled.root, 200, 200, measurer, imageFor = images::get).single()
                    assertEquals(listOf("OPS/paper.png"), reads)
                    val backgrounds = page.backgrounds.filter { it.image != null }
                    assertEquals(5, backgrounds.size)
                    assertTrue(backgrounds.all { it.image?.bitmap === images["OPS/paper.png"] })
                    assertTrue(page.images.isEmpty())
                    assertEquals("说明甲乙丙丁", page.sourceText)
                } finally {
                    resources.close()
                }
            }
        }
    }

    @Test
    fun `重定向按原URL散列落盘且查询参数隔离片段共享`() = withFixture { fixture ->
        fixture.http.respond("/image", fixture.png)
        fixture.http.redirect("/redirect", "/image?size=2")
        val key = fixture.http.url("/redirect?width=720")
        val resources = fixture.resources()
        assertNotNull(fixture.prepare(resources, "$key#crop")[key])
        assertEquals(setOf("${key.encodeUtf8().sha256().hex()}.image"), fixture.cacheFiles().map { it.name }.toSet())
        fixture.prepare(resources, "$key#other")
        assertEquals(2, fixture.http.requests.get())
        fixture.prepare(resources, fixture.http.url("/redirect?width=721"))
        assertEquals(4, fixture.http.requests.get())
        assertEquals(2, fixture.cacheFiles().size)
        resources.close()
    }

    @Test
    fun `重开后断网仍可解码磁盘缓存且不常驻已完成位图`() = withFixture { fixture ->
        fixture.http.respond("/image", fixture.png)
        val key = fixture.http.url("/image")
        val decodes = AtomicInteger()
        val first = fixture.resources(decode = { decodes.incrementAndGet(); decodeImageBytes(it) })
        assertNotNull(fixture.prepare(first, key)[key])
        assertNotNull(fixture.prepare(first, key)[key])
        assertEquals(2, decodes.get())
        assertEquals(1, fixture.http.requests.get())
        first.close()
        fixture.http.close()
        val reopened = fixture.resources()
        assertNotNull(fixture.prepare(reopened, key)[key])
        reopened.close()
    }

    @Test
    fun `错误状态HTML与损坏数据不缓存也不负缓存`() = withFixture { fixture ->
        fixture.http.respond("/html", "<html>错误页</html>".encodeToByteArray())
        fixture.http.respond("/broken", byteArrayOf(0, 1, 2))
        fixture.http.respond("/missing", fixture.png, status = 404)
        val resources = fixture.resources()
        val keys = listOf("/html", "/broken", "/missing").map(fixture.http::url)
        repeat(2) { assertTrue(fixture.prepare(resources, *keys.toTypedArray()).isEmpty()) }
        assertEquals(6, fixture.http.requests.get())
        assertTrue(fixture.cacheFiles().isEmpty())
        resources.close()
    }

    @Test
    fun `声明长度和分块累计长度均受限制而恰好上限可读`() = withFixture { fixture ->
        fixture.http.respond("/image", fixture.png)
        fixture.http.route("/chunked") { exchange ->
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { it.write(fixture.png); it.write(0) }
        }
        val limit = ReaderImagePolicy(maxImageBytes = fixture.png.size)
        assertNotNull(fetchReaderImage(fixture.http.url("/image"), limit))
        assertNull(fetchReaderImage(fixture.http.url("/image"), limit.copy(maxImageBytes = fixture.png.size - 1)))
        assertNull(fetchReaderImage(fixture.http.url("/chunked"), limit))
    }

    @Test
    fun `恰好五次跳转成功而超限循环和非HTTP目标失败`() = withFixture { fixture ->
        fixture.http.respond("/hop/5", fixture.png)
        for (hop in 0..4) fixture.http.redirect("/hop/$hop", "/hop/${hop + 1}")
        fixture.http.redirect("/extra", "/hop/0")
        fixture.http.redirect("/loop", "/loop")
        fixture.http.redirect("/file", "file:///tmp/image.png")
        val policy = ReaderImagePolicy()
        assertNotNull(fetchReaderImage(fixture.http.url("/hop/0"), policy))
        assertNull(fetchReaderImage(fixture.http.url("/extra"), policy))
        assertNull(fetchReaderImage(fixture.http.url("/loop"), policy))
        assertNull(fetchReaderImage(fixture.http.url("/file"), policy))
    }

    @Test
    fun `持续滴流也受总期限限制而非只计算读空闲时间`() = withFixture { fixture ->
        fixture.http.route("/drip") { exchange ->
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { stream ->
                repeat(100) { stream.write(0); stream.flush(); Thread.sleep(25) }
            }
        }
        withTimeout(3_000) {
            assertNull(fetchReaderImage(fixture.http.url("/drip"), ReaderImagePolicy(timeoutMillis = 150)))
        }
    }

    @Test
    fun `取消一个调用者不误杀同URL另一个存活者`() = withFixture { fixture ->
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        fixture.http.blockedImage("/shared", fixture.png, started, release)
        val resources = fixture.resources()
        val key = fixture.http.url("/shared")
        try {
            val first = async { fixture.prepare(resources, key) }
            withTimeout(3_000) { started.await() }
            val second = async(start = CoroutineStart.UNDISPATCHED) { fixture.prepare(resources, key) }
            yield()
            first.cancelAndJoin()
            release.countDown()
            assertNotNull(withTimeout(3_000) { second.await() }[key])
            assertEquals(1, fixture.http.requests.get())
        } finally {
            release.countDown()
            resources.close()
        }
    }

    @Test
    fun `全部调用者取消后不落盘且下一次请求可重新加载`() = withFixture { fixture ->
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        fixture.http.blockedImage("/shared", fixture.png, started, release)
        val resources = fixture.resources()
        val key = fixture.http.url("/shared")
        try {
            val abandoned = async { fixture.prepare(resources, key) }
            withTimeout(3_000) { started.await() }
            abandoned.cancelAndJoin()
            assertTrue(fixture.cacheFiles().isEmpty())
            release.countDown()
            assertNotNull(withTimeout(3_000) { fixture.prepare(resources, key) }[key])
            assertEquals(2, fixture.http.requests.get())
        } finally {
            release.countDown()
            resources.close()
        }
    }

    @Test
    fun `关书取消正在解码的任务且迟到结果不落盘或发布`() = withFixture { fixture ->
        fixture.http.respond("/image", fixture.png)
        val started = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val resources = fixture.resources(decode = { bytes ->
            started.complete(Unit)
            try { check(release.await(3, TimeUnit.SECONDS)); decodeImageBytes(bytes) } finally { finished.complete(Unit) }
        })
        try {
            val request = async { fixture.prepare(resources, fixture.http.url("/image")) }
            withTimeout(3_000) { started.await() }
            resources.close()
            release.countDown()
            withTimeout(3_000) { request.join(); finished.await() }
            assertTrue(request.isCancelled)
            assertTrue(fixture.cacheFiles().isEmpty())
        } finally {
            release.countDown()
            resources.close()
        }
    }

    @Test
    fun `磁盘缓存同时执行条目和字节预算且损坏项重新下载`() = withFixture { fixture ->
        fixture.http.respond("/image", fixture.png)
        val policy = ReaderImagePolicy(maxCacheEntries = 2, maxCacheBytes = fixture.png.size.toLong() * 2)
        val resources = fixture.resources(policy)
        repeat(3) { fixture.prepare(resources, fixture.http.url("/image?id=$it")) }
        assertTrue(fixture.cacheFiles().size <= 2)
        assertTrue(fixture.cacheFiles().sumOf { FileSystem.SYSTEM.metadata(it).size ?: 0 } <= policy.maxCacheBytes)
        val key = fixture.http.url("/image?id=2")
        val path = fixture.cache / "${key.encodeUtf8().sha256().hex()}.image"
        FileSystem.SYSTEM.write(path) { writeUtf8("损坏缓存") }
        assertNotNull(fixture.prepare(resources, key)[key])
        assertEquals(4, fixture.http.requests.get())
        resources.close()
    }

    @Test
    fun `缓存目录不可用仍显示本次真实网络图片`() = withFixture { fixture ->
        fixture.http.respond("/image", fixture.png)
        FileSystem.SYSTEM.write(fixture.cache) { writeUtf8("这是普通文件") }
        val resources = fixture.resources()
        val key = fixture.http.url("/image")
        assertNotNull(fixture.prepare(resources, key)[key])
        resources.close()
    }
}

private fun withFixture(test: suspend CoroutineScope.(ImageFixture) -> Unit) = runBlocking {
    val fixture = ImageFixture()
    try { test(fixture) } finally { fixture.close() }
}

private class ImageFixture {
    private val root = Files.createTempDirectory("reader-images-").toString().toPath()
    val cache = root / "images"
    val http = ImageHttpServer()
    val png = ByteArrayOutputStream().also { output ->
        val image = BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB)
        image.setRGB(0, 0, 0xffef2319.toInt())
        image.setRGB(1, 0, 0xffef2319.toInt())
        check(ImageIO.write(image, "png", output))
    }.toByteArray()

    fun resources(policy: ReaderImagePolicy = ReaderImagePolicy(), decode: (ByteArray) -> ImageBitmap? = ::decodeImageBytes) =
        ReaderImageResources(cache, decode, policy)

    fun withSession(entries: Map<String, ByteArray>, test: suspend (ReaderSession, TextMeasurer) -> Unit) = withEpubBook(entries) { book ->
        runBlocking {
            val job = Job(coroutineContext[Job])
            val resources = resources()
            val fonts = BookFonts { null }
            val resolver = createFontFamilyResolver()
            val reader = ReaderSession(book, { error("正式图片必须由准备器提供") }, fonts, lazyOf(resolver),
                CoroutineScope(coroutineContext + job), imageResources = resources)
            try {
                test(reader, TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr))
            } finally {
                job.cancelAndJoin()
                resources.close()
                fonts.close()
            }
        }
    }

    suspend fun prepare(resources: ReaderImageResources, vararg urls: String): Map<String, ImageBitmap> {
        val images = urls.map { EpubElement("img", mapOf("src" to it), emptyList()) }
        val chapter = EpubChapter(0, "OPS/a.xhtml", EpubElement("body", emptyMap(), images), emptyList())
        return resources.prepare(chapter.path, prepareChapterStyles(chapter)) { error("远程来源不得读 ZIP：$it") }
    }

    fun cacheFiles(): List<Path> = if (FileSystem.SYSTEM.metadataOrNull(cache)?.isDirectory == true) {
        FileSystem.SYSTEM.list(cache).filter { it.name.endsWith(".image") }
    } else emptyList()

    fun close() {
        http.close()
        FileSystem.SYSTEM.deleteRecursively(root)
    }
}

private suspend fun awaitSessionPage(reader: ReaderSession) = withTimeout(3_000) {
    while (reader.currentPage == null) {
        check(!reader.currentChapterFailed) { "正式会话图片分页失败" }
        delay(1)
    }
}

private suspend fun collectSessionPages(reader: ReaderSession): List<ReaderPage> = withTimeout(3_000) {
    while (reader.currentChapterPending) delay(1)
    buildList {
        while (true) {
            add(assertNotNull(reader.currentPage))
            val target = reader.adjacent(1) ?: break
            reader.prepareTarget(target)
            while (reader.pageAt(target) == null) delay(1)
            reader.commit(target)
            assertSame(reader.pageAt(target), reader.currentPage)
            assertNotNull(reader.currentCfi)
        }
    }
}

private class ImageHttpServer {
    private val routes = ConcurrentHashMap<String, (HttpExchange) -> Unit>()
    private val workers = Executors.newCachedThreadPool { task -> Thread(task, "图片测试HTTP").apply { isDaemon = true } }
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val requests = AtomicInteger()
    private var closed = false

    init {
        server.executor = workers
        server.createContext("/") { exchange ->
            requests.incrementAndGet()
            try {
                routes[exchange.requestURI.path]?.invoke(exchange) ?: exchange.sendResponseHeaders(404, -1)
            } catch (_: java.io.IOException) {
                // 取消、超时和超限会关闭客户端，这是测试的正式传输结果。
            } finally {
                exchange.close()
            }
        }
        server.start()
    }

    fun url(path: String): String = "http://127.0.0.1:${server.address.port}$path"
    fun route(path: String, handler: (HttpExchange) -> Unit) { routes[path] = handler }

    fun respond(path: String, bytes: ByteArray, status: Int = 200) = route(path) { exchange ->
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    fun redirect(path: String, location: String) = route(path) { exchange ->
        exchange.responseHeaders.add("Location", location)
        exchange.sendResponseHeaders(302, -1)
    }

    fun blockedImage(path: String, bytes: ByteArray, started: CompletableDeferred<Unit>, release: CountDownLatch) = route(path) { exchange ->
        started.complete(Unit)
        check(release.await(3, TimeUnit.SECONDS))
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    fun close() {
        if (closed) return
        closed = true
        server.stop(0)
        workers.shutdownNow()
    }
}

private fun decodeImageBytes(bytes: ByteArray): ImageBitmap? = runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()

private fun imageBook(url: String, png: ByteArray): Map<String, ByteArray> = mapOf(
    "OPS/book.opf" to """
        <package><manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/></manifest>
          <spine><itemref idref="a"/></spine></package>
    """.trimIndent().encodeToByteArray(),
    "OPS/a.xhtml" to """
        <html><body><img src="$url#block" style="display:block"/><p style="margin:0">A<img src="$url#inline"/>B</p>
        <img src="local.png" style="display:block"/></body></html>
    """.trimIndent().encodeToByteArray(),
    "OPS/local.png" to png,
)

private fun backgroundImageBook(png: ByteArray): Map<String, ByteArray> = mapOf(
    "OPS/book.opf" to """
        <package><manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/></manifest>
          <spine><itemref idref="a"/></spine></package>
    """.trimIndent().encodeToByteArray(),
    "OPS/a.xhtml" to """
        <html><body style="background-image:url('paper.png')"><p>A</p></body></html>
    """.trimIndent().encodeToByteArray(),
    "OPS/paper.png" to png,
)

private fun paint(page: ReaderPage): BufferedImage = Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
    CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(200f, 100f)) {
        drawRect(Color.White)
        drawReaderPage(page)
    }
    surface.makeImageSnapshot().use { image ->
        checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
    }
}
