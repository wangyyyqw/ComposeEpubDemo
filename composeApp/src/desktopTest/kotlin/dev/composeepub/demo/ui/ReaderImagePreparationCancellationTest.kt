package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.sun.net.httpserver.HttpServer
import dev.composeepub.demo.css.CssBorderImage
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubImageReference
import dev.composeepub.demo.epub.resolveEpubImageReference
import dev.composeepub.demo.epub.withEpubBook
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import org.jetbrains.skia.Image

class ReaderImagePreparationCancellationTest {
    @Test
    fun `巨大文本隐藏背景边图与内嵌图列表在指定读取处取消且可重试`() = withPreparationFixture { fixture ->
        val variants = listOf(
            StyledText("正文"),
            imageElement("img", mapOf("src" to "hidden.png"), CssStyle(display = CssDisplay.None)),
            imageElement("div", style = CssStyle(backgroundImageUrl = "paper.png")),
            imageElement("div", style = CssStyle(borderImage = imageBorder("frame.png"))),
            imageElement("img", mapOf("src" to fixture.inline)),
        )
        for (variant in variants) {
            val job = Job()
            var reads = 0
            val children = object : AbstractList<StyledNode>() {
                override val size = 4_096
                override fun get(index: Int): StyledNode {
                    if (++reads == 7) job.cancel()
                    return fixture.referenceOr(index, variant)
                }
            }
            val chapter = StyledChapter(imageElement("body", children = children), emptyList())
            val before = fixture.activity()
            assertFailsWith<CancellationException> {
                withContext(job) { fixture.prepare(chapter) }
            }
            assertEquals(7, reads, "取消后不得继续读取子列表，包括纯文本和 display:none 节点")
            assertEquals(before, fixture.activity(), "收集取消不得启动包内读取、原生解码或 HTTP 请求")

            val expected = legacyImageKeys(chapter)
            val images = fixture.prepare(chapter)
            assertEquals(expected, images.keys.toList())
            assertTrue(images.values.all { it.width == 2 && it.height == 1 })
        }
    }

    @Test
    fun `来源属性读取触发取消后不访问后续节点也不启动资源准备`() = withPreparationFixture { fixture ->
        val job = Job()
        var attributeReads = 0
        val attributes = object : Map<String, String> by mapOf("src" to "cancelled.png") {
            override fun get(key: String): String? {
                attributeReads++
                job.cancel()
                return if (key == "src") "cancelled.png" else null
            }
        }
        var childReads = 0
        val children = object : AbstractList<StyledNode>() {
            override val size = 4_096
            override fun get(index: Int): StyledNode {
                childReads++
                check(index <= 3) { "取消后仍在读取后续节点" }
                return fixture.referenceOr(index, imageElement("img", attributes))
            }
        }
        val chapter = StyledChapter(imageElement("body", children = children), emptyList())
        assertFailsWith<CancellationException> {
            withContext(job) { fixture.prepare(chapter) }
        }
        assertEquals(1, attributeReads)
        assertEquals(4, childReads)
        assertEquals(listOf(0, 0, 0), fixture.activity())
    }

    @Test
    fun `异步启动的第五次分派取消后不再为剩余引用创建任务`() = withPreparationFixture { fixture ->
        val job = Job()
        var dispatches = 0
        val dispatcher = ImagePreparationDispatcher { if (++dispatches == 5) job.cancel() }
        val children = (0 until 256).map { imageElement("img", mapOf("src" to "image$it.png")) }
        val chapter = StyledChapter(imageElement("body", children = children), emptyList())
        val request = async(dispatcher + job, start = CoroutineStart.UNDISPATCHED) { fixture.prepare(chapter) }
        try {
            // 分派器尚未执行子任务，计数只观察生产 prepare 的同步启动段。
            assertEquals(5, dispatches)
            dispatcher.runQueued()
            assertFailsWith<CancellationException> { request.await() }
            assertEquals(listOf(0, 0, 0), fixture.activity())
        } finally {
            job.cancel()
            dispatcher.runQueued()
        }
    }

    @Test
    fun `正式EPUB保持旧引用顺序去重隐藏及object叶子规则且完成结果独立于回调`() = withPreparationFixture { fixture ->
        withEpubBook(fixture.entries()) { book ->
            runBlocking {
                val chapter = prepareChapterStyles(book.loadChapter(0))
                val expected = listOf("OPS/paper.png", "OPS/frame.png", "OPS/local.png", fixture.remote,
                    fixture.inline, "OPS/object.png", "OPS/object-paper.png", "OPS/preferred.png")
                val styles = buildList {
                    fun visit(node: StyledElement) {
                        add(node.style)
                        node.children.filterIsInstance<StyledElement>().forEach(::visit)
                    }
                    visit(chapter.root)
                }
                assertTrue(styles.any { it.backgroundImageUrl == "OPS/paper.png" })
                assertTrue(styles.any { it.borderImage?.url == "OPS/frame.png" })
                val owner = Job()
                val firstReads = AtomicInteger()
                var callbackOpen = true
                val images = withContext(owner) {
                    fixture.resources.prepare("OPS/a.xhtml", chapter) { path ->
                        check(callbackOpen) { "完成后又调用了旧读取回调" }
                        firstReads.incrementAndGet()
                        book.readResource(path)
                    }
                }
                callbackOpen = false
                owner.cancel()
                assertEquals(expected, images.keys.toList())
                assertEquals(6, firstReads.get())
                assertEquals(expected.size, fixture.decodes.get())
                assertEquals(1, fixture.requests.get())

                val secondReads = AtomicInteger()
                val repeated = fixture.resources.prepare("OPS/a.xhtml", chapter) { path ->
                    secondReads.incrementAndGet()
                    book.readResource(path)
                }
                // 仅验证完成 Map 的读取不调用回调、后续准备使用新回调；不把此断言扩张为 GC 可达性证明。
                images.forEach { (key, bitmap) -> assertSame(bitmap, images[key]) }
                assertEquals(expected, repeated.keys.toList())
                assertEquals(6, firstReads.get())
                assertEquals(6, secondReads.get())
                assertEquals(expected.size * 2, fixture.decodes.get())
                assertEquals(1, fixture.requests.get(), "成功远程资源继续从磁盘缓存解码")
            }
        }
    }
}

