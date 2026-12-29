package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.capture.capturePalette
import dev.composeepub.demo.capture.captureProjectedChapter
import dev.composeepub.demo.capture.paginateCaptureChapter
import dev.composeepub.demo.capture.paintPng
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.ui.DisplayBoxBookSpec
import dev.composeepub.demo.ui.ReaderContentMargins
import dev.composeepub.demo.ui.ReaderCornerInfo
import dev.composeepub.demo.ui.displayBoxEntries
import dev.composeepub.demo.ui.displayBoxPng
import dev.composeepub.demo.ui.drawPaperPage
import dev.composeepub.demo.ui.readerPaperGeometry
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okio.Path.Companion.toPath
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

class FullPageImagePaperPaintTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val paperSize = IntSize(390, 844)
    private val viewport = IntSize(358, 812)

    @Test
    fun `正式原书两整页铺满纸边并保留各spine来源且第三页仍留内容边距`() {
        val input = System.getenv("COMPOSE_EPUB_FULLSCREEN_INPUT") ?: return
        val file = File(input)
        val hash = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals("ff71fe1bcab7fb02ac99167cb293a3e010d21d595a7a55ec7dc0d9297c2438ee", hash)
        val book = EpubBook.open(file.absolutePath.toPath())
        try {
            assertEquals(3, book.chapters.size)
            for (index in 0..1) assertOriginalFullPage(book, index)
            val ordinary = pages(book, 2, viewport).single()
            assertTrue(ordinary.lines.isNotEmpty())
            assertTrue(ordinary.images.all { it.fullPagePaint == null })
            assertWhiteBorder(paint(ordinary, paperSize, 3f, Offset(48f, 48f)), 48)
        } finally { book.close() }
    }

    @Test
    fun `整页JPEG按视口物理宽度等比缩小且不放大小图或缩小正文图`() {
        val original = BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB)
        val bytes = ByteArrayOutputStream().use { output ->
            check(ImageIO.write(original, "jpeg", output))
            output.toByteArray()
        }
        fun checkSize(body: String, width: Int, expected: IntSize, flags: String = "") {
            val entries = displayBoxEntries(DisplayBoxBookSpec(body, flags = flags)) + ("OPS/picture.jpg" to bytes)
            withEpubBook(entries) { book ->
                val image = pages(book, 0, IntSize(width, 500)).single().images.single()
                val bitmap = assertNotNull(image.bitmap)
                assertEquals(expected, IntSize(bitmap.width, bitmap.height))
            }
        }
        val picture = "<img src='picture.jpg'/>"
        checkSize(picture, 117, IntSize(351, 263), "duokan-page-fullscreen")
        checkSize(picture, 117, IntSize(400, 300))
        checkSize(picture, 150, IntSize(400, 300))
        checkSize("<p>正文</p>$picture", 117, IntSize(400, 300))
    }

    @Test
    fun `正式ZIP的cover与左右spread及冲突居中和fitwindow及fixed按整纸fit绘制`() {
        for (spec in listOf(
            FitSpec("duokan-page-fullscreen"),
            FitSpec("duokan-page-fullscreen-spread-left", alignment = FullPageImageAlignment.Left),
            FitSpec("duokan-page-fullscreen-spread-right", alignment = FullPageImageAlignment.Right),
            FitSpec("duokan-page-fullscreen-spread-left duokan-page-fullscreen-spread-right"),
            FitSpec("duokan-page-fitwindow", contain = true),
            FitSpec("duokan-page-fullscreen duokan-page-fitwindow", contain = true),
            FitSpec(layout = "fixed-page", contain = true),
            FitSpec("duokan-page-fullscreen-spread-right", layout = "fixed-page", alignment = FullPageImageAlignment.Right),
        )) {
            withEpubBook(entries(spec)) { book ->
                val page = pages(book, 0, IntSize(70, 60)).single()
                val image = page.images.single()
                assertEquals(ReaderFullPageImagePaint(spec.contain, spec.alignment), image.fullPagePaint)
                val before = image.copy()
                val actual = paint(page, IntSize(110, 100), 1f, Offset(7f, 13f))
                assertImageGeometry(reference(page, IntSize(110, 100), spec), actual)
                assertEquals(before, page.images.single())
                val chapter = book.loadChapter(0)
                assertEquals(image.cfi, page.hitTest(image.rect.center, ChapterCfiIndex(chapter))?.cfi)
            }
        }
    }

    @Test
    fun `非对称边距和页眉脚槽在非整数密度下仍绘至整张物理纸面`() {
        withEpubBook(entries(FitSpec("duokan-page-fullscreen"))) { book ->
            for (density in listOf(1f, 2.5f, 3f)) {
                val physical = IntSize(301, 503)
                val geometry = readerPaperGeometry(
                    physical, density, ReaderContentMargins(3f, 7f, 29f, 53f), ReaderCornerInfo(), true,
                )
                val page = pages(book, 0, geometry.viewport).single()
                assertEquals(Rect(0f, 0f, geometry.viewport.width.toFloat(), geometry.viewport.height.toFloat()), page.images.single().rect)
                assertNoWhiteEdge(paintPhysical(page, physical, density, geometry.contentOrigin))
            }
        }
    }

    @Test
    fun 双百分百单图按整张纸绘制且安全区不限制等比居中() {
        val entries = displayBoxEntries(DisplayBoxBookSpec(
            "<img src='picture.png' style='width:100%;height:100%;object-fit:fill'/>", picture = patternPng(),
        ))
        withEpubBook(entries) { book ->
            val page = pages(book, 0, IntSize(156, 72)).single()
            assertTrue(page.isCssFullPageImage)
            val paint = prepareReaderPagePaint(page, capturePalette, Rect(4f, 18f, 172f, 98f))
            for (size in listOf(IntSize(180, 120), IntSize(180, 300), IntSize(240, 120))) {
                val actual = raster(size, 1f) { drawPaperPage(page, 0f, Offset(12f, 28f), paint) }
                assertImageGeometry(reference(page, size, FitSpec(contain = true)), actual)
            }
        }
    }

    @Test
    fun 两种OPF声明可识别SVG封面而书脊回退图保留普通布局() {
        val markup = """<div><svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink"
            width="100%" height="100%" viewBox="0 0 600 800" preserveAspectRatio="none">
            <image width="600" height="800" xlink:href="images/a%20b.png"/></svg></div>"""
        val files = displayBoxEntries(DisplayBoxBookSpec(markup, picture = displayBoxPng(150, 200))).toMutableMap()
        files["OPS/images/a b.png"] = files.remove("OPS/picture.png")!!
        val opf = files.getValue("OPS/book.opf").decodeToString()
        for (version in listOf(2, 3, null)) {
            val meta = if (version == 2) "<metadata><meta name='cover' content='art'/></metadata>" else ""
            val flag = if (version == 3) "properties='cover-image'" else ""
            val item = "<item id='art' href='images/a%20b.png' media-type='image/png' $flag/>"
            files["OPS/book.opf"] = opf.replace("<manifest>", "$meta<manifest>$item").encodeToByteArray()
            withEpubBook(files) { book ->
                assertEquals("OPS/images/a b.png", book.coverPath)
                val page = pages(book, 0, viewport).single()
                assertEquals(book.coverPath, page.images.single().resourcePath)
                assertEquals(version != null, page.isStandaloneImage)
                if (version != null) assertNoWhiteEdge(paint(page, paperSize, 1f, Offset(16f, 24f)))
            }
        }
    }

    @Test
    fun 悬浮封面整纸模糊且前景居中保留圆角和阴影() {
        val original = BufferedImage(80, 120, BufferedImage.TYPE_INT_RGB)
        val red = 0xffd02030.toInt()
        for (y in 0 until 120) for (x in 0 until 80) original.setRGB(x, y, if (x < 40) red else 0xff246fa3.toInt())
        val png = ByteArrayOutputStream().use { ImageIO.write(original, "png", it); it.toByteArray() }
        val entries = displayBoxEntries(DisplayBoxBookSpec("<h3><img src='picture.png' alt='Cover'/></h3>", picture = png))
        withEpubBook(entries) { book ->
            val page = pages(book, 0, IntSize(170, 300)).single()
            val paint = prepareReaderPagePaint(page, capturePalette, Rect(4f, 22f, 198f, 390f))
            val actual = raster(IntSize(200, 400), 1f) { drawPaperPage(page, 0f, Offset(9f, 62f), paint) }
            assertTrue(page.isStandaloneImage)
            assertNoWhiteEdge(actual)
            assertEquals(red, actual.getRGB(17, 200))
            assertTrue(actual.getRGB(15, 73) != red)
            assertTrue(actual.getRGB(60, 331) and 255 < actual.getRGB(60, 380) and 255)
            val middle = actual.getRGB(100, 15) and 255
            assertTrue(middle in (actual.getRGB(80, 15) and 255) + 1 until (actual.getRGB(120, 15) and 255))
        }
    }

    @Test
    fun `全屏图和相邻作者底色跨过安全区且正文仍在原位置`() {
        val size = IntSize(180, 300)
        val safe = Rect(6f, 25f, 174f, 288f)
        val origin = safe.topLeft + Offset(10f, 30f)
        val viewport = IntSize(148, 203)
        lateinit var cover: ReaderPage
        withEpubBook(entries(FitSpec("duokan-page-fullscreen"))) { cover = pages(it, 0, viewport).single() }
        val body = displayBoxEntries(DisplayBoxBookSpec("<p>正文</p>", bodyStyle = "background:#287b4a"))
        withEpubBook(body) { book ->
            val page = pages(book, 0, viewport).single()
            val front = prepareReaderPagePaint(cover, capturePalette, safe)
            val next = prepareReaderPagePaint(page, capturePalette, safe)
            assertNoWhiteEdge(raster(size, 1f) { drawPaperPage(cover, 0f, origin, front) })
            val frame = raster(size, 1f) {
                drawPaperPage(cover, -90f, origin, front)
                drawPaperPage(page, 90f, origin, next)
            }
            for (y in listOf(0, 24, 288, 299)) {
                assertTrue(frame.getRGB(89, y) != white)
                assertEquals(0xff287b4a.toInt(), frame.getRGB(90, y))
                assertEquals(0xff287b4a.toInt(), frame.getRGB(120, y))
            }
            assertTrue((106..176).any { x -> (55..110).any { y -> frame.getRGB(x, y) != 0xff287b4a.toInt() } })
            assertEquals(0xff287b4a.toInt(), frame.getRGB(95, 25))
            assertEquals(0xff287b4a.toInt(), frame.getRGB(96, 25))
            assertEquals(0xff287b4a.toInt(), frame.getRGB(120, 287))
        }
    }

    @Test
    fun `普通块图和行内图没有整页载荷且绘制内容继续受原视口裁切`() {
        for (body in listOf(
            "<p>普通段落</p><img src='picture.png' width='100' height='70'/>",
            "<p>行内<img src='picture.png' width='100' height='70'/>图片</p>",
        )) {
            withEpubBook(displayBoxEntries(DisplayBoxBookSpec(body, picture = patternPng()))) { book ->
                val page = pages(book, 0, IntSize(70, 90)).first { it.images.isNotEmpty() }
                assertTrue(page.images.all { it.fullPagePaint == null })
                val actual = paint(page, IntSize(110, 130), 1f, Offset(20f, 20f))
                assertWhiteBorder(actual, 20)
            }
        }
    }

    @Test
    fun `普通缺图保留位置和来源且不遮盖纸面底色`() {
        val entries = displayBoxEntries(DisplayBoxBookSpec(
            "<figure><img width='32' height='24' src='picture.png'/><figcaption>图注</figcaption></figure>",
            picture = patternPng(),
        )) - "OPS/picture.png"
        withEpubBook(entries) { book ->
            val page = pages(book, 0, viewport).single()
            val image = page.images.single()
            assertNull(image.bitmap)
            assertNotNull(image.cfi)
            assertFalse(image.contentRect.isEmpty)
            val paper = ReaderPaintPalette(Color(0xffeadfc0), Color.Black)
            val pixels = raster(viewport, 1f) {
                drawPaperPage(page, 0f, Offset.Zero, prepareReaderPagePaint(page, paper))
            }
            val center = image.contentRect.center
            assertEquals(0xffeadfc0.toInt(), pixels.getRGB(center.x.toInt(), center.y.toInt()))
        }
    }

    @Test
    fun `缺图整页保留空白而固定版缺资源回退普通图片`() {
        for (spec in listOf(FitSpec("duokan-page-fullscreen"), FitSpec(contain = true), FitSpec(layout = "fixed-page"))) {
            withEpubBook(entries(spec) - "OPS/picture.png") { book ->
                val page = pages(book, 0, IntSize(70, 60)).single()
                val image = page.images.single()
                assertNull(image.bitmap)
                if (spec.properties.isNotBlank()) {
                    assertNotNull(image.fullPagePaint)
                    assertFalse(image.drawMissingPlaceholder)
                    val actual = paint(page, IntSize(110, 100), 1f, Offset(20f, 20f))
                    for (y in 0 until actual.height) for (x in 0 until actual.width) assertEquals(white, actual.getRGB(x, y))
                } else {
                    assertNull(image.fullPagePaint)
                    assertTrue(image.drawMissingPlaceholder)
                }
            }
        }
    }

    @Test
    fun `滚动复制保留整页载荷和来源且零inset绘制使用内容切片范围`() {
        withEpubBook(entries(FitSpec("duokan-page-fitwindow", contain = true))) { book ->
            val original = pages(book, 0, IntSize(70, 60)).single()
            val segment = ScrollChapterLayout.fromPages(0, listOf(original)).segments.single()
            val content = segment.content
            assertEquals(original.images, content.images)
            assertEquals(original.firstCfi to original.endCfi, content.firstCfi to content.endCfi)
            assertEquals(original.images.single().fullPagePaint, content.images.single().fullPagePaint)
            val size = IntSize(content.viewportWidth, content.viewportHeight)
            assertImageGeometry(reference(content, size, FitSpec(contain = true)), paint(content, size, 1f, Offset.Zero))
        }
    }

    @Test
    fun `Capture整页同正式入口且普通作者背景保留CSS坐标与DPR尺度`() {
        withEpubBook(entries(FitSpec("duokan-page-fullscreen"))) { book ->
            assertCaptureMatches(pages(book, 0, viewport).single())
        }
        val ordinary = DisplayBoxBookSpec(
            "<div></div>", picture = patternPng(),
            bodyStyle = "background:url(picture.png) no-repeat 7px 9px / 30px 20px",
        )
        withEpubBook(displayBoxEntries(ordinary)) { book ->
            val page = pages(book, 0, viewport).single()
            assertTrue(page.lines.isEmpty())
            val bitmap = assertNotNull(page.authorPageBackgroundImage).bitmap
            val expected = raster(IntSize(1170, 2532), 1f) {
                drawRect(Color.White)
                drawImage(bitmap, srcOffset = IntOffset.Zero, srcSize = IntSize(bitmap.width, bitmap.height),
                    dstOffset = IntOffset(21, 27), dstSize = IntSize(90, 60), filterQuality = FilterQuality.Medium)
            }
            assertPixelsEqual(expected, capturePng(page))
        }
    }

    private fun assertOriginalFullPage(book: EpubBook, index: Int) {
        val page = pages(book, index, viewport).single()
        val image = page.images.single()
        val bitmap = assertNotNull(image.bitmap)
        assertEquals(IntSize(1074, 805), IntSize(bitmap.width, bitmap.height))
        assertEquals(Rect(0f, 0f, 358f, 812f), image.rect)
        assertEquals("epubcfi(/6/${(index + 1) * 2}!/4/2)", image.cfi)
        assertEquals(if (index == 0) "OEBPS/images/a.jpg" else "OEBPS/images/illustration.jpg", image.resourcePath)
        assertEquals(image.cfi, page.firstCfi)
        assertEquals(image.cfi, page.endCfi)
        assertEquals(ReaderFullPageImagePaint(false, FullPageImageAlignment.Center), image.fullPagePaint)
        assertEquals(image.cfi, page.hitTest(image.rect.center, ChapterCfiIndex(book.loadChapter(index)))?.cfi)
        val paper = paint(page, paperSize, 3f, Offset(48f, 48f))
        assertNoWhiteEdge(paper)
        // 两张原书插图的冻结三倍整纸像素相同，逐行按 BGRA 累计摘要。
        val digest = MessageDigest.getInstance("SHA-256")
        val row = ByteBuffer.allocate(paper.width * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (y in 0 until paper.height) {
            row.clear()
            for (x in 0 until paper.width) row.putInt(paper.getRGB(x, y))
            digest.update(row.array())
        }
        assertEquals("49f49ed909e0ff0fd54ee297d159f2e489dba6f3a4e90da002f2949b57f97ef9",
            digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) })
        assertCaptureMatches(page)
    }

    private fun assertCaptureMatches(page: ReaderPage) {
        assertPixelsEqual(paint(page, paperSize, 3f, Offset(48f, 48f)), capturePng(page))
    }

    private fun capturePng(page: ReaderPage): BufferedImage {
        val output = File.createTempFile("epub-fullpage-paper-", ".png")
        return try {
            paintPng(page, output, Size(390f, 844f))
            ImageIO.read(output)
        } finally { output.delete() }
    }

    private fun pages(book: EpubBook, index: Int, size: IntSize): List<ReaderPage> {
        val chapter = book.loadChapter(index)
        val styled = prepareChapterStyles(chapter, loadResource = book::readResource)
        return book.paginateCaptureChapter(chapter, captureProjectedChapter(styled), size, measurer)
    }

    private data class FitSpec(
        val properties: String = "",
        val layout: String? = null,
        val contain: Boolean = false,
        val alignment: FullPageImageAlignment = FullPageImageAlignment.Center,
    )

    private fun entries(spec: FitSpec): Map<String, ByteArray> = displayBoxEntries(DisplayBoxBookSpec(
        "<img src='picture.png'/>", picture = patternPng(), flags = spec.properties, layout = spec.layout,
    ))

    private fun patternPng(): ByteArray {
        val image = BufferedImage(12, 8, BufferedImage.TYPE_INT_ARGB)
        val colors = listOf(0xffd02030.toInt(), 0xff287b4a.toInt(), 0xff246fa3.toInt())
        for (y in 0 until image.height) for (x in 0 until image.width) image.setRGB(x, y, colors[x / 4])
        return ByteArrayOutputStream().use { output -> ImageIO.write(image, "png", output); output.toByteArray() }
    }

    private fun paint(page: ReaderPage, logical: IntSize, density: Float, inset: Offset): BufferedImage =
        paintPhysical(page, IntSize((logical.width * density).toInt(), (logical.height * density).toInt()), density, inset)

    private fun paintPhysical(page: ReaderPage, physical: IntSize, density: Float, inset: Offset): BufferedImage =
        raster(physical, density) {
            drawPaperPage(page, 0f, inset, prepareReaderPagePaint(page, capturePalette))
        }

    /** 独立按物理纸面计算期望，不使用产品的背景 fit 或内容框。 */
    private fun reference(page: ReaderPage, size: IntSize, spec: FitSpec): BufferedImage = raster(size, 1f) {
        drawRect(Color.White)
        val bitmap = assertNotNull(page.images.single().bitmap)
        val factor = if (spec.contain) minOf(size.width.toFloat() / bitmap.width, size.height.toFloat() / bitmap.height)
            else maxOf(size.width.toFloat() / bitmap.width, size.height.toFloat() / bitmap.height)
        val width = bitmap.width * factor
        val height = bitmap.height * factor
        val left = when (spec.alignment) {
            FullPageImageAlignment.Left -> 0f
            FullPageImageAlignment.Center -> (size.width - width) / 2f
            FullPageImageAlignment.Right -> size.width - width
        }
        clipRect(right = size.width.toFloat(), bottom = size.height.toFloat()) {
            withTransform({
                translate(left, (size.height - height) / 2f)
                scale(factor, factor, pivot = Offset.Zero)
            }) { drawImage(bitmap, filterQuality = FilterQuality.Medium) }
        }
    }

    private fun raster(size: IntSize, density: Float, draw: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit): BufferedImage =
        Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
            CanvasDrawScope().draw(
                Density(density), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(size.width.toFloat(), size.height.toFloat()), block = draw,
            )
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
            }
        }

    // Skia 参考图继续验证纸面 fit、对齐和裁剪。插值颜色由 FilteredImagePaintTest 独立验证。
    private fun assertImageGeometry(expected: BufferedImage, actual: BufferedImage) {
        assertEquals(expected.width to expected.height, actual.width to actual.height)
        val interiors = setOf(0xFFD02030.toInt(), 0xFF287B4A.toInt(), 0xFF246FA3.toInt())
        for (y in 0 until expected.height) for (x in 0 until expected.width) {
            val before = expected.getRGB(x, y)
            val after = actual.getRGB(x, y)
            assertEquals(before ushr 24, after ushr 24, "透明度($x,$y)")
            assertEquals(before == white, after == white, "纸面覆盖($x,$y)")
            if (before in interiors) assertEquals(before, after, "色带内部($x,$y)")
        }
    }

    private fun assertPixelsEqual(expected: BufferedImage, actual: BufferedImage) {
        assertEquals(expected.width to expected.height, actual.width to actual.height)
        for (y in 0 until expected.height) for (x in 0 until expected.width) {
            assertEquals(expected.getRGB(x, y), actual.getRGB(x, y), "像素($x,$y)")
        }
    }

    private fun assertNoWhiteEdge(image: BufferedImage) {
        for (x in 0 until image.width) {
            assertTrue(image.getRGB(x, 0) != white, "上纸边$x")
            assertTrue(image.getRGB(x, image.height - 1) != white, "下纸边$x")
        }
        for (y in 0 until image.height) {
            assertTrue(image.getRGB(0, y) != white, "左纸边$y")
            assertTrue(image.getRGB(image.width - 1, y) != white, "右纸边$y")
        }
    }

    private fun assertWhiteBorder(image: BufferedImage, inset: Int) {
        for (y in 0 until image.height) for (x in 0 until image.width) {
            if (x < inset || x >= image.width - inset || y < inset || y >= image.height - inset) {
                assertEquals(white, image.getRGB(x, y), "普通页边距($x,$y)")
            }
        }
    }

    private val white = 0xffffffff.toInt()
}
