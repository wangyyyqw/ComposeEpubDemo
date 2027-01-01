package dev.composeepub.demo.ui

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
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EPUB_IMAGE_HEADER_BYTES
import dev.composeepub.demo.epub.MAX_EPUB_RESOURCE_BYTES
import dev.composeepub.demo.epub.withEpubBook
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
import java.net.InetSocketAddress
import java.util.Base64
import com.sun.net.httpserver.HttpServer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

class FullscreenVariantResourceSessionTest {
    @Test
    fun 自动封面不因窄版文件名而换成另一张画面() {
        val entries = coverEntries()
        entries["OPS/cover.png"] = png(140, 192, 0xff183455.toInt())
        entries["OPS/cover~slim.png"] = png(108, 240, 0xffffeedc.toInt())
        fixture(entries) { book, resources ->
            val prepared = prepare(book, resources)
            val page = pages(book, prepared).single()
            val image = page.images.single()
            assertEquals("OPS/cover.png", image.resourcePath)
            assertEquals(setOf("OPS/cover.png"), prepared.bitmaps.keys)
            assertTrue(page.fullPageArtwork)
            assertTrue(assertNotNull(image.fullPagePaint).floating)
            assertEquals(0xff183455.toInt(), paint(page).getRGB(50, 100))
        }
    }

    @Test
    fun 同画面窄版和作者显式指定的全屏窄版仍可铺满() {
        for (flags in listOf("", "duokan-page-fullscreen")) {
            val entries = coverEntries(flags = flags)
            entries["OPS/cover.png"] = png(140, 192, 0xff183455.toInt())
            val slimColor = if (flags.isEmpty()) 0xff193656 else 0xffffeedc
            entries["OPS/cover~slim.png"] = png(108, 240, slimColor.toInt())
            fixture(entries) { book, resources ->
                val page = pages(book, prepare(book, resources)).single()
                assertEquals("OPS/cover~slim.png", page.images.single().resourcePath)
                assertTrue(assertNotNull(page.images.single().fullPagePaint).fill)
                assertEquals(slimColor.toInt(), paint(page).getRGB(0, 0))
            }
        }
    }

    @Test
    fun 书架封面和同目录多格式窄图都不改变普通页() {
        val entries = coverEntries()
        entries["OPS/cover~slim.JPG"] = jpeg(5, 9)
        fixture(entries) { book, resources ->
            val prepared = prepare(book, resources)
            assertEquals(setOf("OPS/cover.png"), prepared.bitmaps.keys)
            assertNull(prepared.fullscreenVariant)
            val page = pages(book, prepared).single()
            assertEquals(book.coverPath, page.images.single().resourcePath)
            assertFalse(page.fullPageArtwork)
        }
    }

