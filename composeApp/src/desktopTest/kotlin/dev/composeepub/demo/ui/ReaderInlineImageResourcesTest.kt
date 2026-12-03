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
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.drawReaderPage
import dev.composeepub.demo.layout.paginateChapter
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 通过正式 EPUB、资源准备、Skia 解码及绘制验证 data 图，不访问网络。 */
class ReaderInlineImageResourcesTest {
    @Test
    fun `正式EPUB消费两种内嵌编码并共享重复源且绘制真实像素`() = withInlineImages { fixture ->
        val decodes = AtomicInteger()
        val resources = fixture.resources(decode = { decodes.incrementAndGet(); decodeInlineImage(it) })
        withEpubBook(inlineBook(fixture.base64, fixture.percent, fixture.base64)) { book ->
            runBlocking {
                val chapter = book.loadChapter(0)
                val styled = prepareChapterStyles(chapter)
                val images = resources.prepare(chapter.path, styled) { error("内嵌图不得读取 ZIP：$it") }
                val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
                val fallback = paginateChapter(chapter, styled.root, 200, 100, measurer)
                val pages = paginateChapter(chapter, styled.root, 200, 100, measurer, imageFor = images::get)
                val placed = pages.flatMap { it.images }
                assertEquals(2, images.size)
                assertEquals(2, decodes.get())
                assertEquals(3, placed.size)
                assertSame(placed.first().bitmap, placed.last().bitmap)
                assertTrue(placed.all { it.bitmap?.width == 2 && it.bitmap?.height == 1 })
                assertEquals(fallback.flatMap { it.images }.map { it.cfi }, placed.map { it.cfi })
                assertEquals(fallback.flatMap { it.images }.map { it.domPath }, placed.map { it.domPath })
                assertEquals(fallback.joinToString("") { it.sourceText }, pages.joinToString("") { it.sourceText })
                val rect = placed.first().rect
                assertEquals(0xffef2319.toInt(), paintInlinePage(pages.first()).getRGB(rect.center.x.toInt(), rect.center.y.toInt()))
                fixture.assertNoDiskCache()
            }
        }
    }

    @Test
    fun `坏编码非图像MIME及原生坏图保持占位来源和CFI`() = withInlineImages { fixture ->
        val keys = listOf("data:image/png;base64,%%%", "data:text/plain,hello", "data:image/png;base64,AA==")
        withEpubBook(inlineBook(*keys.toTypedArray())) { book ->
            runBlocking {
                val chapter = book.loadChapter(0)
                val styled = prepareChapterStyles(chapter)
                val images = fixture.resources().prepare(chapter.path, styled) { error("内嵌图不得读取 ZIP：$it") }
                assertTrue(images.isEmpty())
                val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
                val pages = paginateChapter(chapter, styled.root, 200, 100, measurer, imageFor = images::get)
                val placed = pages.flatMap { it.images }
                assertEquals(keys, placed.map { it.resourcePath })
                assertTrue(placed.all { it.bitmap == null && it.cfi != null })
                assertEquals(placed.size, placed.map { it.cfi }.toSet().size)
                fixture.assertNoDiskCache()
            }
        }
    }

    @Test
    fun `两种编码按真实解码长度限额且超限不进入原生解码器`() = withInlineImages { fixture ->
        val exact = fixture.resources(ReaderImagePolicy(maxImageBytes = fixture.png.size))
        assertEquals(2, fixture.prepare(exact, fixture.base64, fixture.percent).size)
        val decodes = AtomicInteger()
        val limited = fixture.resources(ReaderImagePolicy(maxImageBytes = fixture.png.size - 1)) {
            decodes.incrementAndGet()
            decodeInlineImage(it)
        }
        assertTrue(fixture.prepare(limited, fixture.base64, fixture.percent).isEmpty())
        assertEquals(0, decodes.get())
        fixture.assertNoDiskCache()
    }

