package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.resolveEpubImageReference
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ChapterImages
import dev.composeepub.demo.layout.FlowBox
import dev.composeepub.demo.layout.FullscreenImageVariant
import dev.composeepub.demo.layout.ReaderImage
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.drawReaderPage
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.layout.paginateChapterWithCancellation
import dev.composeepub.demo.layout.paginateChapterWithImageMetadata
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.hitTest
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

/** 使用真实 ZIP、原图头、实际缩略位图、分页和 Skia 绘图；不验证 Android 解码或峰值。 */
class BodyImageIntrinsicResourceTest {
    @Test
    fun `正文消费真实原始尺寸而缩略位图只负责绘图`() = bodyFixture(bodyEntries()) { book, resources ->
        val viewport = IntSize(180, 250)
        val prepared = prepareBody(book, resources, viewport)
        assertEquals(IntSize(120, 80), prepared.metadata.getValue("OPS/picture.png").intrinsicSize)
        val bitmap = assertNotNull(prepared.bitmaps["OPS/picture.png"])
        assertEquals(IntSize(31, 21), IntSize(bitmap.width, bitmap.height))
        val actual = bodyPages(book, prepared, viewport)
        assertBodyGeometry(originalBodyPages(book, viewport), actual)
        val page = actual.single { it.images.isNotEmpty() }
        val image = page.images.single()
        assertEquals(Size(120f, 80f), image.contentRect.size)
        val legacy = legacyBodyPages(book, prepared, viewport)
        assertBodyGeometry(thumbnailBodyPages(book, viewport), legacy)
        assertTrue(page.lines.last().rect.top > legacy.single().lines.last().rect.top)
        assertBodyCfi(book, page, image)
        val pixels = paintBody(page)
        assertEquals(0xff386641.toInt(), bodyPixel(pixels, image, .25f))
        assertEquals(0xff7353a5.toInt(), bodyPixel(pixels, image, .75f))
    }

    @Test
    fun `作者单边尺寸双边尺寸和容器约束继续用原始比例`() {
        val cases = listOf(
            "width='60'" to Size(60f, 40f),
            "height='40'" to Size(60f, 40f),
            "width='70' height='20'" to Size(70f, 20f),
            "style='display:block;max-width:60px'" to Size(60f, 40f),
            "style='display:block;height:32px'" to Size(48f, 32f),
        )
        for ((attributes, size) in cases) {
            bodyFixture(bodyEntries("<p>前文</p><img src='picture.png' $attributes/><p>后文</p>")) { book, resources ->
                val viewport = IntSize(180, 250)
                val prepared = prepareBody(book, resources, viewport)
                val chapter = book.loadChapter(0)
                val root = prepareChapterStyles(chapter).root
                val node = generateSequence(listOf(root)) { nodes ->
                    nodes.flatMap { it.children.filterIsInstance<StyledElement>() }.takeIf { it.isNotEmpty() }
                }.flatten().single { it.tag == "img" }
                val resolved = ChapterImages(chapter.path, viewport.height.toFloat(), prepared.bitmaps::get,
                    intrinsicSizeFor = {
                    prepared.metadata[it]?.intrinsicSize
                }).resolve(node, FlowBox(0f, viewport.width.toFloat(), viewport.height.toFloat(), false))
                assertEquals(size, resolved.size)
                val pages = bodyPages(book, prepared, viewport)
                assertBodyGeometry(originalBodyPages(book, viewport), pages)
                val image = pages.flatMap { it.images }.single()
                // 解析尺寸逐位精确；页内矩形按原尺寸构造，避免端点相减引入第二次舍入。
                assertEquals(Rect(image.contentRect.topLeft, size), image.contentRect)
            }
        }
        val content = "<p>前文</p><div style='width:90px;padding:5px;border:2px solid'><img src='picture.png'/></div><p>后文</p>"
        bodyFixture(bodyEntries(content)) { book, resources ->
            val viewport = IntSize(180, 250)
            assertBodyGeometry(originalBodyPages(book, viewport), bodyPages(book, prepareBody(book, resources, viewport), viewport))
        }
    }