    @Test
    fun 多看显式全屏按整纸比例选窄版且同等条件优先原扩展名() {
        val entries = coverEntries(flags = "duokan-page-fullscreen")
        entries["OPS/cover~slim.jpg"] = jpeg(8, 8)
        fixture(entries) { book, resources ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter)
            val paper = androidx.compose.ui.geometry.Rect(-50f, 0f, 150f, 200f)
            val prepared = resources.prepareWithMetadata(chapter, styled, IntSize(100, 200),
                probeArchive = { book.probeImageResource(it) }, paper = paper) { book.readResource(it) }
            val page = paginateChapterWithImageMetadata(chapter, styled.root, 100, 200, measurer(), checkCancellation = {},
                imageMetadataFor = prepared.metadata::get, fullscreenVariant = prepared.fullscreenVariant,
                paperBounds = paper, imageFor = prepared.bitmaps::get).single()
            assertEquals("OPS/cover~slim.jpg", page.images.single().resourcePath)
        }
        entries["OPS/cover~slim.jpg"] = jpeg(4, 8)
        fixture(entries) { book, resources ->
            assertEquals("OPS/cover~slim.png", pages(book, prepare(book, resources)).single().images.single().resourcePath)
        }
    }

    @Test
    fun 普通单图横竖屏均保留原图() {
        val entries = bookEntries(flags = "").toMutableMap()
        entries["OPS/chapter.xhtml"] = "<html><body><img src='art.png'/></body></html>".encodeToByteArray()
        entries["OPS/art.png"] = entries.remove("OPS/cover.png")!!
        entries["OPS/art~slim.png"] = entries.remove("OPS/cover~slim.png")!!
        fixture(entries) { book, resources ->
            val portrait = pages(book, prepare(book, resources)).single().images.single()
            assertEquals("OPS/art.png", portrait.resourcePath)
            assertNull(portrait.fullPagePaint)
            val viewport = IntSize(150, 100)
            val landscape = pages(book, prepare(book, resources, viewport), viewport).single().images.single()
            assertEquals("OPS/art.png", landscape.resourcePath)
            assertNull(landscape.fullPagePaint)
        }
    }

    @Test
    fun 普通带尺寸插图在原图比例更匹配时按正文排版() {
        val entries = bookEntries(flags = "").toMutableMap()
        entries["OPS/chapter.xhtml"] = "<html><body><img width='100%' src='art.png'/></body></html>".encodeToByteArray()
        entries["OPS/art.png"] = entries.remove("OPS/cover.png")!!
        entries["OPS/art~slim.png"] = entries.remove("OPS/cover~slim.png")!!
        fixture(entries) { book, resources ->
            val viewport = IntSize(150, 100)
            val pages = pages(book, prepare(book, resources, viewport), viewport)
            assertTrue(pages.none { it.fullPageArtwork })
            assertEquals("OPS/art.png", pages.flatMap { it.images }.single().resourcePath)
        }
    }

    @Test
    fun 多看全屏窄版不可解码时回退原图() {
        val entries = coverEntries(flags = "duokan-page-fullscreen")
        entries["OPS/cover~slim.png"] = entries.getValue("OPS/cover~slim.png").copyOf(24)
        fixture(entries) { book, resources ->
            val page = pages(book, prepare(book, resources)).single()
            val image = page.images.single()
            assertEquals("OPS/cover.png", image.resourcePath)
            assertTrue(assertNotNull(image.fullPagePaint).contain)
            assertTrue(page.isStandaloneImage && !page.isCssFullPageImage)
            assertEquals(85f, image.rect.width, .01f)
            assertEquals(0xff386641.toInt(), paint(page).getRGB(50, 100))
        }
    }

    @Test
    fun 混排链接缩略图画廊和叠图不自动换封面() {
        for (html in listOf("<p>说明</p>$svgCover", "<a href='#p'>$svgCover</a>",
            "<a href='#p'><img src='cover.png'/></a>", "<div style='width:40%'><img src='cover.png'/></div>",
            "<div style='width:40%'>$svgCover</div>", "<div class='duokan-image-gallery'>$svgCover</div>",
            "<img src='cover.png' width='32' height='48'/>", svgCover.replace("width=\"1000\"", "width=\"100\""),
            svgCover.replace("</svg>", "<rect width='40' height='40'/></svg>"))) {
            fixture(coverEntries(html)) { book, resources ->
                val prepared = prepare(book, resources)
                assertNull(prepared.fullscreenVariant, html)
                assertFalse("OPS/cover~slim.png" in prepared.metadata)
                assertTrue(pages(book, prepared).none { it.fullPageArtwork }, html)
            }
        }
    }

    @Test
    fun 窗口适配保留原图且直引声明封面的同名窄版铺满整纸() {
        fixture(coverEntries(flags = "duokan-page-fitwindow duokan-page-fullscreen")) { book, resources ->
            val image = pages(book, prepare(book, resources)).single().images.single()
            assertEquals("OPS/cover.png", image.resourcePath)
            assertTrue(assertNotNull(image.fullPagePaint).contain)
        }
        val entries = coverEntries(svgCover.replace("cover.png", "cover~slim.png"))
        entries["OPS/cover~slim.png"] = png(720, 1600, 0xff7353a5.toInt())
        fixture(entries) { book, resources ->
            val page = pages(book, prepare(book, resources)).single()
            val image = page.images.single()
            assertTrue(page.fullPageArtwork)
            assertTrue(assertNotNull(image.fullPagePaint).fill)
            assertEquals("OPS/cover~slim.png", image.resourcePath)
            assertEquals(0xff7353a5.toInt(), paint(page).getRGB(0, 0))
        }
    }

    @Test
    fun `真实Session选slim并保持图片叶CFI原文offset及实际紫色绘图`() = fixture(bookEntries()) { book, resources ->
        val chapter = book.loadChapter(0)
        val resolver = createFontFamilyResolver()
        val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)
        val original = paginateChapter(chapter, prepareChapterStyles(chapter).root, 100, 200, measurer) { null }.single()
        val job = Job(coroutineContext[Job])
        val fonts = BookFonts { null }
        val reader = ReaderSession(book, { error("正式会话不能绕过准备器") }, fonts, lazyOf(resolver),
            CoroutineScope(coroutineContext + job), imageResources = resources)
        try {
            reader.setViewport(IntSize(100, 200), measurer)
            val page = awaitPage(reader)
            val image = page.images.single()
            assertEquals("OPS/cover~slim.png", image.resourcePath)
            val bitmap = assertNotNull(image.bitmap)
            assertEquals(IntSize(4, 8), IntSize(bitmap.width, bitmap.height))
            assertEquals(original.firstCfi, page.firstCfi)
            assertEquals(original.endCfi, page.endCfi)
            assertEquals(original.images.single().domPath, image.domPath)
            assertEquals(original.images.single().cfi, image.cfi)
            assertEquals(original.sourceText, page.sourceText)
            assertEquals(original.firstOffset, page.firstOffset)
            assertEquals(original.endOffset, page.endOffset)
            val cfiIndex = ChapterCfiIndex(chapter)
            assertEquals(DocumentPoint(assertNotNull(image.domPath), null), cfiIndex.resolve(assertNotNull(image.cfi)))
            assertEquals(image.cfi, page.hitTest(image.rect.center, cfiIndex)?.cfi)
            assertEquals(0xff7353a5.toInt(), paint(page).getRGB(50, 100))
        } finally { job.cancelAndJoin(); fonts.close() }
    }

    @Test
    fun `真实原始元数据区分条目缺失坏图与可解码像素`() = fixture(bookEntries()) { book, resources ->
        val absent = book.probeImageResource("OPS/absent.png")
        assertEquals(false, absent.entryExists)
        assertNull(absent.headerReadable)
        assertNull(absent.intrinsicSize)
        val header = book.probeImageResource("OPS/cover.png")
        assertEquals(true, header.entryExists)
        assertEquals(true, header.headerReadable)
        assertEquals(IntSize(12, 8), header.intrinsicSize)
        val prepared = prepare(book, resources)
        assertNotNull(prepared.bitmaps["OPS/cover.png"])
        assertNotNull(prepared.bitmaps["OPS/cover~slim.png"])
    }

    @Test
    fun `真实缺封面与fullscreen准备布局共用裁空白后的最终URL`() {
        val raw = "  /Missing/Cover%20Card.PNG?rev=1#part  "
        val expected = raw.trim()
        for (flags in listOf("", "duokan-page-fullscreen")) {
            fixture(bookEntries(flags = flags, source = raw)) { book, resources ->
                val prepared = prepare(book, resources)
                assertTrue(expected in prepared.metadata)
                assertTrue(prepared.metadata.keys.all { it == it.trim() })
                if (flags.isEmpty()) assertNull(prepared.fullscreenVariant)
                else assertEquals(expected, assertNotNull(prepared.fullscreenVariant).originalPath)
                assertEquals(expected, pages(book, prepared).single().images.single().resourcePath)
            }
        }
    }

    @Test
    fun `原图有条目但无尺寸的固定fullscreen仍可使用slim`() {
        val entries = bookEntries(layout = "fixed-page").toMutableMap()
        entries["OPS/cover.png"] = byteArrayOf(0, 1, 2)
        fixture(entries) { book, resources ->
            val prepared = prepare(book, resources)
            val facts = prepared.metadata.getValue("OPS/cover.png")
            assertEquals(true, facts.entryExists)
            assertEquals(true, facts.headerReadable)
            assertNull(facts.intrinsicSize)
            assertNull(prepared.bitmaps["OPS/cover.png"])
            val page = pages(book, prepared).single()
            assertEquals("OPS/cover~slim.png", page.images.single().resourcePath)
            assertFalse(page.images.single().drawMissingPlaceholder)
            assertEquals(0xff7353a5.toInt(), paint(page).getRGB(50, 100))
        }
    }

    @Test
    fun `固定页原条目缺失不能被现存slim救活`() {
        for (layout in listOf("fixed-page", "comics-frame", "transverse-comic")) {
            val entries = bookEntries(layout = layout, source = "/OPS/cover.png").toMutableMap().apply { remove("OPS/cover.png") }
            fixture(entries) { book, resources ->
                val prepared = prepare(book, resources)
                assertEquals(false, prepared.metadata.getValue("/OPS/cover.png").entryExists)
                assertNull(prepared.fullscreenVariant)
                assertFalse("OPS/cover~slim.png" in prepared.bitmaps)
                val image = pages(book, prepared).single().images.single()
                assertNull(image.bitmap)
                assertTrue(image.drawMissingPlaceholder)
                assertNotNull(image.cfi)
            }
        }
    }

    @Test
    fun `固定原条目超过完整读取上限仍以真实头尺寸选择slim`() {
        val entries = bookEntries(layout = "fixed-page", pageSize = IntSize(100, 200)).toMutableMap()
        val original = entries.getValue("OPS/cover.png")
        entries["OPS/cover.png"] = ByteArray(MAX_EPUB_RESOURCE_BYTES.toInt() + 1).also { original.copyInto(it) }
        fixture(entries) { book, resources ->
            assertNull(book.readResource("OPS/cover.png"))
            val facts = book.probeImageResource("OPS/cover.png")
            assertEquals(true, facts.entryExists)
            assertEquals(true, facts.headerReadable)
            assertEquals(IntSize(12, 8), facts.intrinsicSize)
            val prepared = prepare(book, resources)
            assertNull(prepared.bitmaps["OPS/cover.png"])
            val page = pages(book, prepared).single()
            assertEquals("OPS/cover~slim.png", page.images.single().resourcePath)
            assertFalse(page.images.single().drawMissingPlaceholder)
            assertEquals(0xff7353a5.toInt(), paint(page).getRGB(50, 100))
        }
    }

    @Test
    fun `真实ZIP的JPEG尺寸在头上限之外时保留存在性并允许候选`() {
        val entries = bookEntries(layout = "fixed-page").toMutableMap()
        entries["OPS/cover.png"] = ByteArray(EPUB_IMAGE_HEADER_BYTES + 32).also {
            it[0] = 0xff.toByte(); it[1] = 0xd8.toByte()
            val offset = EPUB_IMAGE_HEADER_BYTES + 1
            byteArrayOf(0xff.toByte(), 0xc0.toByte(), 0, 8, 8, 0, 8, 0, 12).copyInto(it, offset)
        }
        fixture(entries) { book, resources ->
            val facts = book.probeImageResource("OPS/cover.png")
            assertEquals(true, facts.entryExists)
            assertEquals(true, facts.headerReadable)
            assertNull(facts.intrinsicSize)
            assertEquals("OPS/cover~slim.png", pages(book, prepare(book, resources)).single().images.single().resourcePath)
        }
    }

    @Test
    fun `候选条目存在但头不可解析时保留原图且不解码候选`() {
        for (candidate in listOf(byteArrayOf(0, 1, 2), "<svg width='4' height='8'/>".encodeToByteArray())) {
            val entries = bookEntries().toMutableMap().apply { put("OPS/cover~slim.png", candidate) }
            val decodes = AtomicInteger()
            fixture(entries, decode = { decodes.incrementAndGet(); decode(it) }) { book, resources ->
                val prepared = prepare(book, resources)
                val facts = prepared.metadata.getValue("OPS/cover~slim.png")
                assertEquals(true, facts.entryExists)
                assertEquals(true, facts.headerReadable)
                assertNull(facts.intrinsicSize)
                assertEquals(1, decodes.get())
                val page = pages(book, prepared).single()
                assertEquals("OPS/cover.png", page.images.single().resourcePath)
                assertEquals(0xff386641.toInt(), paint(page).getRGB(50, 100))
            }
        }
    }

    @Test
    fun `候选ZIP头不可读时记录存在性并保留原图`() = fixture(bookEntries(), corrupt = "OPS/cover~slim.png") { book, resources ->
        val prepared = prepare(book, resources)
        val facts = prepared.metadata.getValue("OPS/cover~slim.png")
        assertEquals(true, facts.entryExists)
        assertEquals(false, facts.headerReadable)
        assertNull(facts.intrinsicSize)
        assertFalse("OPS/cover~slim.png" in prepared.bitmaps)
        val page = pages(book, prepared).single()
        assertEquals("OPS/cover.png", page.images.single().resourcePath)
        assertEquals(0xff386641.toInt(), paint(page).getRGB(50, 100))
    }

    @Test
    fun `候选头有尺寸但像素不可解码时回退原图并绘制原图像素`() {
        val entries = bookEntries().toMutableMap()
        entries["OPS/cover~slim.png"] = entries.getValue("OPS/cover~slim.png").copyOf(24)
        fixture(entries) { book, resources ->
            val prepared = prepare(book, resources)
            val facts = prepared.metadata.getValue("OPS/cover~slim.png")
            assertEquals(true, facts.entryExists)
            assertEquals(true, facts.headerReadable)
            assertEquals(IntSize(4, 8), facts.intrinsicSize)
            assertNotNull(prepared.bitmaps["OPS/cover.png"])
            assertNull(prepared.bitmaps["OPS/cover~slim.png"])
            val page = pages(book, prepared).single()
            val image = page.images.single()
            assertEquals("OPS/cover.png", image.resourcePath)
            assertEquals(prepared.bitmaps["OPS/cover.png"], image.bitmap)
            assertFalse(image.drawMissingPlaceholder)
            assertEquals(100f, image.rect.width)
            assertEquals(100f * 8 / 12, image.rect.height, .01f)
            assertEquals(100f, image.rect.center.y, .01f)
            assertEquals(0xffffffff.toInt(), paint(page).getRGB(50, 10))
            assertEquals(0xff386641.toInt(), paint(page).getRGB(50, 100))
        }
    }

    @Test
    fun `固定原图存在但坏图且缺候选时仍保留空白整页`() {
        val entries = bookEntries(layout = "fixed-page", withSlim = false).toMutableMap()
        entries["OPS/cover.png"] = byteArrayOf(0, 1, 2)
        fixture(entries) { book, resources ->
            val image = pages(book, prepare(book, resources)).single().images.single()
            assertNull(image.bitmap)
            assertFalse(image.drawMissingPlaceholder)
            assertEquals(100f, image.rect.width)
            assertEquals(200f, image.rect.height)
        }
    }

    @Test
    fun `缺原图的相对src不重新归一化误命中同目录slim`() {
        val entries = bookEntries().toMutableMap().apply { remove("OPS/cover.png") }
        fixture(entries) { book, resources ->
            val prepared = prepare(book, resources)
            assertEquals("cover~slim.png", prepared.fullscreenVariant?.slimPath)
            assertEquals(false, prepared.metadata.getValue("cover~slim.png").entryExists)
            assertFalse("OPS/cover~slim.png" in prepared.bitmaps)
            assertNull(pages(book, prepared).single().images.single().bitmap)
        }
    }

    @Test
    fun `缺原图但src为归档根键时显式fullscreen可选择存在的slim`() {
        val entries = bookEntries(source = "/OPS/cover.png").toMutableMap().apply { remove("OPS/cover.png") }
        fixture(entries) { book, resources ->
            val page = pages(book, prepare(book, resources)).single()
            assertEquals("/OPS/cover~slim.png", page.images.single().resourcePath)
            assertNotNull(page.images.single().bitmap)
        }
    }

    @Test
    fun `slim等距与较远时均保留原图且不额外解码候选`() {
        for (viewport in listOf(IntSize(100, 100), IntSize(150, 100))) {
            val decodes = AtomicInteger()
            fixture(bookEntries(), decode = { decodes.incrementAndGet(); decode(it) }) { book, resources ->
                val page = pages(book, prepare(book, resources, viewport), viewport).single()
                assertEquals("OPS/cover.png", page.images.single().resourcePath)
                assertEquals(1, decodes.get())
                assertEquals(0xff386641.toInt(), paint(page).getRGB(viewport.width / 2, viewport.height / 2))
            }
        }
    }

    @Test
    fun `全屏比例比较消费资源头而不消费缩略位图宽高`() {
        val decodes = AtomicInteger()
        fixture(bookEntries(), decode = { bytes ->
            decodes.incrementAndGet()
            val image = assertNotNull(decode(bytes))
            // 模拟整数下采样：原图位图比例为 2，候选若被解码则为 1；原始比例分别为 1.5 和 0.5。
            ImageBitmap(if (image.width == 12) 2 else 1, 1)
        }) { book, resources ->
            val viewport = IntSize(110, 100)
            val prepared = prepare(book, resources, viewport)
            assertEquals(IntSize(12, 8), prepared.metadata.getValue("OPS/cover.png").intrinsicSize)
            assertEquals(IntSize(4, 8), prepared.metadata.getValue("OPS/cover~slim.png").intrinsicSize)
            val image = pages(book, prepared, viewport).single().images.single()
            assertEquals("OPS/cover.png", image.resourcePath)
            assertEquals(2, assertNotNull(image.bitmap).width)
            assertEquals(1, decodes.get())
        }
    }

    @Test
    fun `固定扩展比例优先而显式OPF及vertical comic回退使用视口`() {
        for (layout in listOf("fixed-page", "comics-frame", "transverse-comic")) {
            fixture(bookEntries(layout = layout)) { book, resources ->
                assertEquals("OPS/cover.png", pages(book, prepare(book, resources)).single().images.single().resourcePath)
            }
        }
        for (layout in listOf("reflow", "vertical-comic")) {
            fixture(bookEntries(layout = layout)) { book, resources ->
                assertEquals("OPS/cover~slim.png", pages(book, prepare(book, resources)).single().images.single().resourcePath)
            }
        }
        fixture(bookEntries(layout = "fixed-page", pageSize = IntSize(0, 200))) { book, resources ->
            assertEquals("OPS/cover~slim.png", pages(book, prepare(book, resources)).single().images.single().resourcePath)
        }
    }

    @Test
    fun `contain自动与vertical comic自动分支均不准备候选且旧调用保持兼容`() {
        for ((flags, layout) in listOf("duokan-page-fitwindow" to null,
            "duokan-page-fullscreen duokan-page-fitwindow" to null, "" to null, "" to "vertical-comic",
            "duokan-page-fitwindow" to "fixed-page", "duokan-page-fullscreen duokan-page-fitwindow" to "fixed-page")) {
            fixture(bookEntries(flags = flags, layout = layout)) { book, resources ->
                val prepared = prepare(book, resources)
                assertNull(prepared.fullscreenVariant)
                assertFalse("OPS/cover~slim.png" in prepared.metadata)
                val chapter = book.loadChapter(0)
                val styled = prepareChapterStyles(chapter)
                val measurer = measurer()
                val old = resources.prepare(chapter.path, styled) { book.readResource(it) }
                val public = paginateChapter(chapter, styled.root, 100, 200, measurer, imageFor = old::get)
                val internal = paginateChapterWithCancellation(chapter, styled.root, 100, 200, measurer,
                    { null }, true, {}, null, null, old::get)
                assertEquals("OPS/cover.png", pages(book, prepared).single().images.single().resourcePath)
                assertEquals(public.map { it.firstCfi }, internal.map { it.firstCfi })
                assertSame(old["OPS/cover.png"], internal.single().images.single().bitmap)
            }
        }
    }

    @Test
    fun `普通reflow元数据消费原始几何且旧公开入口保持缩略几何与图片叶CFI`() {
        val entries = bookEntries(flags = "").toMutableMap()
        entries["OPS/chapter.xhtml"] = """<html><body><p>前文</p><p><img src="cover.png"/></p><p>后文</p></body></html>""".encodeToByteArray()
        fixture(entries, decode = { bytes -> assertNotNull(decode(bytes)); ImageBitmap(3, 2) }) { book, resources ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter)
            val measurer = measurer()
            val old = resources.prepare(chapter.path, styled) { book.readResource(it) }
            val legacy = paginateChapter(chapter, styled.root, 100, 200, measurer, imageFor = old::get)
            val legacyImage = legacy.flatMap { it.images }.single()
            assertEquals(3f, legacyImage.contentRect.width)
            assertEquals(2f, legacyImage.contentRect.height)
            // 独立完整解码原图，经旧公开入口建立几何基线，不消费待验证的元数据。
            val baseline = paginateChapter(chapter, styled.root, 100, 200, measurer) { path ->
                book.readResource(path)?.let(::decode)
            }
            val originalBitmap = assertNotNull(baseline.flatMap { it.images }.single().bitmap)
            assertEquals(IntSize(12, 8), IntSize(originalBitmap.width, originalBitmap.height))
            val prepared = prepare(book, resources)
            assertNull(prepared.fullscreenVariant)
            assertFalse("OPS/cover~slim.png" in prepared.metadata)
            assertFalse("OPS/cover~slim.png" in prepared.bitmaps)
            assertEquals(IntSize(12, 8), prepared.metadata.getValue("OPS/cover.png").intrinsicSize)
            val current = pages(book, prepared)
            assertEquals(baseline.size, current.size)
            for ((before, after) in baseline.zip(current)) {
                assertEquals(before.sourceText, after.sourceText)
                assertEquals(before.firstOffset, after.firstOffset)
                assertEquals(before.endOffset, after.endOffset)
                assertEquals(before.firstCfi, after.firstCfi)
                assertEquals(before.endCfi, after.endCfi)
                assertEquals(before.lines.map { it.rect }, after.lines.map { it.rect })
                assertEquals(before.lines.map { it.firstCfi to it.endCfi }, after.lines.map { it.firstCfi to it.endCfi })
                assertEquals(before.images.map { it.copy(bitmap = null) }, after.images.map { it.copy(bitmap = null) })
            }
            val image = current.flatMap { it.images }.single()
            assertEquals(12f, image.contentRect.width)
            assertEquals(8f, image.contentRect.height)
            val thumbnail = assertNotNull(image.bitmap)
            assertEquals(IntSize(3, 2), IntSize(thumbnail.width, thumbnail.height))
            assertEquals(legacyImage.domPath, image.domPath)
            assertEquals(legacyImage.anchorOffset, image.anchorOffset)
            assertEquals(legacyImage.cfi, image.cfi)
            assertNotNull(image.cfi)
            assertTrue(current.joinToString("") { it.sourceText }.contains("前文"))
            assertTrue(current.joinToString("") { it.sourceText }.contains("后文"))
        }
    }

    @Test
    fun `候选不改写背景边框键也不对所有图片猜测slim`() {
        val entries = bookEntries().toMutableMap()
        entries["OPS/chapter.xhtml"] = """<html><body style="background-image:url(paper.png);border:2px solid;border-image:url(frame.png) 1"><img src="cover.png"/></body></html>""".encodeToByteArray()
        entries["OPS/paper.png"] = png(2, 2, 0xff112233.toInt())
        entries["OPS/frame.png"] = png(3, 3, 0xff334455.toInt())
        fixture(entries) { book, resources ->
            val probes = mutableListOf<String>()
            val chapter = book.loadChapter(0)
            val prepared = resources.prepareWithMetadata(chapter, prepareChapterStyles(chapter), IntSize(100, 200),
                probeArchive = { probes.add(it); book.probeImageResource(it) }) { book.readResource(it) }
            assertTrue("OPS/paper.png" in prepared.bitmaps)
            assertTrue("OPS/frame.png" in prepared.bitmaps)
            assertFalse("OPS/paper~slim.png" in probes)
            assertFalse("OPS/frame~slim.png" in probes)
            assertEquals(1, probes.count { it == "OPS/cover~slim.png" })
        }
    }

    @Test
    fun `远程与data的正式准备不派生候选HTTP或ZIP请求`() {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val bytes = png(12, 8, 0xff386641.toInt())
        server.createContext("/") { exchange ->
            requests.incrementAndGet()
            try { exchange.sendResponseHeaders(200, bytes.size.toLong()); exchange.responseBody.use { it.write(bytes) } }
            finally { exchange.close() }
        }
        server.start()
        try {
            val remote = "http://127.0.0.1:${server.address.port}/cover.png"
            val inline = "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes)
            for (source in listOf(remote, inline)) {
                fixture(bookEntries(source = source)) { book, resources ->
                    val chapter = book.loadChapter(0)
                    val prepared = resources.prepareWithMetadata(chapter, prepareChapterStyles(chapter), IntSize(100, 200),
                        probeArchive = { error("远程和data不应探测ZIP：$it") }) { error("远程和data不应读ZIP：$it") }
                    assertNull(prepared.fullscreenVariant)
                    assertTrue(prepared.metadata.isEmpty())
                    assertEquals(source, pages(book, prepared).single().images.single().resourcePath)
                    assertNotNull(pages(book, prepared).single().images.single().bitmap)
                }
            }
            assertEquals(1, requests.get())
        } finally { server.stop(0) }
    }

    @Test
    fun `候选与作者背景同源时只解码一次且保持原键`() {
        val decodes = AtomicInteger()
        val entries = bookEntries().toMutableMap()
        entries["OPS/chapter.xhtml"] = """<html><body style="background-image:url('cover~slim.png')"><img src="cover.png"/></body></html>""".encodeToByteArray()
        fixture(entries, decode = { decodes.incrementAndGet(); decode(it) }) { book, resources ->
            val prepared = prepare(book, resources)
            assertEquals(2, decodes.get())
            assertSame(prepared.bitmaps["OPS/cover~slim.png"], pages(book, prepared).single().images.single().bitmap)
        }
    }

    @Test
    fun `原图解析为实际条目键但slim不能额外按大小写修复`() {
        val entries = bookEntries().toMutableMap()
        entries["OPS/cover~SLIM.png"] = entries.remove("OPS/cover~slim.png")!!
        fixture(entries) { book, resources ->
            assertEquals("OPS/cover.png", book.probeImageResource("ops/COVER.png").sourceKey)
            val prepared = prepare(book, resources)
            assertEquals("OPS/cover~SLIM.png", prepared.metadata.getValue("OPS/cover~slim.png").sourceKey)
            assertEquals("OPS/cover.png", pages(book, prepared).single().images.single().resourcePath)
            assertFalse("OPS/cover~slim.png" in prepared.bitmaps)
        }
    }

    @Test
    fun `真实ZIP编码相对路径与大小写先解析原图再从实际键派生候选`() {
        val entries = bookEntries(source = "../images/%E5%B0%81%20%E9%9D%A2.png?rev=1#crop").toMutableMap()
        entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString()
            .replace("href=\"chapter.xhtml\"", "href=\"Text/chapter.xhtml\"").encodeToByteArray()
        entries["OPS/Text/chapter.xhtml"] = entries.remove("OPS/chapter.xhtml")!!
        entries["OPS/Images/封 面.PNG"] = entries.remove("OPS/cover.png")!!
        entries["OPS/Images/封 面~slim.PNG"] = entries.remove("OPS/cover~slim.png")!!
        fixture(entries) { book, resources ->
            val prepared = prepare(book, resources)
            assertEquals("OPS/Images/封 面.PNG", prepared.metadata.getValue("OPS/Images/封 面.PNG").sourceKey)
            assertEquals("OPS/Images/封 面.PNG", prepared.fullscreenVariant?.originalPath)
            assertEquals("OPS/Images/封 面~slim.PNG", prepared.fullscreenVariant?.slimPath)
            val chapter = book.loadChapter(0)
            val original = paginateChapter(chapter, prepareChapterStyles(chapter).root, 100, 200, measurer()).single()
            val page = pages(book, prepared).single()
            assertEquals("OPS/Images/封 面~slim.PNG", page.images.single().resourcePath)
            assertEquals(original.firstCfi, page.firstCfi)
            assertEquals(original.images.single().domPath, page.images.single().domPath)
            assertEquals(0xff7353a5.toInt(), paint(page).getRGB(50, 100))
        }
    }

    @Test
    fun `已完成元数据与分页不再调用准备回调也不依赖已取消的准备context`() = fixture(bookEntries()) { book, resources ->
        val chapter = book.loadChapter(0)
        val owner = Job()
        var callbackOpen = true
        var reads = 0
        var probes = 0
        val prepared = withContext(owner) {
            resources.prepareWithMetadata(chapter, prepareChapterStyles(chapter), IntSize(100, 200),
                probeArchive = { check(callbackOpen); probes++; book.probeImageResource(it) }) {
                check(callbackOpen); reads++; book.readResource(it)
            }
        }
        callbackOpen = false
        owner.cancel()
        val counts = probes to reads
        val page = pages(book, prepared).single()
        assertEquals("OPS/cover~slim.png", page.images.single().resourcePath)
        assertEquals(IntSize(4, 8), prepared.metadata.getValue("OPS/cover~slim.png").intrinsicSize)
        assertEquals(0xff7353a5.toInt(), paint(page).getRGB(50, 100))
        assertEquals(counts, probes to reads)
    }

    @Test
    fun `ZIP坏压缩条目存在但头不可读且后续探测仍正常`() {
        fixture(bookEntries(layout = "fixed-page"), corrupt = "OPS/cover.png") { book, resources ->
            val facts = book.probeImageResource("OPS/cover.png")
            assertEquals(true, facts.entryExists)
            assertEquals(false, facts.headerReadable)
            assertNull(facts.intrinsicSize)
            assertEquals(IntSize(4, 8), book.probeImageResource("OPS/cover~slim.png").intrinsicSize)
            assertEquals("OPS/cover~slim.png", pages(book, prepare(book, resources)).single().images.single().resourcePath)
        }
    }

    @Test
    fun `头读取取消关闭source且不把取消写成缺图元数据`() = fixture(bookEntries()) { book, _ ->
        val cancelled = CancellationException("取消资源头")
        var checks = 0
        assertSame(cancelled, assertFailsWith<CancellationException> {
            book.probeImageResource("OPS/cover.png") { if (++checks == 4) throw cancelled }
        })
        assertEquals(IntSize(12, 8), book.probeImageResource("OPS/cover.png").intrinsicSize)
    }

    @Test
    fun `旧准备与新准备共享在途解码且取消旧等待者不破坏新结果`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val decodes = AtomicInteger()
        fixture(bookEntries(), decode = { bytes ->
            if (decodes.incrementAndGet() == 1) { started.complete(Unit); check(release.await(5, TimeUnit.SECONDS)) }
            decode(bytes)
        }) { book, resources ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter)
            val old = async { resources.prepare(chapter.path, styled) { book.readResource(it) } }
            try {
                withTimeout(3_000) { started.await() }
                val current = async(start = CoroutineStart.UNDISPATCHED) { prepare(book, resources) }
                repeat(4) { yield() }
                old.cancelAndJoin()
                release.countDown()
                val prepared = withTimeout(3_000) { current.await() }
                assertEquals(2, decodes.get())
                assertNotNull(prepared.bitmaps["OPS/cover.png"])
                assertNotNull(prepared.bitmaps["OPS/cover~slim.png"])
            } finally { release.countDown(); old.cancelAndJoin() }
        }
    }

    @Test
    fun `资源准备取消不能发布部分元数据而后续同书仍可准备`() = fixture(bookEntries()) { book, resources ->
        val chapter = book.loadChapter(0)
        val cancelled = CancellationException("取消资源准备")
        assertSame(cancelled, assertFailsWith<CancellationException> {
            resources.prepareWithMetadata(chapter, prepareChapterStyles(chapter), IntSize(100, 200),
                probeArchive = { throw cancelled }) { book.readResource(it) }
        })
        assertEquals("OPS/cover~slim.png", pages(book, prepare(book, resources)).single().images.single().resourcePath)
    }

    @Test
    fun `Session改宽丢弃旧全屏目标和迟到解码`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        fixture(bookEntries(), decode = { bytes ->
            if (calls.incrementAndGet() == 1) { started.complete(Unit); check(release.await(5, TimeUnit.SECONDS)) }
            decode(bytes)
        }) { book, resources ->
            val resolver = createFontFamilyResolver()
            val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)
            val job = Job(coroutineContext[Job])
            val fonts = BookFonts { null }
            val reader = ReaderSession(book, { error("不能绕过资源准备") }, fonts, lazyOf(resolver),
                CoroutineScope(coroutineContext + job), imageResources = resources)
            try {
                reader.setViewport(IntSize(100, 200), measurer)
                withTimeout(3_000) { started.await() }
                reader.setViewport(IntSize(150, 100), measurer)
                release.countDown()
                val page = awaitPage(reader)
                assertEquals(150, page.viewportWidth)
                assertEquals(100, page.viewportHeight)
                assertEquals("OPS/cover.png", page.images.single().resourcePath)
                assertEquals(0xff386641.toInt(), paint(page).getRGB(75, 50))
                assertNotNull(reader.currentCfi)
            } finally { release.countDown(); job.cancelAndJoin(); fonts.close() }
        }
    }
}

