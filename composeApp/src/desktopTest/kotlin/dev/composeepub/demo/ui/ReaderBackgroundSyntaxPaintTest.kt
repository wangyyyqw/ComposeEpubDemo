package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.capture.capturePalette
import dev.composeepub.demo.capture.captureProjectedChapter
import dev.composeepub.demo.capture.paginateCaptureChapter
import dev.composeepub.demo.css.CssBackgroundPosition
import dev.composeepub.demo.css.CssBackgroundRepeat
import dev.composeepub.demo.css.CssBackgroundSize
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssLengthUnit
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.layout.BackgroundTileDiagnostics
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ScrollChapterLayout
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.prepareReaderPagePaint
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import javax.imageio.ImageIO
import okio.Path.Companion.toPath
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
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ReaderBackgroundSyntaxPaintTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val paper = IntSize(120, 90)
    private val viewport = IntSize(88, 58)
    private val densities = listOf(1, 2, 3)

    @Test
    fun `真实ZIP反序中心位置与四方向旧写法经正式整纸入口保持冻结几何`() = verifyPaper(positionGroups)

    @Test
    fun `真实ZIP四种双轴重复与别名及斜线两侧简写保持浏览器相位和覆盖`() = verifyPaper(repeatGroups)

    @Test
    fun `真实ZIP语法等价组在正式滚动切片保留背景载荷来源及同后端像素`() = withInput { book, _ ->
        for (group in positionGroups + repeatGroups) {
            val contents = group.chapters.map { index ->
                val page = loadPage(book, index, group)
                val segment = ScrollChapterLayout.fromPages(index, listOf(page)).segments.single()
                val scroll = segment.content
                assertTrue(segment.extent.isFinite() && segment.extent > 0f)
                assertSame(page.authorPageBackgroundImage, scroll.authorPageBackgroundImage)
                assertEquals(page.sourceText, scroll.sourceText)
                assertEquals(page.firstCfi, scroll.firstCfi)
                assertEquals(page.endCfi, scroll.endCfi)
                assertEquals(page.firstOffset to page.endOffset, scroll.firstOffset to scroll.endOffset)
                scroll
            }
            for (density in densities) {
                // 滚动使用内容宽和真实切片高度；只比较同义写法，不冒称新增冻结滚动几何oracle。
                val expected = raster(contents.first(), density, wholePaper = false)
                for ((variant, content) in contents.withIndex()) {
                    assertPixels(expected, raster(content, density, wholePaper = false), "scroll-${group.name}-$variant-dpr$density")
                }
            }
        }
    }

    // 冻结9da4dc正式ZIP→EpubFormatOpener→PagePainter，四方向与四重复模式共28章、DPR1/2/3的84图。
    // geometry.json SHA256=bffae298022a6c7f50393955af25498ceb7e3769efb60c92f3490055b53d060a。
    // 此小表只存实际几何，不调用产品瓦片算法；同义组RGBA与公开同后端参考不代表跨后端像素一致。
    private data class Grid(val first: Offset, val count: IntSize)
    private data class Group(
        val name: String, val chapters: IntRange, val grid: Grid,
        val repeat: CssBackgroundRepeat, val position: CssBackgroundPosition,
    )

    private val positionGroups = listOf(
        Group("left", 0..2, Grid(Offset(0f, 40f), IntSize(1, 1)), CssBackgroundRepeat.NoRepeat, percent(0f, 50f)),
        Group("right", 3..5, Grid(Offset(102f, 40f), IntSize(1, 1)), CssBackgroundRepeat.NoRepeat, percent(100f, 50f)),
        Group("top", 6..8, Grid(Offset(51f, 0f), IntSize(1, 1)), CssBackgroundRepeat.NoRepeat, percent(50f, 0f)),
        Group("bottom", 9..11, Grid(Offset(51f, 80f), IntSize(1, 1)), CssBackgroundRepeat.NoRepeat, percent(50f, 100f)),
    )
    private val repeatGroups = listOf(
        Group("repeat", 12..15, Grid(Offset(-11f, -7f), IntSize(8, 10)), CssBackgroundRepeat.Repeat, pixels(7f, 3f)),
        Group("repeat-x", 16..19, Grid(Offset(-11f, 3f), IntSize(8, 1)), CssBackgroundRepeat.RepeatX, pixels(7f, 3f)),
        Group("repeat-y", 20..23, Grid(Offset(7f, -7f), IntSize(1, 10)), CssBackgroundRepeat.RepeatY, pixels(7f, 3f)),
        Group("no-repeat", 24..27, Grid(Offset(7f, 3f), IntSize(1, 1)), CssBackgroundRepeat.NoRepeat, pixels(7f, 3f)),
    )

    private fun percent(x: Float, y: Float) = CssBackgroundPosition(
        CssLength(x, CssLengthUnit.Percent), CssLength(y, CssLengthUnit.Percent),
    )
    private fun pixels(x: Float, y: Float) = CssBackgroundPosition(CssLength(x), CssLength(y))

    private fun verifyPaper(groups: List<Group>) = withInput { book, picture ->
        for (group in groups) {
            val pages = group.chapters.map { loadPage(book, it, group) }
            for (density in densities) {
                val expected = reference(picture, group.grid, density)
                for ((variant, page) in pages.withIndex()) {
                    val before = BackgroundTileDiagnostics.fallbackCount
                    val actual = raster(page, density, wholePaper = true)
                    assertEquals(before, BackgroundTileDiagnostics.fallbackCount, "本夹具不应触发4096预算回退")
                    assertPixels(expected, actual, "paper-${group.name}-$variant-dpr$density")
                }
            }
        }
    }

    private fun loadPage(book: EpubBook, index: Int, group: Group): ReaderPage {
        val chapter = book.loadChapter(index)
        val styled = prepareChapterStyles(chapter, loadResource = book::readResource)
        val page = book.paginateCaptureChapter(chapter, captureProjectedChapter(styled), viewport, measurer).single()
        val background = assertNotNull(page.authorPageBackgroundImage)
        assertEquals(18 to 10, background.bitmap.width to background.bitmap.height)
        assertEquals(group.repeat, background.repeat)
        assertEquals(group.position, background.position)
        assertEquals(CssBackgroundSize.Explicit(CssLength(18f), CssLength(10f)), background.size)
        assertEquals(Color.White, page.authorPageBackground)
        assertNull(page.authorPageGradient)
        assertTrue(page.images.isEmpty())
        assertEquals(viewport, IntSize(page.viewportWidth, page.viewportHeight))
        assertEquals("ABCD", page.sourceText)
        assertEquals(4, page.endOffset - page.firstOffset)
        assertEquals(1, page.lines.size)
        assertTrue(page.lines.all { it.rect.isFinite && it.baseline.isFinite() })
        assertNotNull(page.firstCfi)
        assertNotNull(page.endCfi)
        return page
    }

    private fun raster(page: ReaderPage, density: Int, wholePaper: Boolean): BufferedImage {
        val logical = if (wholePaper) paper else IntSize(page.viewportWidth, page.viewportHeight)
        val physical = IntSize(logical.width * density, logical.height * density)
        return Surface.makeRasterN32Premul(physical.width, physical.height).use { surface ->
            CanvasDrawScope().draw(Density(density.toFloat()), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(physical.width.toFloat(), physical.height.toFloat())) {
                // 正式分页与ReaderScrollPaper共用此入口，只有分页带LTRB=(7,13,25,19)的内容原点。
                val inset = if (wholePaper) Offset(7f * density, 13f * density) else Offset.Zero
                drawPaperPage(page, 0f, inset, prepareReaderPagePaint(page, capturePalette))
            }
            readPixels(surface)
        }
    }

    /** 同后端独立参考：固定纸面几何+公开Skia float API；不读取产品size/position/repeat解析结果。 */
    private fun reference(picture: ByteArray, grid: Grid, density: Int): BufferedImage =
        Surface.makeRasterN32Premul(paper.width * density, paper.height * density).use { surface ->
            val canvas = surface.canvas
            canvas.clear(0xffffffff.toInt())
            canvas.clipRect(SkiaRect.makeWH(paper.width * density.toFloat(), paper.height * density.toFloat()), true)
            withReferenceImage(picture) { image ->
                Paint().use { paint ->
                    val sampling = FilterMipmap(FilterMode.LINEAR, MipmapMode.NEAREST)
                    for (row in 0 until grid.count.height) for (column in 0 until grid.count.width) {
                        val left = grid.first.x + column * 18f
                        val top = grid.first.y + row * 10f
                        val destination = SkiaRect.makeLTRB(left * density, top * density,
                            (left + 18f) * density, (top + 10f) * density)
                        canvas.drawImageRect(image, SkiaRect.makeWH(18f, 10f), destination, sampling, paint, true)
                    }
                }
            }
            readPixels(surface)
        }

    /** 与Compose正式解码入口同为N32/PREMUL实体化，避免encoded Image的色域/采样表示差。 */
    private fun <T> withReferenceImage(picture: ByteArray, draw: (Image) -> T): T =
        Image.makeFromEncoded(picture).use { decoded ->
            Bitmap().use { bitmap ->
                check(bitmap.allocPixels(ImageInfo.makeN32(18, 10, ColorAlphaType.PREMUL)))
                SkiaCanvas(bitmap).use { it.drawImage(decoded, 0f, 0f) }
                bitmap.setImmutable()
                Image.makeFromBitmap(bitmap).use(draw)
            }
        }

    private fun withInput(verify: (EpubBook, ByteArray) -> Unit) {
        val input = File(checkNotNull(System.getenv("COMPOSE_EPUB_BACKGROUND_SYNTAX_INPUT")) {
            "必须提供冻结28章真实EPUB输入COMPOSE_EPUB_BACKGROUND_SYNTAX_INPUT"
        })
        require(input.isAbsolute && input.isFile)
        assertEquals("5ba031863006cab52b27b2e0153421afa7e3d0134173c0299d605d6e164a2f6d", sha(input.readBytes()))
        val book = EpubBook.open(input.absolutePath.toPath())
        try {
            assertEquals(28, book.chapters.size)
            val picture = assertNotNull(book.readResource("OPS/tile.png"))
            assertEquals("65f96ef6cc5540f36adbf794da523b492ef973a29d02f01f8f881c58a7c57a67", sha(picture))
            verify(book, picture)
        } finally {
            book.close()
        }
    }

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private fun readPixels(surface: Surface): BufferedImage = surface.makeImageSnapshot().use { image ->
        checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
    }

    private fun assertPixels(expected: BufferedImage, actual: BufferedImage, name: String) {
        save(name, actual, expected)
        assertEquals(expected.width to expected.height, actual.width to actual.height, name)
        val wanted = expected.getRGB(0, 0, expected.width, expected.height, null, 0, expected.width)
        val found = actual.getRGB(0, 0, actual.width, actual.height, null, 0, actual.width)
        val first = wanted.indices.firstOrNull { wanted[it] != found[it] }
        assertTrue(first == null, "$name 不同像素=${wanted.indices.count { wanted[it] != found[it] }} " +
            "首差异=${first?.let { "(${it % actual.width},${it / actual.width})" }}")
    }

    private fun save(name: String, actual: BufferedImage, reference: BufferedImage) {
        val output = System.getenv("COMPOSE_EPUB_BACKGROUND_SYNTAX_OUTPUT")?.takeIf { it.isNotBlank() } ?: return
        val directory = File(output)
        require(directory.isAbsolute) { "背景语法诊断输出必须是仓外绝对路径" }
        check(directory.mkdirs() || directory.isDirectory)
        check(ImageIO.write(actual, "png", File(directory, "$name-actual.png")))
        check(ImageIO.write(reference, "png", File(directory, "$name-reference.png")))
    }
}