    @Test
    fun `行内块级表格与object图片均消费尺寸且保持各自叶CFI`() {
        val content = """<p>甲<img src="picture.png" width="30"/>乙</p>
            <img src="picture.png" style="display:block"/>
            <table><tr><td><img src="picture.png" height="20"/></td></tr></table>
            <p>丙<object data="picture.png" width="45">备用文字</object>丁</p>""".trimIndent()
        bodyFixture(bodyEntries(content)) { book, resources ->
            val viewport = IntSize(180, 300)
            val prepared = prepareBody(book, resources, viewport)
            val actual = bodyPages(book, prepared, viewport)
            assertBodyGeometry(originalBodyPages(book, viewport), actual)
            val images = actual.flatMap { it.images }
            assertEquals(4, images.size)
            assertEquals(4, images.map { it.cfi }.distinct().size)
            assertTrue(images.all { it.bitmap === prepared.bitmaps["OPS/picture.png"] })
            for (page in actual) for (image in page.images) assertBodyCfi(book, page, image)
        }
    }

    @Test
    fun `头超出探测窗口但可真实解码的JPEG回退到位图几何`() {
        val entries = bodyEntries().toMutableMap().apply { put("OPS/picture.png", lateHeaderJpeg()) }
        bodyFixture(entries) { book, resources ->
            val viewport = IntSize(180, 250)
            val prepared = prepareBody(book, resources, viewport)
            val metadata = prepared.metadata.getValue("OPS/picture.png")
            assertEquals(true, metadata.entryExists)
            assertEquals(true, metadata.headerReadable)
            assertNull(metadata.intrinsicSize)
            assertNotNull(prepared.bitmaps["OPS/picture.png"])
            val actual = bodyPages(book, prepared, viewport)
            assertBodyGeometry(legacyBodyPages(book, prepared, viewport), actual)
            assertBodyGeometry(thumbnailBodyPages(book, viewport), actual)
            assertBodyCfi(book, actual.single(), actual.single().images.single())
        }
    }

    @Test
    fun `缺条目及坏头保留旧缺图占位位置与CFI`() {
        for (bytes in listOf(null, byteArrayOf(0, 1, 2))) {
            val entries = bodyEntries().toMutableMap().apply {
                if (bytes == null) remove("OPS/picture.png") else put("OPS/picture.png", bytes)
            }
            bodyFixture(entries) { book, resources ->
                val viewport = IntSize(180, 250)
                val prepared = prepareBody(book, resources, viewport)
                val path = if (bytes == null) "picture.png" else "OPS/picture.png"
                assertEquals(bytes != null, prepared.metadata.getValue(path).entryExists)
                assertNull(prepared.metadata.getValue(path).intrinsicSize)
                val pages = bodyPages(book, prepared, viewport)
                assertBodyGeometry(legacyBodyPages(book, prepared, viewport), pages)
                val page = pages.single()
                val image = page.images.single()
                assertNull(image.bitmap)
                assertTrue(image.drawMissingPlaceholder)
                assertNotEquals(0xffffffff.toInt(), bodyPixel(paintBody(page), image, .5f))
                assertBodyCfi(book, page, image)
            }
        }
    }

    @Test
    fun `真实缺图保留解析raw而正文准备和布局只裁最终URL两端空白`() {
        val raw = "  /Wrong\\Missing%20Card.PNG?rev=1#part  "
        val expected = raw.trim()
        val content = "<p>前文</p><img src='$raw'/><image href='$raw'/><object data='$raw'>备用</object><p>后文</p>"
        bodyFixture(bodyEntries(content)) { book, resources ->
            val chapter = book.loadChapter(0)
            assertEquals(raw, resolveEpubImageReference(chapter.path, raw, chapter.resourcePaths)?.key)
            val probes = mutableListOf<String>()
            val reads = mutableListOf<String>()
            val viewport = IntSize(180, 250)
            val prepared = resources.prepareWithMetadata(chapter, prepareChapterStyles(chapter), viewport,
                probeArchive = { probes += it; book.probeImageResource(it) }) { reads += it; book.readResource(it) }
            assertEquals(listOf(expected), probes)
            assertEquals(listOf(expected), reads)
            assertEquals(setOf(expected), prepared.metadata.keys)
            assertTrue(prepared.bitmaps.isEmpty())
            val images = bodyPages(book, prepared, viewport).flatMap { it.images }
            assertEquals(listOf(expected, expected, expected), images.map { it.resourcePath })
            assertTrue(images.all { it.bitmap == null && it.drawMissingPlaceholder })
        }
    }