private fun fixture(
    entries: Map<String, ByteArray>,
    corrupt: String? = null,
    decode: (ByteArray) -> ImageBitmap? = ::decode,
    test: suspend CoroutineScope.(EpubBook, ReaderImageResources) -> Unit,
) = withEpubBook(entries, corrupt) { book -> runBlocking {
    val directory = Files.createTempDirectory("s71-images-").toString().toPath()
    val resources = ReaderImageResources(directory, decode)
    try { test(book, resources) } finally { resources.close(); FileSystem.SYSTEM.deleteRecursively(directory) }
} }

private suspend fun prepare(book: EpubBook, resources: ReaderImageResources, viewport: IntSize = IntSize(100, 200)): ReaderPreparedImages {
    val chapter = book.loadChapter(0)
    return resources.prepareWithMetadata(chapter, prepareChapterStyles(chapter), viewport,
        probeArchive = { book.probeImageResource(it) }) { book.readResource(it) }
}

private fun pages(book: EpubBook, images: ReaderPreparedImages, viewport: IntSize = IntSize(100, 200)): List<ReaderPage> {
    val chapter = book.loadChapter(0)
    return paginateChapterWithImageMetadata(chapter, prepareChapterStyles(chapter).root, viewport.width, viewport.height,
        measurer(), checkCancellation = {}, imageMetadataFor = images.metadata::get, fullscreenVariant = images.fullscreenVariant,
        imageFor = images.bitmaps::get)
}

