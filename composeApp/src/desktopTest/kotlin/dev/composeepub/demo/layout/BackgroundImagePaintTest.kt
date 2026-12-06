package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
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
    fun `repeat 非对称瓦片的正负超周期及零偏移相位对齐冻结基线`() {
        // 期望据 Spectacular@9da4dc26870cc849df83b3e770aa829e7a96ba65：
        // packages/reader_core/lib/paint/background_tiles.dart:238-261。
        // 24×24 瓦片正偏移 (6,10) 从 (-6,-10) 起铺，负偏移从 (-18,-14) 起铺。
        val positive = listOf(Color.Green, Color.Yellow, Color.Red, Color.Blue, Color.Blue)
        val negative = listOf(Color.Yellow, Color.Green, Color.Blue, Color.Red, Color.Red)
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
                    "定位 $position 的像素 $point 应符合冻结相位")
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
        assertEquals(Color.Red.toArgb(), image.getRGB(0, 38))
        assertEquals(Color.Blue.toArgb(), image.getRGB(12, 38))
        assertEquals(Color.Green.toArgb(), image.getRGB(0, 48))
        assertEquals(Color.Yellow.toArgb(), image.getRGB(12, 48))
        assertEquals(Color.Red.toArgb(), image.getRGB(239, 38))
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
        ).single()
        val image = paint(page)
        assertEquals(Color.White.toArgb(), image.getRGB(8, 8))
        assertEquals(Color.Red.toArgb(), image.getRGB(225, 75))
        assertEquals(Color.White.toArgb(), image.getRGB(200, 40))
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
    fun `body 背景图作为整页作者背景`() {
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
        assertEquals(Color.Red.toArgb(), image.getRGB(235, 315))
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