    @Test
    fun `真实CSS特殊实际键区分页背景再次解析与块背景边框直接读取`() {
        val names = listOf(
            "card#part.png" to "card%23part.png",
            "card?part.png" to "card%3Fpart.png",
            "card%23part.png" to "card%2523part.png",
            "card%part.png" to "card%25part.png",
        )
        for ((name, encoded) in names) for (withDecoy in listOf(false, true)) {
            val actual = "OPS/images/$name"
            val content = "<p>前文</p><img src='images/$encoded' style='display:block;width:60px'/><p class='frame'>后文</p>"
            val entries = bodyEntries(content).toMutableMap()
            val original = entries.remove("OPS/picture.png")!!
            val decoy = encodeBodyImage(BufferedImage(4, 8, BufferedImage.TYPE_INT_RGB), "png")
            entries[actual] = original
            if (withDecoy) entries["OPS/images/card"] = decoy
            entries["OPS/css/style.css"] = ("body{background-image:url('../images/$encoded')}" +
                ".frame{background-image:url('../images/$encoded');border:6px solid;" +
                "border-image:url('../images/$encoded') 12 repeat}").encodeToByteArray()
            entries["OPS/chapter.xhtml"] = entries.getValue("OPS/chapter.xhtml").decodeToString().replace(
                "</head>", "<link rel='stylesheet' href='css/style.css'/></head>").encodeToByteArray()
            val pageKey = if (withDecoy && (name.contains('#') || name.contains('?'))) "OPS/images/card" else actual
            val expectedBytes = if (pageKey == actual) mapOf(actual to original) else mapOf(actual to original, pageKey to decoy)
            bodyFixture(entries, decode = ::decodeBody, sampleImage = { bytes, _ -> decodeBody(bytes) }) { book, resources ->
                assertLiteralDecorationImage(book, resources, actual, pageKey, expectedBytes)
            }
        }
    }

    @Test
    fun `可读头但像素损坏时以原始尺寸排占位且不丢正文`() {
        val entries = bodyEntries().toMutableMap().apply { put("OPS/picture.png", getValue("OPS/picture.png").copyOf(24)) }
        bodyFixture(entries) { book, resources ->
            val viewport = IntSize(180, 250)
            val prepared = prepareBody(book, resources, viewport)
            assertEquals(IntSize(120, 80), prepared.metadata.getValue("OPS/picture.png").intrinsicSize)
            val page = bodyPages(book, prepared, viewport).single()
            val image = page.images.single()
            assertNull(image.bitmap)
            assertEquals(Size(120f, 80f), image.contentRect.size)
            assertTrue(image.drawMissingPlaceholder)
            assertTrue(page.sourceText.contains("前文") && page.sourceText.contains("后文"))
            assertNotEquals(0xffffffff.toInt(), bodyPixel(paintBody(page), image, .5f))
            assertBodyCfi(book, page, image)
        }
    }

    @Test
    fun `大小写与编码别名仍使用实际ZIP原始尺寸`() {
        val content = "<p>前文</p><img src='images/%E5%8E%9F%20%E5%9B%BE.png?rev=1#crop' style='display:block'/><p>后文</p>"
        val entries = bodyEntries(content).toMutableMap().apply {
            put("OPS/Images/原 图.PNG", remove("OPS/picture.png")!!)
        }
        bodyFixture(entries) { book, resources ->
            val viewport = IntSize(180, 250)
            val prepared = prepareBody(book, resources, viewport)
            val key = "OPS/Images/原 图.PNG"
            assertEquals("OPS/Images/原 图.PNG", prepared.metadata.getValue(key).sourceKey)
            assertNotNull(prepared.bitmaps[key])
            val pages = bodyPages(book, prepared, viewport)
            assertBodyGeometry(originalBodyPages(book, viewport), pages)
            assertEquals(Size(120f, 80f), pages.flatMap { it.images }.single().contentRect.size)
        }
    }

