package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.capture.capturePalette
import dev.composeepub.demo.capture.captureProjectedChapter
import dev.composeepub.demo.capture.paginateCaptureChapter
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.BackgroundTileDiagnostics
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.prepareReaderPagePaint
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas as SkiaCanvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect as SkiaRect
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReaderFloatBackgroundTileTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val paperSize = IntSize(390, 844)
    private val viewport = IntSize(358, 812)
    private val densities = listOf(1, 2, 3)

    @Test
    fun `真实ZIP浮点单块背景保留冻结纸坐标并按物理float矩形绘制`() = verify(
        TileCase("float-no-repeat", "background-repeat:no-repeat;background-position:6.5px 9.25px;background-size:17.25px 11.5px",
            FrozenGrid(Rect(6.5f, 9.25f, 23.75f, 20.75f), Size(17.25f, 11.5f), IntSize(1, 1))),
    )

    @Test
    fun `真实ZIP浮点重复背景保留冻结首末块及1725块的纸面消费`() {
        val case = TileCase("float-repeat", "background-repeat:repeat;background-position:6.5px 9.25px;background-size:17.25px 11.5px",
            FrozenGrid(Rect(-6.5f, -9.25f, 10.75f, 2.25f), Size(17.25f, 11.5f), IntSize(23, 75)))
        verify(case)
        // 额外二维异色和透明角只控制KMP的Y相位及合成，不是新增Flutter像素oracle。
        verify(case.copy(name = "float-repeat-two-dimensional"), patternPng(twoDimensional = true))
    }

    @Test
    fun `真实ZIP两种整数背景保持原整数矩形参考且三种密度没有滤波回退`() {
        val cases = listOf(
            TileCase("integer-no-repeat", "background-repeat:no-repeat;background-position:7px 9px;background-size:18px 12px",
                FrozenGrid(Rect(7f, 9f, 25f, 21f), Size(18f, 12f), IntSize(1, 1)),
                IntegerGrid(IntOffset(7, 9), IntSize(18, 12), IntSize(1, 1))),
            TileCase("integer-repeat", "background-repeat:repeat;background-position:7px 9px;background-size:18px 12px",
                FrozenGrid(Rect(-7f, -9f, 11f, 3f), Size(18f, 12f), IntSize(23, 72)),
                IntegerGrid(IntOffset(-7, -9), IntSize(18, 12), IntSize(23, 72))),
        )
        cases.forEach { verify(it) }
    }

    // 冻结9da4dc26870cc849df83b3e770aa829e7a96ba65的backgroundTileRects实际输出小表；
    // geometry.json SHA256=9f1848508bd6ddf73d62827c397f4bfeec92426458f0b605b2a8518f345bf5a0。
    // 重复末块分别为(373,841.75,390.25,853.25)和(389,843,407,855)，不在测试内重写解析及相位算法。
    private data class FrozenGrid(val first: Rect, val step: Size, val count: IntSize)
    private data class IntegerGrid(val first: IntOffset, val tile: IntSize, val count: IntSize)
    private data class TileCase(
        val name: String,
        val declarations: String,
        val grid: FrozenGrid,
        val integer: IntegerGrid? = null,
    )

    private fun verify(case: TileCase, picture: ByteArray = patternPng()) {
        val style = "background-image:url(picture.png);${case.declarations}"
        withEpubBook(displayBoxEntries(DisplayBoxBookSpec("<div></div>", picture, style))) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, loadResource = book::readResource)
            val page = book.paginateCaptureChapter(chapter, captureProjectedChapter(styled), viewport, measurer).single()
            val background = assertNotNull(page.authorPageBackgroundImage)
            assertEquals(12 to 8, background.bitmap.let { it.width to it.height })
            assertTrue(page.lines.isEmpty())
            assertTrue(page.images.isEmpty())
            assertNull(page.authorPageGradient)
            for (density in densities) {
                val fallbackBefore = BackgroundTileDiagnostics.fallbackCount
                val actual = paper(page, density)
                assertEquals(fallbackBefore, BackgroundTileDiagnostics.fallbackCount, "${case.name} DPR=$density 不得预算降级")
                val reference = physicalReference(picture, case.grid, density)
                val legacy = case.integer?.let { integerReference(picture, it, density) }
                assertPixels(case, density, actual, reference, legacy)
            }
        }
    }

    private fun paper(page: ReaderPage, density: Int): BufferedImage = composeRaster(physicalSize(density), density.toFloat()) {
        // 非对称LTRB=(7,13,25,19)；作者背景从整纸角开始，正文原点不应移动它。
        drawPaperPage(page, 0f, Offset(7f * density, 13f * density), prepareReaderPagePaint(page, capturePalette))
    }

    /** 物理画布没有DPR矩阵；只把冻结表的四边各乘一次DPR，使用Skia公开float dstRect。 */
    private fun physicalReference(picture: ByteArray, grid: FrozenGrid, density: Int): BufferedImage {
        val physical = physicalSize(density)
        return Surface.makeRasterN32Premul(physical.width, physical.height).use { surface ->
            val canvas = surface.canvas
            canvas.clear(0xffffffff.toInt())
            canvas.clipRect(SkiaRect.makeWH(physical.width.toFloat(), physical.height.toFloat()), true)
            withReferenceImage(picture) { image ->
                Paint().use { paint ->
                    val source = SkiaRect.makeWH(12f, 8f)
                    // Compose 1.9.3 Medium的公开Skia等价采样；不使用默认nearest。
                    val sampling = FilterMipmap(FilterMode.LINEAR, MipmapMode.NEAREST)
                    for (row in 0 until grid.count.height) for (column in 0 until grid.count.width) {
                        val dx = column * grid.step.width
                        val dy = row * grid.step.height
                        val destination = SkiaRect.makeLTRB(
                            (grid.first.left + dx) * density, (grid.first.top + dy) * density,
                            (grid.first.right + dx) * density, (grid.first.bottom + dy) * density,
                        )
                        canvas.drawImageRect(image, source, destination, sampling, paint, true)
                    }
                }
            }
            readPixels(surface)
        }
    }

    /** 公开N32/PREMUL实体化合同匹配Compose资源入口；不调用产品或Compose的图片转换helper。 */
    private fun <T> withReferenceImage(picture: ByteArray, draw: (Image) -> T): T =
        Image.makeFromEncoded(picture).use { decoded ->
            Bitmap().use { bitmap ->
                check(bitmap.allocPixels(ImageInfo.makeN32(12, 8, ColorAlphaType.PREMUL)))
                SkiaCanvas(bitmap).use { it.drawImage(decoded, 0f, 0f) }
                bitmap.setImmutable()
                Image.makeFromBitmap(bitmap).use(draw)
            }
        }

    /** 整数负控回放原CSS整数dstRect及外层DPR矩阵；常量独立列出，不从浮点参考取整。 */
    private fun integerReference(picture: ByteArray, grid: IntegerGrid, density: Int): BufferedImage =
        Image.makeFromEncoded(picture).use { image ->
            val bitmap = image.toComposeImageBitmap()
            composeRaster(physicalSize(density), 1f) {
                drawRect(Color.White)
                scale(density.toFloat(), pivot = Offset.Zero) {
                    for (row in 0 until grid.count.height) for (column in 0 until grid.count.width) {
                        drawImage(bitmap, srcOffset = IntOffset.Zero, srcSize = IntSize(12, 8),
                            dstOffset = IntOffset(grid.first.x + column * grid.tile.width,
                                grid.first.y + row * grid.tile.height),
                            dstSize = grid.tile,
                            filterQuality = FilterQuality.Medium)
                    }
                }
            }
        }

    private fun physicalSize(density: Int) = IntSize(paperSize.width * density, paperSize.height * density)

    private fun composeRaster(size: IntSize, density: Float, draw: DrawScope.() -> Unit): BufferedImage =
        Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
            CanvasDrawScope().draw(Density(density), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(size.width.toFloat(), size.height.toFloat()), block = draw)
            readPixels(surface)
        }

    private fun readPixels(surface: Surface): BufferedImage = surface.makeImageSnapshot().use { image ->
        checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
    }

    private fun patternPng(twoDimensional: Boolean = false): ByteArray {
        val colors = listOf(0xffd02030.toInt(), 0xff287b4a.toInt(), 0xff246fa3.toInt())
        val image = BufferedImage(12, 8, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until 8) for (x in 0 until 12) {
            val color = when {
                twoDimensional && x < 2 && y < 2 -> 0x00000000
                twoDimensional && y >= 4 -> colors[(x / 4 + 1) % 3]
                else -> colors[x / 4]
            }
            image.setRGB(x, y, color)
        }
        return ByteArrayOutputStream().use { output -> check(ImageIO.write(image, "png", output)); output.toByteArray() }
    }

    private fun assertPixels(case: TileCase, density: Int, actual: BufferedImage, reference: BufferedImage, legacy: BufferedImage?) {
        val failures = listOfNotNull(
            mismatch(reference, actual)?.let { "正式paper对物理float参考：$it" },
            legacy?.let { mismatch(reference, it) }?.let { "原整数API对物理float参考：$it" },
        )
        if (failures.isNotEmpty()) {
            saveFailure("${case.name}-dpr$density", actual, reference, legacy, failures.joinToString("\n"))
        }
        assertTrue(failures.isEmpty(), "${case.name} DPR=$density\n${failures.joinToString("\n")}")
    }

    private fun mismatch(expected: BufferedImage, actual: BufferedImage): String? {
        if (expected.width != actual.width || expected.height != actual.height) {
            return "尺寸 expected=${expected.width}×${expected.height} actual=${actual.width}×${actual.height}"
        }
        val expectedPixels = expected.getRGB(0, 0, expected.width, expected.height, null, 0, expected.width)
        val actualPixels = actual.getRGB(0, 0, actual.width, actual.height, null, 0, actual.width)
        val first = expectedPixels.indices.firstOrNull { expectedPixels[it] != actualPixels[it] } ?: return null
        val count = expectedPixels.indices.count { expectedPixels[it] != actualPixels[it] }
        return "不等像素=$count 首差异=(${first % expected.width},${first / expected.width}) " +
            "expected=0x${Integer.toHexString(expectedPixels[first])} actual=0x${Integer.toHexString(actualPixels[first])}"
    }

    /** 只有失败且runner提供仓外绝对路径时才输出；不改变比较标准或生成基准。 */
    private fun saveFailure(name: String, actual: BufferedImage, reference: BufferedImage, legacy: BufferedImage?, detail: String) {
        val output = System.getenv("COMPOSE_EPUB_FLOAT_BACKGROUND_OUTPUT")?.takeIf { it.isNotBlank() } ?: return
        val directory = File(output, name)
        require(directory.isAbsolute) { "浮点背景诊断目录必须是仓外绝对路径" }
        check(directory.mkdirs() || directory.isDirectory)
        check(ImageIO.write(actual, "png", File(directory, "actual.png")))
        check(ImageIO.write(reference, "png", File(directory, "reference.png")))
        legacy?.let { check(ImageIO.write(it, "png", File(directory, "legacy-integer.png"))) }
        File(directory, "difference.txt").writeText("$name\n$detail\n")
    }
}
