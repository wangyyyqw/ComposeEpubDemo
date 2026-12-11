package dev.composeepub.demo.ui

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.SkiaGraphicsContext
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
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
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ScrollChapterLayout
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.drawReaderPage
import dev.composeepub.demo.layout.prepareReaderPagePaint
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReaderAuthorBackgroundDensityTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val paperSize = IntSize(390, 844)
    private val viewport = IntSize(358, 812)
    private val densities = listOf(1, 2, 3)

    @Test
    fun `真实ZIP作者图的自然尺寸与px及百分比混合值只换算一次且不随非对称inset移动`() {
        // 固定预期由390×844整纸和12×8源图独立计算，不调用产品size或position解析器。
        val cases = listOf(
            ImageCase("left top / auto", Rect(0f, 0f, 12f, 8f)),
            ImageCase("7px 9px / 30px 20px", Rect(7f, 9f, 37f, 29f)),
            ImageCase("50% 50% / auto", Rect(189f, 418f, 201f, 426f)),
            ImageCase("20% 0% / 50% 25%", Rect(39f, 0f, 234f, 211f)),
            ImageCase("20% 9px / 50% 20px", Rect(39f, 9f, 234f, 29f)),
            ImageCase("center / cover", Rect(-438f, 0f, 828f, 844f)),
            ImageCase("center / contain", Rect(0f, 292f, 390f, 552f)),
        )
        for (case in cases) withBackground("background:url(picture.png) no-repeat ${case.css}") { book ->
            val page = page(book)
            val bitmap = assertNotNull(page.authorPageBackgroundImage).bitmap
            assertTrue(page.lines.isEmpty())
            for (density in densities) {
                val expected = referenceImage(bitmap, paperSize, density, case.rect)
                assertPixelsEqual(expected, paper(page, paperSize, density, Offset(7f * density, 13f * density)))
            }
        }
    }

    @Test
    fun `真实ZIP自然重复瓦片在三种密度下保持3498块而不误触预算降级`() =
        withBackground("background:url(picture.png) repeat left top / auto") { book ->
            val page = page(book)
            assertEquals(12 to 8, assertNotNull(page.authorPageBackgroundImage).bitmap.let { it.width to it.height })
            for (density in densities) {
                val actual = paper(page, paperSize, density)
                // 33列×106行；各4px色带的内点避开缩放滤波边界。
                for (x in listOf(2, 14, 194, 374)) for (y in listOf(2, 10, 402, 842)) {
                    assertColor(actual, density, x, y, red)
                    assertColor(actual, density, x + 4, y, green)
                    assertColor(actual, density, x + 8, y, blue)
                }
            }
        }

    @Test
    fun `真实ZIP的4096瓦片边界不受DPR影响且4160块仍沿用拉伸降级`() {
        for (height in listOf(64, 65)) withBackground(
            "background:url(picture.png) repeat left top / auto", picture = budgetPng(),
        ) { book ->
            val logical = IntSize(128, height)
            val page = page(book, logical)
            for (density in densities) {
                val actual = paper(page, logical, density, Offset.Zero)
                if (height == 64) {
                    // 每块2×1CSS px；取首尾物理像素，避开红蓝之间的插值。
                    assertEquals(red, actual.getRGB(8 * density, 32 * density))
                    assertEquals(blue, actual.getRGB(10 * density - 1, 32 * density))
                } else {
                    assertColor(actual, density, 9, 32, red)
                    assertColor(actual, density, 120, 32, blue)
                }
            }
        }
    }

    @Test
    fun `真实ZIP线性绝对色标与重复周期按CSS像素缩放且百分比边界不变`() {
        val cases = listOf(
            "linear-gradient(90deg, red 0px, red 20px, blue 20px, blue 100%)" to 20,
            "linear-gradient(90deg, red 0%, red 20%, blue 20%, blue 100%)" to 78,
            "repeating-linear-gradient(90deg, red 0px, red 10px, blue 10px, blue 20px)" to null,
        )
        for ((css, boundary) in cases) withBackground("background-image:$css") { book ->
            val page = page(book)
            assertNotNull(page.authorPageGradient)
            for (density in densities) {
                val actual = paper(page, paperSize, density)
                for (x in listOf(2, 8, 15, 18, 22, 28, 35, 75, 82, 102, 202, 388)) {
                    val expected = if (boundary == null) {
                        if (x % 20 < 10) pureRed else pureBlue
                    } else if (x < boundary) pureRed else pureBlue
                    assertColor(actual, density, x, 100, expected)
                }
            }
        }
    }

    @Test
    fun `真实ZIP径向px中心与px色标缩放且百分比中心仍按逻辑整纸定位`() {
        for ((position, center) in listOf("20px 30px" to IntOffset(20, 30), "50% 50%" to IntOffset(195, 422))) {
            withBackground("background-image:radial-gradient(circle at $position, red 0px, red 10px, blue 10px, blue 100%)") { book ->
                val page = page(book)
                assertNotNull(page.authorPageGradient)
                for (density in densities) {
                    val actual = paper(page, paperSize, density)
                    assertColor(actual, density, center.x, center.y, pureRed)
                    assertColor(actual, density, center.x + 6, center.y, pureRed)
                    assertColor(actual, density, center.x + 14, center.y, pureBlue)
                    assertColor(actual, density, center.x, center.y + 14, pureBlue)
                }
            }
        }
    }

    @Test
    fun `真实ZIP半透明作者背景仍覆盖四侧纸边并仅合成一次`() =
        withBackground("background:red;opacity:.5") { book ->
            val page = page(book)
            assertEquals(.5f, page.authorPageOpacity)
            for (density in densities) {
                val physical = IntSize(paperSize.width * density, paperSize.height * density)
                // 独立物理画布保留既有单次opacity管线；此项不是Flutter绝对alpha像素oracle。
                val expected = raster(physical, 1f) {
                    drawIntoCanvas { canvas ->
                        val bounds = Rect(0f, 0f, physical.width.toFloat(), physical.height.toFloat())
                        canvas.drawRect(bounds, Paint().apply { color = Color.White })
                        canvas.saveLayer(bounds, Paint().apply { alpha = .5f })
                        canvas.drawRect(bounds, Paint().apply { color = Color.Red })
                        canvas.restore()
                    }
                }
                val actual = paper(page, paperSize, density)
                assertPixelsEqual(expected, actual)
            }
        }

    @Test
    fun `真实ZIP普通正文图片和高亮保持原CFI及单次密度与视口裁剪`() =
        withBackground("background:url(picture.png) no-repeat 7px 9px / 6px 4px",
            body = "<p>ABCD</p><img src='picture.png' width='12' height='8'/>") { book ->
            val page = page(book, IntSize(100, 80))
            val before = Triple(page.sourceText, page.firstCfi to page.endCfi, page.lines.map { it.rect to it.baseline })
            assertTrue(page.lines.isNotEmpty())
            assertTrue(page.images.isNotEmpty())
            page.images.forEach { assertNull(it.fullPagePaint) }
            val bitmap = assertNotNull(page.authorPageBackgroundImage).bitmap
            val highlights = listOf(Rect(-5f, -5f, 110f, 90f))
            val paint = prepareReaderPagePaint(page, capturePalette)
            for (density in densities) {
                val physical = IntSize(140 * density, 140 * density)
                val inset = Offset(17f * density, 23f * density)
                val expected = raster(physical, 1f) {
                    drawRect(Color.White)
                    referenceTile(bitmap, Rect(7f, 9f, 13f, 13f), density)
                    // 负控直接使用既有CSS正文消费者，独立提供物理原点及一次DPR。
                    translate(inset.x, inset.y) {
                        scale(density.toFloat(), pivot = Offset.Zero) {
                            drawReaderPage(page, paint, paintAuthorBackground = false)
                            clipRect(right = 100f, bottom = 80f) {
                                drawRect(Color(0xFFFFC107).copy(alpha = .35f), highlights.single().topLeft, highlights.single().size)
                            }
                        }
                    }
                }
                val actual = raster(physical, density.toFloat()) {
                    drawPaperPage(page, 0f, inset, paint, highlights)
                }
                assertPixelsEqual(expected, actual)
                assertColor(actual, density, 16, 50, white)
                assertColor(actual, density, 118, 50, white)
                assertColor(actual, density, 50, 22, white)
                assertColor(actual, density, 50, 104, white)
            }
            assertEquals(before, Triple(page.sourceText, page.firstCfi to page.endCfi, page.lines.map { it.rect to it.baseline }))
        }

    @Test
    fun `Capture的CSS画布与外层三倍DPR不被作者背景再次缩放`() =
        withBackground("background:url(picture.png) no-repeat 7px 9px / 30px 20px") { book ->
            val page = page(book)
            val bitmap = assertNotNull(page.authorPageBackgroundImage).bitmap
            val output = File.createTempFile("s84-author-background-", ".png")
            try {
                paintPng(page, output, Size(390f, 844f))
                assertPixelsEqual(referenceImage(bitmap, paperSize, 3, Rect(7f, 9f, 37f, 29f)), ImageIO.read(output))
            } finally { output.delete() }
        }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun `真实Skia快照使用物理纸面和密度时作者px背景与独立物理预期一致`() =
        withBackground("background:url(picture.png) no-repeat 7px 9px / 30px 20px") { book -> runBlocking {
            val page = page(book, IntSize(100, 80))
            val bitmap = assertNotNull(page.authorPageBackgroundImage).bitmap
            val paint = prepareReaderPagePaint(page, capturePalette)
            val key = ReaderPageSnapshotKey(page, paint, IntSize(240, 200), Density(2f), LayoutDirection.Ltr, Offset(20f, 20f), emptyList())
            val context = SkiaGraphicsContext()
            val cache = ReaderPageSnapshotCache()
            try {
                cache.retain(setOf(key))
                val snapshot = assertNotNull(cache.capture(key, context) { drawPaperPage(page, 0f, key.contentOrigin, paint) })
                val actual = raster(key.pixelSize, 1f) { drawImage(snapshot) }
                assertPixelsEqual(referenceImage(bitmap, IntSize(120, 100), 2, Rect(7f, 9f, 37f, 29f)), actual)
                assertEquals(0, context.activeGraphicsLayersCount)
            } finally { cache.clear(); context.dispose() }
        } }

    @Test
    fun `真实滚动切片的作者百分比渐变使用实际切片高度及零inset`() =
        withBackground("background-image:linear-gradient(to bottom, red 0%, red 50%, blue 50%, blue 100%)",
            body = "<img id='flow' src='picture.png' width='1' height='180' style='display:block;opacity:0'/>") { book ->
            val page = page(book, IntSize(300, 240))
            page.images.forEach { assertNull(it.fullPagePaint) }
            val segment = ScrollChapterLayout.fromPages(0, listOf(page)).segments.single()
            assertEquals(180f, segment.extent)
            assertEquals(180, segment.content.viewportHeight)
            assertEquals(page.firstCfi to page.endCfi, segment.content.firstCfi to segment.content.endCfi)
            for (density in densities) {
                val actual = paper(segment.content, IntSize(300, 180), density, Offset.Zero)
                assertColor(actual, density, 200, 20, pureRed)
                assertColor(actual, density, 200, 110, pureBlue)
                assertColor(actual, density, 200, 175, pureBlue)
            }
        }

    private data class ImageCase(val css: String, val rect: Rect)

    private fun withBackground(style: String, picture: ByteArray = patternPng(), body: String = "<div></div>", test: (EpubBook) -> Unit) =
        withEpubBook(displayBoxEntries(DisplayBoxBookSpec(body, picture, style)), test = test)

    private fun page(book: EpubBook, size: IntSize = viewport): ReaderPage {
        val chapter = book.loadChapter(0)
        val styled = prepareChapterStyles(chapter, loadResource = book::readResource)
        return book.paginateCaptureChapter(chapter, captureProjectedChapter(styled), size, measurer).single()
    }

    private fun paper(page: ReaderPage, logical: IntSize, density: Int, inset: Offset = Offset(7f * density, 13f * density)): BufferedImage =
        raster(IntSize(logical.width * density, logical.height * density), density.toFloat()) {
            drawPaperPage(page, 0f, inset, prepareReaderPagePaint(page, capturePalette))
        }

    /** 输入是已独立计算的逻辑矩形，oracle只把四个几何量各乘一次DPR。 */
    private fun referenceImage(bitmap: ImageBitmap, logical: IntSize, density: Int, rect: Rect): BufferedImage =
        raster(IntSize(logical.width * density, logical.height * density), 1f) {
            drawRect(Color.White)
            referenceTile(bitmap, rect, density)
        }

    private fun DrawScope.referenceTile(bitmap: ImageBitmap, rect: Rect, density: Int) {
        drawImage(bitmap, srcOffset = IntOffset.Zero, srcSize = IntSize(bitmap.width, bitmap.height),
            dstOffset = IntOffset((rect.left * density).toInt(), (rect.top * density).toInt()),
            dstSize = IntSize((rect.width * density).toInt(), (rect.height * density).toInt()), filterQuality = FilterQuality.Medium)
    }

    private fun patternPng(): ByteArray = png(12, 8) { x -> listOf(red, green, blue)[x / 4] }

    private fun budgetPng(): ByteArray = png(2, 1) { x -> if (x == 0) red else blue }

    private fun png(width: Int, height: Int, color: (Int) -> Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until height) for (x in 0 until width) image.setRGB(x, y, color(x))
        return ByteArrayOutputStream().use { output -> check(ImageIO.write(image, "png", output)); output.toByteArray() }
    }

    private fun raster(size: IntSize, density: Float, draw: DrawScope.() -> Unit): BufferedImage =
        Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
            CanvasDrawScope().draw(Density(density), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(size.width.toFloat(), size.height.toFloat()), block = draw)
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
            }
        }

    private fun assertColor(image: BufferedImage, density: Int, x: Int, y: Int, color: Int) {
        assertEquals(color, image.getRGB(x * density + density / 2, y * density + density / 2), "DPR=$density CSS像素($x,$y)")
    }

    private fun assertPixelsEqual(expected: BufferedImage, actual: BufferedImage) {
        assertEquals(expected.width to expected.height, actual.width to actual.height)
        val expectedPixels = expected.getRGB(0, 0, expected.width, expected.height, null, 0, expected.width)
        val actualPixels = actual.getRGB(0, 0, actual.width, actual.height, null, 0, actual.width)
        val mismatch = expectedPixels.indices.firstOrNull { expectedPixels[it] != actualPixels[it] }
        assertNull(mismatch, mismatch?.let { "物理像素(${it % expected.width},${it / expected.width})" })
    }

    private val red = 0xffd02030.toInt()
    private val green = 0xff287b4a.toInt()
    private val blue = 0xff246fa3.toInt()
    private val pureRed = 0xffff0000.toInt()
    private val pureBlue = 0xff0000ff.toInt()
    private val white = 0xffffffff.toInt()
}