    @Test
    fun `普通单图章节按原图尺寸排版并用缩略图绘制`() {
        bodyFixture(bodyEntries("<img src='picture.png'/>")) { book, resources ->
            val viewport = IntSize(180, 250)
            val prepared = prepareBody(book, resources, viewport)
            assertNull(prepared.fullscreenVariant)
            val pages = bodyPages(book, prepared, viewport)
            assertBodyGeometry(originalBodyPages(book, viewport), pages)
            val image = pages.single().images.single()
            assertNull(image.fullPagePaint)
            assertEquals(Size(120f, 80f), image.contentRect.size)
            assertEquals(IntSize(31, 21), image.bitmap?.let { IntSize(it.width, it.height) })
            assertBodyCfi(book, pages.single(), image)
            val pixels = paintBody(pages.single())
            assertEquals(0xff386641.toInt(), bodyPixel(pixels, image, .25f))
            assertEquals(0xff7353a5.toInt(), bodyPixel(pixels, image, .75f))
        }
    }

    @Test
    fun `固定页显式OPF及vertical comic不启用正文尺寸`() {
        val singleImage = "<img src='picture.png'/>"
        val fullScreen = "duokan-page-fullscreen"
        val fitWindow = "duokan-page-fitwindow"
        val cases = listOf(
            FrozenBodyBranch("fixed-page", "", singleImage),
            FrozenBodyBranch("comics-frame", "", singleImage),
            FrozenBodyBranch("transverse-comic", "", singleImage),
            FrozenBodyBranch(null, fullScreen, singleImage, 180.0 / 250.0),
            FrozenBodyBranch(null, fitWindow, singleImage),
            FrozenBodyBranch("vertical-comic", "", singleImage),
            FrozenBodyBranch("vertical-comic", "", "<p>前文</p>$singleImage"),
            FrozenBodyBranch("fixed-page", "", "<p>前文</p>$singleImage"),
            FrozenBodyBranch(null, fullScreen, "<p>前文</p>$singleImage$singleImage"),
            FrozenBodyBranch(null, fitWindow, "<p>前文</p>$singleImage$singleImage"),
            FrozenBodyBranch("fixed-page", fullScreen, singleImage, 300.0 / 200.0),
            FrozenBodyBranch("comics-frame", fullScreen, singleImage, 300.0 / 200.0),
            FrozenBodyBranch("transverse-comic", fullScreen, singleImage, 300.0 / 200.0),
            FrozenBodyBranch("vertical-comic", fullScreen, singleImage, 180.0 / 250.0),
            FrozenBodyBranch(null, "$fullScreen $fitWindow", singleImage),
            FrozenBodyBranch("fixed-page", "$fullScreen $fitWindow", singleImage),
            FrozenBodyBranch("vertical-comic", "$fullScreen $fitWindow", singleImage),
        )
        for (case in cases) bodyFixture(bodyEntries(case.content, case.flags, case.layout)) { book, resources ->
            assertFrozenBodyBranch(book, resources, case.variantAspect)
        }
    }

    @Test
    fun `正文与装饰共享同源首轮仍完整解码且瓦片九宫格绘图不变`() {
        val decodes = AtomicInteger()
        val entries = bodyEntries("<p>前文</p><img src='picture.png' style='display:block;width:60px'/><p>后文</p>").toMutableMap()
        entries["OPS/chapter.xhtml"] = entries.getValue("OPS/chapter.xhtml").decodeToString().replace(
            "<body ", "<body style=\"background-image:url('picture.png');border:6px solid;border-image:url('picture.png') 12 repeat\" ",
        ).encodeToByteArray()
        bodyFixture(entries, decode = { decodes.incrementAndGet(); decodeBody(it) }) { book, resources ->
            val viewport = IntSize(180, 250)
            val prepared = prepareBody(book, resources, viewport)
            assertEquals(1, decodes.get())
            val bitmap = assertNotNull(prepared.bitmaps["OPS/picture.png"])
            assertEquals(IntSize(120, 80), IntSize(bitmap.width, bitmap.height))
            val actual = bodyPages(book, prepared, viewport)
            assertSame(bitmap, actual.flatMap { it.images }.single().bitmap)
            assertSame(bitmap, actual.first().authorPageBackgroundImage?.bitmap)
            val borders = actual.flatMap { it.borders }.mapNotNull { it.borderImage }
            assertTrue(borders.isNotEmpty())
            assertTrue(borders.all { it.bitmap === bitmap })
            val expected = originalBodyPages(book, viewport)
            assertBodyGeometry(expected, actual)
            assertBodyPixels(expected, actual)
        }
    }

