package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssBackgroundPosition
import dev.composeepub.demo.css.CssBackgroundRepeat
import dev.composeepub.demo.css.CssBackgroundSize
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

class BackgroundImagePaintTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `单张背景图按变换后四角覆盖合成半透明颜色且不会重复裁剪`() {
        val tile = ReaderBackgroundImage(
            solidImage(Color(0x80ff0000), 2, 2), CssBackgroundRepeat.Repeat,
            CssBackgroundSize.Cover, CssBackgroundPosition(),
        )
        Surface.makeRasterN32Premul(8, 8).use { surface ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(8f, 8f)) {
                drawRect(Color.Black)
                withTransform({
                    translate(1.25f, 1.25f)
                    scale(2f, 2f, Offset.Zero)
                }) { drawReaderBackgroundImage(tile, Rect(0f, 0f, 2f, 2f)) }
            }
            surface.makeImageSnapshot().use { snapshot ->
                val pixels = checkNotNull(snapshot.encodeToData(EncodedImageFormat.PNG)).use {
                    ImageIO.read(ByteArrayInputStream(it.bytes))
                }
                // 物理范围 [1.25, 5.25)，角点覆盖分别为 2、1、1、0 个采样点。
                assertEquals(0xff400000.toInt(), pixels.getRGB(1, 1))
                assertEquals(0xff200000.toInt(), pixels.getRGB(5, 1))
                assertEquals(0xff200000.toInt(), pixels.getRGB(1, 5))
                assertEquals(0xff000000.toInt(), pixels.getRGB(5, 5))
                assertEquals(0xff600000.toInt(), pixels.getRGB(1, 3))
                assertEquals(0xff800000.toInt(), pixels.getRGB(3, 3))
            }
        }
    }

    @Test
    fun `背景图默认重复铺满块`() {
        val page = pages(".box { height: 80px; background-image: url(tile.png); background-color: #ffffff }").single()
        val background = page.backgrounds.single()
        assertNotNull(background.image)
        val image = paint(page)
        assertEquals(Color.Red.toArgb(), image.getRGB(4, 4))
        assertEquals(Color.Red.toArgb(), image.getRGB(230, 60))
    }

    @Test
    fun `repeat 正偏移仍覆盖背景块四边`() {
        val page = pages(
            ".box { height: 80px; color: transparent; background-color: #ffffff; " +
                "background-image: url(tile.png); background-size: 24px 24px; background-position: 6px 10px }",
        ).single()
        val image = paint(page)
        for ((x, y) in listOf(0 to 0, 239 to 0, 0 to 79, 239 to 79, 0 to 40, 120 to 0)) {
            assertEquals(Color.Red.toArgb(), image.getRGB(x, y), "边缘像素 ($x,$y) 应被背景图覆盖")
        }
    }

    @Test
    fun `repeat 非对称瓦片的正负超周期及零偏移相位遵循浏览器定位`() {
        // Chrome 以 (6,10) 锚定 24×24 瓦片，向左上补齐到 (-18,-14)。
        val positive = listOf(Color.Yellow, Color.Green, Color.Blue, Color.Red, Color.Red)
        val negative = listOf(Color.Green, Color.Yellow, Color.Red, Color.Blue, Color.Blue)
        val zero = listOf(Color.Red, Color.Blue, Color.Green, Color.Yellow, Color.Yellow)
        val samples = listOf(0 to 0, 12 to 0, 0 to 16, 12 to 16, 228 to 64)
        val bitmap = asymmetricImage()
        for ((position, expected) in listOf(
            "6px 10px" to positive,
            "-6px -10px" to negative,
            "30px 34px" to positive,
            "-30px -34px" to negative,
            "0px 0px" to zero,
            "24px 48px" to zero,
            "-24px -48px" to zero,
        )) {
            val page = pages(
                ".box { height: 80px; color: transparent; background-image: url(tile.png); " +
                    "background-position: $position }", bitmap,
            ).single()
            val image = paint(page)
            for ((index, point) in samples.withIndex()) {
                assertEquals(expected[index].toArgb(), image.getRGB(point.first, point.second),
                    "定位 $position 的像素 $point 应符合浏览器相位")
            }
        }
    }

    @Test
    fun `repeat-x 修正横向相位且纵向仍加完整偏移`() {
        val page = pages(
            ".box { height: 80px; color: transparent; background-image: url(tile.png); " +
                "background-repeat: repeat-x; background-position: 6px 34px }", asymmetricImage(),
        ).single()
        val image = paint(page)
        assertEquals(Color.White.toArgb(), image.getRGB(0, 33))
        assertEquals(Color.Blue.toArgb(), image.getRGB(0, 38))
        assertEquals(Color.Red.toArgb(), image.getRGB(12, 38))
        assertEquals(Color.Yellow.toArgb(), image.getRGB(0, 48))
        assertEquals(Color.Green.toArgb(), image.getRGB(12, 48))
        assertEquals(Color.Blue.toArgb(), image.getRGB(239, 38))
        assertEquals(Color.White.toArgb(), image.getRGB(0, 58))
    }

    @Test
    fun `repeat-y 修正纵向相位且横向仍加完整偏移`() {
        val page = pages(
            ".box { height: 80px; color: transparent; background-image: url(tile.png); " +
                "background-repeat: repeat-y; background-position: 34px 10px }", asymmetricImage(),
        ).single()
        val image = paint(page)
        assertEquals(Color.White.toArgb(), image.getRGB(33, 0))
        assertEquals(Color.Green.toArgb(), image.getRGB(38, 0))
        assertEquals(Color.Yellow.toArgb(), image.getRGB(48, 0))
        assertEquals(Color.Red.toArgb(), image.getRGB(38, 10))
        assertEquals(Color.Red.toArgb(), image.getRGB(38, 16))
        assertEquals(Color.Blue.toArgb(), image.getRGB(48, 16))
        assertEquals(Color.Green.toArgb(), image.getRGB(38, 79))
        assertEquals(Color.White.toArgb(), image.getRGB(58, 0))
    }

    @Test
    fun `no-repeat 与尺寸位置生效`() {
        val page = pages(
            ".box { height: 80px; background-color: #ffffff; background-image: url(tile.png); " +
                "background-repeat: no-repeat; background-size: 20px 20px; background-position: right bottom }",
            asymmetricImage(),
        ).single()
        val image = paint(page)
        assertEquals(Color.White.toArgb(), image.getRGB(8, 8))
        assertEquals(Color.Red.toArgb(), image.getRGB(221, 61))
        assertEquals(Color.Blue.toArgb(), image.getRGB(230, 61))
        assertEquals(Color.Green.toArgb(), image.getRGB(221, 70))
        assertEquals(Color.Yellow.toArgb(), image.getRGB(230, 70))
        assertEquals(Color.White.toArgb(), image.getRGB(200, 40))
    }

    @Test
    fun `多层背景分别定位并让 repeat-x 色块覆盖纵向渐变`() {
        val page = pages(
            ".box{height:80px;background-image:url(tile.png),linear-gradient(to bottom,red,blue);" +
                "background-size:24px 24px,100% 100%;background-position:6px 34px,0 0;" +
                "background-repeat:repeat-x,no-repeat}",
            asymmetricImage(),
        ).single()
        val image = paint(page)

        // 顶层非对称色块按 6×34 定位并只沿横向平铺。
        assertEquals(Color.Blue.toArgb(), image.getRGB(0, 38))
        assertEquals(Color.Red.toArgb(), image.getRGB(12, 38))
        assertEquals(Color.Yellow.toArgb(), image.getRGB(0, 48))
        assertEquals(Color.Green.toArgb(), image.getRGB(12, 48))
        // 瓦片不纵向重复；下层渐变继续从盒顶向盒底变化。
        val top = image.getRGB(120, 10)
        val bottom = image.getRGB(120, 70)
        assertTrue(((top ushr 16) and 255) > ((bottom ushr 16) and 255), "纵向渐变上部应更红")
        assertTrue((bottom and 255) > (top and 255), "纵向渐变下部应更蓝")
    }

    @Test
    fun `cover 填满块且 contain 留白`() {
        val cover = pages(
            ".box { height: 80px; background-color: #ffffff; background-image: url(tile.png); " +
                "background-size: cover; background-repeat: no-repeat }",
        ).single()
        val coverImage = paint(cover)
        assertEquals(Color.Red.toArgb(), coverImage.getRGB(230, 70))
        val contain = pages(
            ".box { height: 80px; background-color: #ffffff; background-image: url(tile.png); " +
                "background-size: contain; background-repeat: no-repeat }",
        ).single()
        val containImage = paint(contain)
        assertTrue(containImage.getRGB(40, 70) == Color.Red.toArgb())
        assertTrue(containImage.getRGB(120, 70) == Color.White.toArgb())
    }

    @Test
    fun `非对称背景 cover 居中裁剪且 contain 保留完整图案`() {
        fun render(size: String): BufferedImage = paint(pages(
            ".box{height:80px;color:transparent;background:white url(tile.png) center/$size no-repeat}",
            asymmetricImage(),
        ).single())
        // 24×24 图铺满 240×80 盒时，居中裁去纵向两侧各 80px。
        val cover = render("cover")
        assertEquals(Color.Green.toArgb(), cover.getRGB(40, 10))
        assertEquals(Color.Yellow.toArgb(), cover.getRGB(200, 70))

        val contain = render("contain")
        assertEquals(Color.White.toArgb(), contain.getRGB(79, 40))
        assertEquals(Color.Red.toArgb(), contain.getRGB(90, 10))
        assertEquals(Color.Blue.toArgb(), contain.getRGB(140, 10))
        assertEquals(Color.Green.toArgb(), contain.getRGB(90, 60))
        assertEquals(Color.Yellow.toArgb(), contain.getRGB(140, 60))
        assertEquals(Color.White.toArgb(), contain.getRGB(160, 40))
    }

    @Test
    fun `body 的 cover 以根盒尺寸等比缩放并允许画到根盒外`() {
        val chapter = chapter(
            "body { margin: 0; background-color: #ffffff; background-image: url(tile.png); " +
                "background-size: cover; background-repeat: no-repeat }",
            EpubElement("p", emptyMap(), listOf(EpubText("正文"))),
        )
        val page = paginateChapter(
            chapter, styleChapter(chapter), 240, 320, measurer, trimTextEdges = false,
            imageFor = { solidImage(Color.Red, 8, 8) },
        ).single()
        assertNotNull(page.authorPageBackgroundImage)
        val image = paint(page)
        assertEquals(Color.Red.toArgb(), image.getRGB(4, 4))
        assertEquals(Color.Red.toArgb(), image.getRGB(235, 239))
        assertEquals(Color.White.toArgb(), image.getRGB(235, 240))
    }

    @Test
    fun `4096张仍平铺而4160张降级为完整源图拉伸`() {
        // 据冻结 background_tiles.dart:10、67-70、81-88：边界包含4096张，超限仅绘一张。
        val background = budgetImage()
        val beforeCount = BackgroundTileDiagnostics.fallbackCount
        val beforeLast = BackgroundTileDiagnostics.lastFallback
        val tiled = paint(background, Rect(0f, 0f, 128f, 64f))
        assertEquals(beforeCount, BackgroundTileDiagnostics.fallbackCount)
        assertEquals(beforeLast, BackgroundTileDiagnostics.lastFallback)
        assertEquals(Color.Red.toArgb(), tiled.getRGB(8, 32))
        assertEquals(Color.Blue.toArgb(), tiled.getRGB(9, 32))
        val stretched = paint(background, Rect(0f, 0f, 128f, 65f))
        assertEquals(beforeCount + 1, BackgroundTileDiagnostics.fallbackCount)
        assertEquals(BackgroundTileLimitDiagnostic(64f, 65f, 4096), BackgroundTileDiagnostics.lastFallback)
        assertEquals(Color.Red.toArgb(), stretched.getRGB(9, 32))
        assertEquals(Color.Blue.toArgb(), stretched.getRGB(120, 32))
    }

    @Test
    fun `非零定位增加实际列数时触发预算降级`() {
        val background = budgetImage(position = CssBackgroundPosition(x = CssLength(1f)))
        val before = BackgroundTileDiagnostics.fallbackCount
        val image = paint(background, Rect(0f, 0f, 128f, 64f))
        assertEquals(before + 1, BackgroundTileDiagnostics.fallbackCount)
        assertEquals(BackgroundTileLimitDiagnostic(65f, 64f, 4096), BackgroundTileDiagnostics.lastFallback)
        assertEquals(Color.Red.toArgb(), image.getRGB(9, 32))
        assertEquals(Color.Blue.toArgb(), image.getRGB(120, 32))
    }

    @Test
    fun `单轴重复的非重复轴不可见时不绘制也不记录另一轴超限`() {
        val edge = Float.MIN_VALUE
        val size = CssBackgroundSize.Explicit(CssLength(edge), CssLength(edge))
        val beforeCount = BackgroundTileDiagnostics.fallbackCount
        val beforeLast = BackgroundTileDiagnostics.lastFallback
        for ((repeat, position) in listOf(
            CssBackgroundRepeat.RepeatX to CssBackgroundPosition(y = CssLength(64f)),
            CssBackgroundRepeat.RepeatX to CssBackgroundPosition(y = CssLength(-edge)),
            CssBackgroundRepeat.RepeatY to CssBackgroundPosition(x = CssLength(128f)),
            CssBackgroundRepeat.RepeatY to CssBackgroundPosition(x = CssLength(-edge)),
        )) {
            val image = paint(budgetImage(size, repeat, position), Rect(0f, 0f, 128f, 64f))
            assertEquals(Color.White.toArgb(), image.getRGB(9, 32))
            assertEquals(Color.White.toArgb(), image.getRGB(120, 32))
            assertEquals(beforeCount, BackgroundTileDiagnostics.fallbackCount)
            assertEquals(beforeLast, BackgroundTileDiagnostics.lastFallback)
        }
    }

    @Test
    fun `极小合法尺寸在浮点计数有限及溢出时均直接降级`() {
        for (edge in listOf(1e-10f, Float.MIN_VALUE)) {
            val size = CssBackgroundSize.Explicit(CssLength(edge), CssLength(edge))
            val before = BackgroundTileDiagnostics.fallbackCount
            val image = paint(budgetImage(size), Rect(0f, 0f, 128f, 64f))
            assertEquals(before + 1, BackgroundTileDiagnostics.fallbackCount)
            val diagnostic = assertNotNull(BackgroundTileDiagnostics.lastFallback)
            assertEquals(4096, diagnostic.maximumTiles)
            assertTrue(diagnostic.columns > 4096f && diagnostic.rows > 4096f)
            if (edge == Float.MIN_VALUE) {
                assertEquals(Float.POSITIVE_INFINITY, diagnostic.columns)
                assertEquals(Float.POSITIVE_INFINITY, diagnostic.rows)
            } else {
                assertTrue(diagnostic.columns.isFinite() && diagnostic.rows.isFinite())
            }
            assertEquals(Color.Red.toArgb(), image.getRGB(9, 32))
            assertEquals(Color.Blue.toArgb(), image.getRGB(120, 32))
        }
    }

    @Test
    fun `超限拉伸只覆盖非零原点的有效背景框`() {
        val before = BackgroundTileDiagnostics.fallbackCount
        val image = paint(budgetImage(), Rect(12f, 10f, 140f, 75f))
        assertEquals(before + 1, BackgroundTileDiagnostics.fallbackCount)
        assertEquals(BackgroundTileLimitDiagnostic(64f, 65f, 4096), BackgroundTileDiagnostics.lastFallback)
        assertEquals(Color.Red.toArgb(), image.getRGB(21, 42))
        assertEquals(Color.Blue.toArgb(), image.getRGB(132, 42))
        for ((x, y) in listOf(11 to 42, 140 to 42, 21 to 9, 21 to 75)) {
            assertEquals(Color.White.toArgb(), image.getRGB(x, y))
        }
    }

    @Test
    fun `无效及非有限背景几何不绘制也不记录降级`() {
        val background = budgetImage()
        val rect = Rect(0f, 0f, 128f, 64f)
        val beforeCount = BackgroundTileDiagnostics.fallbackCount
        val beforeLast = BackgroundTileDiagnostics.lastFallback
        for ((image, bounds) in listOf(
            background to Rect(0f, 0f, 0f, 64f),
            background to Rect(Float.NaN, 0f, 128f, 64f),
            background to Rect(0f, 0f, Float.POSITIVE_INFINITY, 64f),
            background to Rect(-Float.MAX_VALUE, 0f, Float.MAX_VALUE, 64f),
            budgetImage(CssBackgroundSize.Explicit(CssLength(Float.NaN), CssLength(1f))) to rect,
            budgetImage(CssBackgroundSize.Explicit(CssLength(Float.POSITIVE_INFINITY), CssLength(1f))) to rect,
            budgetImage(position = CssBackgroundPosition(x = CssLength(Float.NaN))) to rect,
            budgetImage(position = CssBackgroundPosition(y = CssLength(Float.POSITIVE_INFINITY))) to rect,
        )) {
            val painted = paint(image, bounds)
            assertEquals(Color.White.toArgb(), painted.getRGB(9, 32))
            assertEquals(Color.White.toArgb(), painted.getRGB(120, 32))
            assertEquals(beforeCount, BackgroundTileDiagnostics.fallbackCount)
            assertEquals(beforeLast, BackgroundTileDiagnostics.lastFallback)
        }
    }

    private fun pages(css: String, bitmap: ImageBitmap = solidImage(Color.Red, 8, 8)): List<ReaderPage> {
        val chapter = chapter(css, EpubElement("div", mapOf("class" to "box"), listOf(EpubText("背景块"))))
        return paginateChapter(
            chapter, styleChapter(chapter), 240, 320, measurer, trimTextEdges = false,
            imageFor = { bitmap },
        )
    }

    private fun chapter(css: String, vararg nodes: EpubNode): EpubChapter {
        val path = "EPUB/background.xhtml"
        return EpubChapter(
            0, path,
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), nodes.toList()))),
            listOf(EpubStyleSheet(path, "body { margin:0 } p { margin:0; font-size:18px; line-height:28px } $css")),
        )
    }

    private fun solidImage(color: Color, width: Int, height: Int): ImageBitmap =
        Surface.makeRasterN32Premul(width, height).use { surface ->
            CanvasDrawScope().draw(
                cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(width.toFloat(), height.toFloat()),
            ) { drawRect(color) }
            surface.makeImageSnapshot().toComposeImageBitmap()
        }

    private fun asymmetricImage(): ImageBitmap =
        Surface.makeRasterN32Premul(24, 24).use { surface ->
            CanvasDrawScope().draw(
                cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(24f, 24f),
            ) {
                drawRect(Color.Yellow)
                drawRect(Color.Green, size = Size(8f, 24f))
                drawRect(Color.Blue, size = Size(24f, 8f))
                drawRect(Color.Red, size = Size(8f, 8f))
            }
            surface.makeImageSnapshot().toComposeImageBitmap()
        }

    private fun budgetImage(
        size: CssBackgroundSize = CssBackgroundSize.Auto,
        repeat: CssBackgroundRepeat = CssBackgroundRepeat.Repeat,
        position: CssBackgroundPosition = CssBackgroundPosition(),
    ): ReaderBackgroundImage = ReaderBackgroundImage(
        bitmap = Surface.makeRasterN32Premul(2, 1).use { surface ->
            CanvasDrawScope().draw(
                cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(2f, 1f),
            ) {
                drawRect(Color.Blue)
                drawRect(Color.Red, size = Size(1f, 1f))
            }
            surface.makeImageSnapshot().toComposeImageBitmap()
        },
        repeat = repeat, size = size, position = position,
    )

    private fun paint(image: ReaderBackgroundImage, rect: Rect): BufferedImage =
        Surface.makeRasterN32Premul(160, 96).use { surface ->
            CanvasDrawScope().draw(
                cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(160f, 96f),
            ) {
                drawRect(Color.White)
                drawReaderBackgroundImage(image, rect)
            }
            surface.makeImageSnapshot().use { snapshot ->
                checkNotNull(snapshot.encodeToData(EncodedImageFormat.PNG)).use {
                    ImageIO.read(ByteArrayInputStream(it.bytes))
                }
            }
        }

    private fun paint(page: ReaderPage): BufferedImage =
        Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
            CanvasDrawScope().draw(
                cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat()),
            ) {
                drawRect(Color.White)
                drawReaderPage(page, null)
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
            }
        }
}
