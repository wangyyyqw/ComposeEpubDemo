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

    private fun pages(css: String): List<ReaderPage> {
        val chapter = chapter(css, EpubElement("div", mapOf("class" to "box"), listOf(EpubText("背景块"))))
        return paginateChapter(
            chapter, styleChapter(chapter), 240, 320, measurer, trimTextEdges = false,
            imageFor = { solidImage(Color.Red, 8, 8) },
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