    @Test
    fun `只有背景和边图时继续完整解码并保持原始瓦片像素`() {
        val entries = bodyEntries("<p>只有正文文字</p>").toMutableMap()
        entries["OPS/chapter.xhtml"] = entries.getValue("OPS/chapter.xhtml").decodeToString().replace(
            "<body ", "<body style=\"background-image:url('picture.png');border:6px solid;border-image:url('picture.png') 12 repeat\" ",
        ).encodeToByteArray()
        bodyFixture(entries, decode = ::decodeBody) { book, resources ->
            val viewport = IntSize(180, 250)
            val prepared = prepareBody(book, resources, viewport)
            val bitmap = assertNotNull(prepared.bitmaps["OPS/picture.png"])
            assertEquals(IntSize(120, 80), IntSize(bitmap.width, bitmap.height))
            val actual = bodyPages(book, prepared, viewport)
            assertTrue(actual.all { it.images.isEmpty() })
            assertSame(bitmap, actual.first().authorPageBackgroundImage?.bitmap)
            assertBodyPixels(originalBodyPages(book, viewport), actual)
        }
    }

    @Test
    fun `正式Session消费原始尺寸并在改宽后按图片叶CFI恢复`() {
        val content = (1..8).joinToString("") { "<p>前文第${it}段测试重排位置。</p>" } +
            "<img src='picture.png' style='display:block'/><p>后文正文。</p>"
        bodyFixture(bodyEntries(content)) { book, resources ->
            val resolver = createFontFamilyResolver()
            val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)
            val job = Job(coroutineContext[Job])
            val fonts = BookFonts { null }
            val reader = ReaderSession(book, { error("正式正文必须消费图片准备器") }, fonts, lazyOf(resolver),
                CoroutineScope(coroutineContext + job), imageResources = resources)
            try {
                reader.setViewport(IntSize(180, 120), measurer)
                val first = awaitBodyChapter(reader)
                assertBodyGeometry(originalBodyPages(book, IntSize(180, 120)), first)
                val cfi = assertNotNull(first.flatMap { it.images }.single().cfi)
                reader.restoreCfi(cfi)
                awaitBodyChapter(reader)
                assertTrue(reader.isCfiOnCurrentPage(cfi))
                reader.setViewport(IntSize(90, 160), measurer)
                val second = awaitBodyChapter(reader)
                assertBodyGeometry(originalBodyPages(book, IntSize(90, 160)), second)
                assertTrue(reader.isCfiOnCurrentPage(cfi))
                val page = assertNotNull(reader.currentPage)
                val image = page.images.single { it.cfi == cfi }
                assertEquals(Size(90f, 60f), image.contentRect.size)
                assertEquals(IntSize(31, 21), image.bitmap?.let { IntSize(it.width, it.height) })
                assertBodyCfi(book, page, image)
                assertEquals(0xff386641.toInt(), bodyPixel(paintBody(page), image, .25f))
            } finally { job.cancelAndJoin(); fonts.close() }
        }
    }
}

private fun bodyFixture(
    entries: Map<String, ByteArray>,
    decode: (ByteArray) -> ImageBitmap? = ::decodeBodyThumbnail,
    sampleImage: ((ByteArray, Int) -> ImageBitmap?)? = null,
    test: suspend CoroutineScope.(EpubBook, ReaderImageResources) -> Unit,
) = withEpubBook(entries) { book -> runBlocking {
    val directory = Files.createTempDirectory("s72-body-images-").toString().toPath()
    val resources = ReaderImageResources(directory, decode, sampleImage = sampleImage)
    try { test(book, resources) } finally { resources.close(); FileSystem.SYSTEM.deleteRecursively(directory) }
} }