private fun withPreparationFixture(test: suspend CoroutineScope.(ImagePreparationFixture) -> Unit) = runBlocking {
    val fixture = ImagePreparationFixture()
    try { test(fixture) } finally { fixture.close() }
}

private class ImagePreparationFixture {
    private val directory = Files.createTempDirectory("reader-image-cancellation-").toString().toPath()
    private val png = ByteArrayOutputStream().also { output ->
        check(ImageIO.write(BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB), "png", output))
    }.toByteArray()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val requests = AtomicInteger()
    val decodes = AtomicInteger()
    private val archiveReads = AtomicInteger()
    val inline = "data:image/png;base64," + Base64.getEncoder().encodeToString(png)
    val remote = "http://127.0.0.1:${server.address.port}/image"
    val resources = ReaderImageResources(directory / "cache", { bytes ->
        decodes.incrementAndGet()
        Image.makeFromEncoded(bytes).toComposeImageBitmap()
    })

    init {
        server.createContext("/") { exchange ->
            requests.incrementAndGet()
            try {
                exchange.sendResponseHeaders(200, png.size.toLong())
                exchange.responseBody.use { it.write(png) }
            } finally {
                exchange.close()
            }
        }
        server.start()
    }

    fun referenceOr(index: Int, fallback: StyledNode): StyledNode = when (index) {
        0 -> imageElement("img", mapOf("src" to "local.png"))
        1 -> imageElement("img", mapOf("src" to remote))
        2 -> imageElement("img", mapOf("src" to inline))
        else -> fallback
    }

    suspend fun prepare(chapter: StyledChapter): Map<String, ImageBitmap> =
        resources.prepare("OPS/a.xhtml", chapter) { archiveReads.incrementAndGet(); png }

    fun activity(): List<Int> = listOf(archiveReads.get(), decodes.get(), requests.get())

    fun entries(): Map<String, ByteArray> = mapOf(
        "OPS/book.opf" to """
            <package><manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/></manifest>
            <spine><itemref idref="a"/></spine></package>
        """.trimIndent().encodeToByteArray(),
        "OPS/a.xhtml" to """
            <html xmlns:xlink="http://www.w3.org/1999/xlink"><body
                style="background-image:url(paper.png);border-image:url(frame.png) 1">
              <img src="local.png#first"/><img src="./local.png#duplicate"/>
              <img src="$remote#first"/><img src="$remote#duplicate"/><img src="$inline"/>
              <div style="display:none;background-image:url(hidden-paper.png)"><img src="hidden.png"/></div>
              <object data="object.png" style="background-image:url(object-paper.png)"><img src="fallback.png"/></object>
              <object data=" "><img src="local.png"/></object>
              <svg><image xlink:href="preferred.png" href="ignored.png"/></svg>
            </body></html>
        """.trimIndent().encodeToByteArray(),
    ) + listOf("paper.png", "frame.png", "local.png", "object.png", "object-paper.png", "preferred.png")
        .associate { "OPS/$it" to png }

    fun close() {
        resources.close()
        server.stop(0)
        FileSystem.SYSTEM.deleteRecursively(directory)
    }
}

private class ImagePreparationDispatcher(private val onDispatch: () -> Unit) : CoroutineDispatcher() {
    private val queued = ArrayDeque<Runnable>()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        queued.addLast(block)
        onDispatch()
    }

    fun runQueued() {
        while (queued.isNotEmpty()) queued.removeFirst().run()
    }
}

private fun imageElement(
    tag: String,
    attributes: Map<String, String> = emptyMap(),
    style: CssStyle = CssStyle(),
    children: List<StyledNode> = emptyList(),
): StyledElement = StyledElement(tag, attributes, style, children)

private fun imageBorder(url: String) = CssBorderImage(url, 1f, 1f, 1f, 1f)

/** 固定旧收集规则作为等值基准，不增加生产取消钩子或计数器。 */
private fun legacyImageKeys(chapter: StyledChapter): List<String> {
    val references = linkedMapOf<String, EpubImageReference>()
    fun add(href: String?) {
        href?.let { resolveEpubImageReference("OPS/a.xhtml", it) }?.let { references[it.key] = it }
    }
    fun visit(node: StyledElement) {
        if (node.style.display == CssDisplay.None) return
        val objectImage = node.tag == "object" && node.attributes["data"]?.isNotBlank() == true
        if (node.tag == "img" || node.tag == "image" || objectImage) {
            add(node.attributes["src"] ?: node.attributes["xlink:href"] ?: node.attributes["href"]
                ?: if (node.tag == "object") node.attributes["data"] else null)
        }
        add(node.style.backgroundImageUrl)
        add(node.style.borderImage?.url)
        if (!objectImage) node.children.filterIsInstance<StyledElement>().forEach(::visit)
    }
    visit(chapter.root)
    return references.keys.toList()
}