    @Test
    fun `内嵌源并发等待者共享解码且取消一个不影响另一个`() = withInlineImages { fixture ->
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val decodes = AtomicInteger()
        val resources = fixture.resources(decode = { bytes ->
            decodes.incrementAndGet()
            started.complete(Unit)
            check(release.await(3, TimeUnit.SECONDS))
            decodeInlineImage(bytes)
        })
        try {
            val first = async { fixture.prepare(resources, fixture.base64) }
            withTimeout(3_000) { started.await() }
            val second = async(start = CoroutineStart.UNDISPATCHED) { fixture.prepare(resources, fixture.base64) }
            yield()
            first.cancelAndJoin()
            release.countDown()
            assertNotNull(withTimeout(3_000) { second.await() }[fixture.base64])
            assertEquals(1, decodes.get())
            fixture.assertNoDiskCache()
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `关书取消内嵌解码且迟到结果不发布或落盘`() = withInlineImages { fixture ->
        val started = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val resources = fixture.resources(decode = { bytes ->
            started.complete(Unit)
            try { check(release.await(3, TimeUnit.SECONDS)); decodeInlineImage(bytes) } finally { finished.complete(Unit) }
        })
        try {
            val request = async { fixture.prepare(resources, fixture.base64) }
            withTimeout(3_000) { started.await() }
            resources.close()
            release.countDown()
            withTimeout(3_000) { request.join(); finished.await() }
            assertTrue(request.isCancelled)
            fixture.assertNoDiskCache()
        } finally {
            release.countDown()
        }
    }
}

private fun withInlineImages(test: suspend CoroutineScope.(InlineImageFixture) -> Unit) = runBlocking {
    val fixture = InlineImageFixture()
    try { test(fixture) } finally { fixture.close() }
}

private class InlineImageFixture {
    private val root = Files.createTempDirectory("reader-inline-images-").toString().toPath()
    private val cache = root / "images"
    private val resources = mutableListOf<ReaderImageResources>()
    val png = ByteArrayOutputStream().also { output ->
        val image = BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB)
        image.setRGB(0, 0, 0xffef2319.toInt())
        image.setRGB(1, 0, 0xffef2319.toInt())
        check(ImageIO.write(image, "png", output))
    }.toByteArray()
    val base64 = "data:image/png;base64," + Base64.getEncoder().encodeToString(png)
    val percent = "data:image/png," + png.joinToString("") { "%%%02X".format(it.toInt() and 255) }

    fun resources(policy: ReaderImagePolicy = ReaderImagePolicy(), decode: (ByteArray) -> ImageBitmap? = ::decodeInlineImage) =
        ReaderImageResources(cache, decode, policy).also { resources.add(it) }

    suspend fun prepare(resources: ReaderImageResources, vararg keys: String): Map<String, ImageBitmap> {
        val images = keys.map { EpubElement("img", mapOf("src" to it), emptyList()) }
        val chapter = EpubChapter(0, "OPS/a.xhtml", EpubElement("body", emptyMap(), images), emptyList())
        return resources.prepare(chapter.path, prepareChapterStyles(chapter)) { error("内嵌图不得读取 ZIP：$it") }
    }

    fun assertNoDiskCache() = assertNull(FileSystem.SYSTEM.metadataOrNull(cache))

    fun close() {
        resources.forEach { it.close() }
        FileSystem.SYSTEM.deleteRecursively(root)
    }
}

private fun inlineBook(vararg sources: String): Map<String, ByteArray> = mapOf(
    "OPS/book.opf" to """
        <package><manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/></manifest>
          <spine><itemref idref="a"/></spine></package>
    """.trimIndent().encodeToByteArray(),
    "OPS/a.xhtml" to ("<html><body>" + sources.joinToString("") {
        "<p style=\"margin:0\">A<img src=\"$it\" style=\"width:20px;height:10px\"/>B</p>"
    } + "</body></html>").encodeToByteArray(),
)

private fun decodeInlineImage(bytes: ByteArray): ImageBitmap? = runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()

private fun paintInlinePage(page: ReaderPage): BufferedImage = Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
    val size = Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())
    CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), size) {
        drawRect(Color.White)
        drawReaderPage(page)
    }
    surface.makeImageSnapshot().use { image ->
        checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
    }
}