private suspend fun assertLiteralDecorationImage(
    book: EpubBook, resources: ReaderImageResources, actual: String, pageKey: String, expectedBytes: Map<String, ByteArray>,
) {
    val chapter = book.loadChapter(0)
    val styled = prepareChapterStyles(chapter, loadResource = book::readResource)
    val nodes = generateSequence(listOf(styled.root)) { level ->
        level.flatMap { it.children.filterIsInstance<StyledElement>() }.takeIf { it.isNotEmpty() }
    }.flatten().toList()
    assertEquals(actual, nodes.single { it.tag == "body" }.style.backgroundImageUrl)
    val frame = nodes.single { it.attributes["class"] == "frame" }
    assertEquals(actual, frame.style.backgroundImageUrl)
    assertEquals(actual, frame.style.borderImage?.url)
    val viewport = IntSize(180, 250)
    for (displayBox in listOf(false, true)) {
        val reads = CopyOnWriteArrayList<String>()
        suspend fun read(path: String): ByteArray? {
            reads += path
            return book.readResource(path)?.also { assertContentEquals(expectedBytes.getValue(path), it) }
        }
        var boxes: ReaderDisplayBoxImages? = null
        val prepared = if (displayBox) {
            resources.prepareForDisplayBoxes(chapter, styled, viewport,
                probeArchive = { book.probeImageResource(it) }, readArchive = ::read).let {
                boxes = assertNotNull(it.displayBoxes)
                it.images
            }
        } else resources.prepareWithMetadata(chapter, styled, viewport,
            probeArchive = { book.probeImageResource(it) }, readArchive = ::read)
        try {
            assertEquals(expectedBytes.keys, reads.toSet())
            assertEquals(expectedBytes.size, reads.size)
            assertEquals(expectedBytes.keys, prepared.metadata.keys)
            assertLiteralDecorationPages(book, styled, prepared, actual, pageKey)
        } finally { boxes?.clear() }
    }
}

private fun assertLiteralDecorationPages(
    book: EpubBook, styled: StyledChapter, prepared: ReaderPreparedImages, actual: String, pageKey: String,
) {
    val chapter = book.loadChapter(0)
    val bitmap = assertNotNull(prepared.bitmaps[actual])
    assertEquals(IntSize(120, 80), IntSize(bitmap.width, bitmap.height))
    val pageBitmap = assertNotNull(prepared.bitmaps[pageKey])
    assertEquals(if (pageKey == actual) IntSize(120, 80) else IntSize(4, 8), IntSize(pageBitmap.width, pageBitmap.height))
    val images = ChapterImages(chapter.path, 250f, prepared.bitmaps::get, resourcePaths = chapter.resourcePaths)
    assertEquals(actual, images.resourcePath(actual))
    assertSame(bitmap, images.background(actual))
    val pages = paginateChapterWithImageMetadata(chapter, styled.root, 180, 250,
        bodyMeasurer(), checkCancellation = {}, imageMetadataFor = prepared.metadata::get,
        fullscreenVariant = prepared.fullscreenVariant, imageFor = prepared.bitmaps::get)
    assertEquals(actual, pages.flatMap { it.images }.single().resourcePath)
    assertTrue(pages.all { it.authorPageBackgroundImage?.bitmap === pageBitmap })
    assertTrue(pages.all { it.authorPageBackgroundImage?.resourcePath == pageKey })
    val backgrounds = pages.flatMap { it.backgrounds }.mapNotNull { it.image }
    assertTrue(backgrounds.isNotEmpty())
    assertTrue(backgrounds.all { it.bitmap === bitmap && it.resourcePath == actual })
    val borders = pages.flatMap { it.borders }.mapNotNull { it.borderImage }
    assertTrue(borders.isNotEmpty())
    assertTrue(borders.all { it.spec.url == actual && it.bitmap === bitmap })
}

private suspend fun prepareBody(book: EpubBook, resources: ReaderImageResources, viewport: IntSize): ReaderPreparedImages {
    val chapter = book.loadChapter(0)
    return resources.prepareWithMetadata(chapter, prepareChapterStyles(chapter), viewport,
        probeArchive = { book.probeImageResource(it) }) { book.readResource(it) }
}

private fun bodyPages(book: EpubBook, images: ReaderPreparedImages, viewport: IntSize): List<ReaderPage> {
    val chapter = book.loadChapter(0)
    return paginateChapterWithImageMetadata(chapter, prepareChapterStyles(chapter).root, viewport.width, viewport.height,
        bodyMeasurer(), checkCancellation = {}, imageMetadataFor = images.metadata::get,
        fullscreenVariant = images.fullscreenVariant, imageFor = images.bitmaps::get)
}

