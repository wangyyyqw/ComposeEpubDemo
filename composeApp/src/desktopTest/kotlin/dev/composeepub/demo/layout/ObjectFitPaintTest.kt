package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

class ObjectFitPaintTest {
    private val density = Density(1f, 1f)
    private val measurer = TextMeasurer(createFontFamilyResolver(), density, LayoutDirection.Ltr)

    @Test
    fun `object-fit与object-position按内容盒裁切缩放和对齐`() {
        val css = """
            html, body { margin: 0; padding: 0 }
            img { display: block; margin: 0; width: 100px; height: 50px }
            .cover-top { object-fit: cover; object-position: left top }
            .cover-bottom { object-fit: cover; object-position: left bottom }
            .contain-left { object-fit: contain; object-position: left center }
            .contain-right { object-fit: contain; object-position: right center }
            .none-center { object-fit: none; object-position: center }
            .scale-down { object-fit: scale-down; object-position: left top }
        """.trimIndent()
        val nodes = listOf("cover-top", "cover-bottom", "contain-left", "contain-right", "none-center", "scale-down")
            .map { EpubElement("img", mapOf("class" to it, "src" to "half.png"), emptyList()) }
        val chapter = EpubChapter(
            0, "OPS/object.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), nodes))),
            listOf(EpubStyleSheet("OPS/object.css", css)),
        )
        val pages = paginateChapter(chapter, styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null),
            200, 600, measurer, trimTextEdges = false) { halfBitmap() }
        val page = pages.single()
        val images = page.images
        assertEquals(6, images.size)
        val painted = paint(page)
        val x = 0
        fun colorOf(image: ReaderImage, relativeY: Int, relativeX: Int = 50): Int {
            val rect = image.contentRect
            return painted.getRGB(rect.left.toInt() + relativeX, rect.top.toInt() + relativeY)
        }

        val coverTop = images[0]
        assertEquals(RED, colorOf(coverTop, 10))
        assertEquals(RED, colorOf(coverTop, 45))
        val coverBottom = images[1]
        assertEquals(BLUE, colorOf(coverBottom, 10))
        assertEquals(BLUE, colorOf(coverBottom, 45))

        val containLeft = images[2]
        assertEquals(RED, painted.getRGB(containLeft.contentRect.left.toInt() + 10, containLeft.contentRect.top.toInt() + 10))
        assertEquals(BLUE, painted.getRGB(containLeft.contentRect.left.toInt() + 10, containLeft.contentRect.top.toInt() + 40))
        assertEquals(Color.White.toArgb(), painted.getRGB(containLeft.contentRect.left.toInt() + 80, containLeft.contentRect.top.toInt() + 10))
        val containRight = images[3]
        assertEquals(Color.White.toArgb(), painted.getRGB(containRight.contentRect.left.toInt() + 10, containRight.contentRect.top.toInt() + 10))
        assertEquals(RED, painted.getRGB(containRight.contentRect.left.toInt() + 60, containRight.contentRect.top.toInt() + 10))
        assertEquals(BLUE, painted.getRGB(containRight.contentRect.left.toInt() + 60, containRight.contentRect.top.toInt() + 40))

        val noneCenter = images[4]
        assertEquals(RED, colorOf(noneCenter, 10))
        assertEquals(BLUE, colorOf(noneCenter, 40))
        val scaleDown = images[5]
        assertEquals(RED, painted.getRGB(scaleDown.contentRect.left.toInt() + 10, scaleDown.contentRect.top.toInt() + 10))
        assertEquals(BLUE, painted.getRGB(scaleDown.contentRect.left.toInt() + 10, scaleDown.contentRect.top.toInt() + 40))
        assertEquals(Color.White.toArgb(), painted.getRGB(scaleDown.contentRect.left.toInt() + 80, scaleDown.contentRect.top.toInt() + 10))
    }

    private fun paint(page: ReaderPage): BufferedImage =
        Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
            CanvasDrawScope().draw(density, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
                drawRect(Color.White)
                drawReaderPage(page, prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black)))
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use {
                    ImageIO.read(ByteArrayInputStream(it.bytes))
                }
            }
        }

    private fun halfBitmap(): ImageBitmap = ImageBitmap(100, 100).also { bitmap ->
        CanvasDrawScope().draw(density, LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(bitmap), Size(100f, 100f)) {
            drawRect(Color(0xFFFF0000), Offset.Zero, Size(100f, 50f))
            drawRect(Color(0xFF0000FF), Offset(0f, 50f), Size(100f, 50f))
        }
    }

    private companion object {
        const val RED = 0xFFFF0000.toInt()
        const val BLUE = 0xFF0000FF.toInt()
    }
}