private fun measurer() = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

private suspend fun awaitPage(reader: ReaderSession): ReaderPage = withTimeout(3_000) {
    while (reader.currentPage == null) { check(!reader.currentChapterFailed); delay(1) }
    checkNotNull(reader.currentPage)
}

private const val svgCover = """<svg xmlns="http://www.w3.org/2000/svg" width="100%" height="100%" viewBox="0 0 1000 1333" preserveAspectRatio="xMidYMid meet"><image width="1000" height="1333" href="cover.png"/></svg>"""

private fun coverEntries(html: String = svgCover, flags: String = "") = bookEntries(flags = flags).toMutableMap().apply {
    put("OPS/book.opf", getValue("OPS/book.opf").decodeToString().replace("</manifest>",
        """<item id="art" href="cover.png" media-type="image/png" properties="cover-image"/></manifest>""").encodeToByteArray())
    put("OPS/chapter.xhtml", "<html><body><div>$html</div></body></html>".encodeToByteArray())
}

private fun bookEntries(
    flags: String = "duokan-page-fullscreen",
    layout: String? = null,
    source: String = "cover.png",
    withSlim: Boolean = true,
    pageSize: IntSize = IntSize(300, 200),
): Map<String, ByteArray> = buildMap {
    put("META-INF/container.xml", "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>".encodeToByteArray())
    put("OPS/book.opf", """<package><manifest><item id="c" href="chapter.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c" properties="$flags"/></spine></package>""".encodeToByteArray())
    put("OPS/chapter.xhtml", """<html><body><svg xmlns="http://www.w3.org/2000/svg"><image id="cover" href="$source"/></svg></body></html>""".encodeToByteArray())
    put("OPS/cover.png", png(12, 8, 0xff386641.toInt()))
    if (withSlim) put("OPS/cover~slim.png", png(4, 8, 0xff7353a5.toInt()))
    if (layout != null) put("META-INF/duokan-extension.xml", """<duokan-extension><display-options><layout value="$layout"/><option name="page-width" value="${pageSize.width}"/><option name="page-height" value="${pageSize.height}"/></display-options></duokan-extension>""".encodeToByteArray())
}

private fun png(width: Int, height: Int, color: Int): ByteArray = ByteArrayOutputStream().also { output ->
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until height) for (x in 0 until width) image.setRGB(x, y, color)
    check(ImageIO.write(image, "png", output))
}.toByteArray()

private fun jpeg(width: Int, height: Int): ByteArray = ByteArrayOutputStream().also { output ->
    check(ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "jpg", output))
}.toByteArray()

private fun decode(bytes: ByteArray): ImageBitmap? = runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()

private fun paint(page: ReaderPage): BufferedImage = Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
    CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
        Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
        drawRect(Color.White)
        drawReaderPage(page)
    }
    surface.makeImageSnapshot().use { image ->
        checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
    }
}