private fun legacyBodyPages(book: EpubBook, images: ReaderPreparedImages, viewport: IntSize): List<ReaderPage> {
    val chapter = book.loadChapter(0)
    val styled = prepareChapterStyles(chapter)
    val old = paginateChapter(chapter, styled.root, viewport.width, viewport.height, bodyMeasurer()) { images.bitmaps[it] }
    val internal = paginateChapterWithCancellation(chapter, styled.root, viewport.width, viewport.height,
        bodyMeasurer(), { null }, true, {}, null, null) { images.bitmaps[it] }
    assertBodyGeometry(old, internal)
    return old
}

private fun originalBodyPages(book: EpubBook, viewport: IntSize): List<ReaderPage> {
    val chapter = book.loadChapter(0)
    return paginateChapter(chapter, prepareChapterStyles(chapter).root, viewport.width, viewport.height, bodyMeasurer()) {
        book.readResource(it)?.let(::decodeBody)
    }
}

private fun thumbnailBodyPages(book: EpubBook, viewport: IntSize): List<ReaderPage> {
    val chapter = book.loadChapter(0)
    val pages = paginateChapter(chapter, prepareChapterStyles(chapter).root, viewport.width, viewport.height, bodyMeasurer()) {
        book.readResource(it)?.let(::decodeBodyThumbnail)
    }
    val image = pages.flatMap { it.images }.single()
    val bitmap = assertNotNull(image.bitmap)
    assertEquals(IntSize(31, 21), IntSize(bitmap.width, bitmap.height))
    // 矩形经历 top + height 再相减会有 Float 舍入；逐位对照独立旧入口，不引入容差。
    val rebuiltHeight = (image.rect.top + bitmap.height.toFloat()) - image.rect.top
    assertEquals(rebuiltHeight.toRawBits(), image.rect.height.toRawBits())
    println("缩略矩形浮点证据：top=${image.rect.top}，bottom=${image.rect.bottom}，height=${image.rect.height}，" +
        "heightBits=${image.rect.height.toRawBits().toUInt().toString(16)}，bitmapHeightBits=${bitmap.height.toFloat().toRawBits().toUInt().toString(16)}")
    return pages
}

private data class FrozenBodyBranch(val layout: String?, val flags: String, val content: String, val variantAspect: Double? = null)

private suspend fun assertFrozenBodyBranch(book: EpubBook, resources: ReaderImageResources, variantAspect: Double?) {
    val viewport = IntSize(180, 250)
    val prepared = prepareBody(book, resources, viewport)
    val slimPath = "OPS/picture~slim.png"
    // 冻结规则允许 fullscreen 请求不存在的候选；固定页用扩展比例，OPF 及纵漫回退用视口比例。
    val variant = variantAspect?.let { FullscreenImageVariant("OPS/picture.png", slimPath, it) }
    assertEquals(variant, prepared.fullscreenVariant)
    if (variant == null) {
        assertFalse(slimPath in prepared.metadata)
    } else {
        val candidate = assertNotNull(prepared.metadata[slimPath])
        assertEquals(false, candidate.entryExists)
        assertNull(candidate.intrinsicSize)
    }
    assertFalse(slimPath in prepared.bitmaps)
    val expected = legacyBodyPages(book, prepared, viewport)
    val actual = bodyPages(book, prepared, viewport)
    assertBodyGeometry(expected, actual)
    assertBodyPixels(expected, actual)
}

private fun bodyMeasurer() = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

private fun assertBodyGeometry(expected: List<ReaderPage>, actual: List<ReaderPage>) {
    assertEquals(expected.size, actual.size)
    for ((before, after) in expected.zip(actual)) {
        assertEquals(before.chapterPath, after.chapterPath)
        assertEquals(before.sourceText, after.sourceText)
        assertEquals(before.firstOffset, after.firstOffset)
        assertEquals(before.endOffset, after.endOffset)
        assertEquals(before.firstCfi, after.firstCfi)
        assertEquals(before.endCfi, after.endCfi)
        assertEquals(before.lines.map { it.rect }, after.lines.map { it.rect })
        assertEquals(before.lines.map { it.firstCfi to it.endCfi }, after.lines.map { it.firstCfi to it.endCfi })
        assertEquals(before.images.map { it.copy(bitmap = null) }, after.images.map { it.copy(bitmap = null) })
    }
}

