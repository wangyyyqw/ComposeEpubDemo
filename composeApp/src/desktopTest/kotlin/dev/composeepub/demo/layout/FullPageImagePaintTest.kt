package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.LayoutDirection
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

class FullPageImagePaintTest {
    private val bands = listOf(Color.Red, Color.Green, Color.Blue)

    @Test
    fun `无裁切图片仍将整张原图缩放到原目标矩形`() {
        val bitmap = stripeBitmap()
        val target = Rect(1f, 1f, 7f, 3f)
        val image = paint(page(8, 4, target, bitmap), canvasWidth = 9)

        for (y in 1..2) {
            assertEquals(Color.Red.toArgb(), image.getRGB(1, y))
            assertEquals(Color.Red.toArgb(), image.getRGB(2, y))
            assertEquals(Color.Green.toArgb(), image.getRGB(3, y))
            assertEquals(Color.Green.toArgb(), image.getRGB(4, y))
            assertEquals(Color.Blue.toArgb(), image.getRGB(5, y))
            assertEquals(Color.Blue.toArgb(), image.getRGB(6, y))
        }
        assertEquals(Color.White.toArgb(), image.getRGB(0, 1))
        assertEquals(Color.White.toArgb(), image.getRGB(7, 1))
        assertEquals(Color.White.toArgb(), image.getRGB(8, 1), "页视口外不得绘制")
    }

    private fun page(
        viewportWidth: Int,
        viewportHeight: Int,
        rect: Rect,
        bitmap: ImageBitmap,
    ) = ReaderPage(
        spineIndex = 0,
        chapterPath = "EPUB/image.xhtml",
        viewportWidth = viewportWidth,
        viewportHeight = viewportHeight,
        firstOffset = 0,
        endOffset = 0,
        sourceText = "",
        firstCfi = null,
        endCfi = null,
        lines = emptyList(),
        images = listOf(ReaderImage(
            anchorOffset = 0,
            domPath = null,
            cfi = null,
            resourcePath = null,
            rect = rect,
            bitmap = bitmap,
        )),
        backgrounds = emptyList(),
        textSlices = emptyList(),
    )

    private fun stripeBitmap(): ImageBitmap = Surface.makeRasterN32Premul(12, 4).use { surface ->
        CanvasDrawScope().draw(
            cssDensity,
            LayoutDirection.Ltr,
            surface.canvas.asComposeCanvas(),
            Size(12f, 4f),
        ) {
            for ((index, color) in bands.withIndex()) {
                drawRect(color, Offset(index * 4f, 0f), Size(4f, 4f))
            }
        }
        surface.makeImageSnapshot().toComposeImageBitmap()
    }

    private fun paint(page: ReaderPage, canvasWidth: Int): BufferedImage =
        Surface.makeRasterN32Premul(canvasWidth, page.viewportHeight).use { surface ->
            CanvasDrawScope().draw(
                cssDensity,
                LayoutDirection.Ltr,
                surface.canvas.asComposeCanvas(),
                Size(canvasWidth.toFloat(), page.viewportHeight.toFloat()),
            ) {
                drawRect(Color.White)
                drawReaderPage(page)
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use {
                    ImageIO.read(ByteArrayInputStream(it.bytes))
                }
            }
        }
}