private fun assertBodyCfi(book: EpubBook, page: ReaderPage, image: ReaderImage) {
    val index = ChapterCfiIndex(book.loadChapter(0))
    assertEquals(DocumentPoint(assertNotNull(image.domPath), null), index.resolve(assertNotNull(image.cfi)))
    assertEquals(image.cfi, page.hitTest(image.contentRect.center, index)?.cfi)
}

private suspend fun awaitBodyChapter(reader: ReaderSession): List<ReaderPage> = withTimeout(3_000) {
    while (reader.pageAt(PageTarget(0, null)) == null) { check(!reader.currentChapterFailed); delay(1) }
    generateSequence(0) { it + 1 }.map { reader.pageAt(PageTarget(0, it)) }.takeWhile { it != null }.map { it!! }.toList()
}

private fun bodyEntries(
    content: String = "<p>前文</p><img src='picture.png' style='display:block'/><p>后文</p>",
    flags: String = "",
    layout: String? = null,
): Map<String, ByteArray> = buildMap {
    put("META-INF/container.xml", "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>".encodeToByteArray())
    put("OPS/book.opf", """<package><manifest><item id="c" href="chapter.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c" properties="$flags"/></spine></package>""".encodeToByteArray())
    put("OPS/chapter.xhtml", """<html><head><style>body{margin:0;font-size:16px;line-height:20px}p{margin:0}</style></head><body id="body">$content</body></html>""".encodeToByteArray())
    put("OPS/picture.png", encodeBodyImage(bodySource(), "png"))
    if (layout != null) put("META-INF/duokan-extension.xml", """<duokan-extension><display-options><layout value="$layout"/><option name="page-width" value="300"/><option name="page-height" value="200"/></display-options></duokan-extension>""".encodeToByteArray())
}

private fun bodySource(): BufferedImage = BufferedImage(120, 80, BufferedImage.TYPE_INT_RGB).apply {
    for (y in 0 until height) for (x in 0 until width) setRGB(x, y, if (x < width / 2) 0xff386641.toInt() else 0xff7353a5.toInt())
}

private fun encodeBodyImage(image: BufferedImage, format: String): ByteArray = ByteArrayOutputStream().also {
    check(ImageIO.write(image, format, it))
}.toByteArray()

private fun decodeBody(bytes: ByteArray): ImageBitmap? = runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()

private fun decodeBodyThumbnail(bytes: ByteArray): ImageBitmap? {
    val source = runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull() ?: return null
    val thumbnail = BufferedImage(31, 21, BufferedImage.TYPE_INT_ARGB)
    val graphics = thumbnail.createGraphics()
    try { graphics.drawImage(source, 0, 0, thumbnail.width, thumbnail.height, null) } finally { graphics.dispose() }
    return decodeBody(encodeBodyImage(thumbnail, "png"))
}

private fun lateHeaderJpeg(): ByteArray = ByteArrayOutputStream().also { output ->
    val jpeg = encodeBodyImage(bodySource(), "jpeg")
    output.write(jpeg, 0, 2)
    // 合法 APP15 段把 SOF 推到 256KiB 探测窗口之外；像素仍交给真实解码器。
    repeat(5) { output.write(byteArrayOf(0xff.toByte(), 0xef.toByte(), 0xff.toByte(), 0xff.toByte())); output.write(ByteArray(65533)) }
    output.write(jpeg, 2, jpeg.size - 2)
}.toByteArray()

private fun paintBody(page: ReaderPage): BufferedImage = Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
    CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
        Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
        drawRect(Color.White)
        drawReaderPage(page)
    }
    surface.makeImageSnapshot().use { image ->
        checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
    }
}

private fun bodyPixel(pixels: BufferedImage, image: ReaderImage, xFraction: Float): Int =
    pixels.getRGB((image.contentRect.left + image.contentRect.width * xFraction).toInt(), image.contentRect.center.y.toInt())

private fun assertBodyPixels(expected: List<ReaderPage>, actual: List<ReaderPage>) {
    for ((before, after) in expected.zip(actual)) {
        val a = paintBody(before)
        val b = paintBody(after)
        assertEquals(a.getRGB(0, 0, a.width, a.height, null, 0, a.width).toList(),
            b.getRGB(0, 0, b.width, b.height, null, 0, b.width).toList())
    }
}
