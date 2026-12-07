package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import javax.imageio.ImageIO

class PageTurnCurl3dPaintTest {
    @Test
    fun `白纹理与非白顶点色逐通道相乘`() {
        val image = paint(10, 10) {
            drawCurl3dMesh(
                positions = triangle,
                textureCoordinates = repeatedUv(0.5f, 0.5f),
                colors = List(3) { Color(0.25f, 0.5f, 0.75f) },
                indices = triangleIndices,
                texture = solidBitmap(Color.White),
            )
        }

        assertColor(image, 3, 3, red = 64, green = 128, blue = 191)
    }

    @Test
    fun `无纹理半透明黑色顶点色作为阴影叠白底`() {
        val image = paint(10, 10) {
            drawRect(Color.White)
            drawCurl3dMesh(
                positions = triangle,
                textureCoordinates = List(3) { Offset.Zero },
                colors = List(3) { Color.Black.copy(alpha = 0.5f) },
                indices = triangleIndices,
            )
        }

        assertColor(image, 3, 3, red = 128, green = 128, blue = 128)
    }

    @Test
    fun `纹理和顶点 alpha 相乘后再叠加已有底色`() {
        val image = paint(10, 10) {
            drawRect(Color.White)
            drawCurl3dMesh(
                positions = triangle,
                textureCoordinates = repeatedUv(0.5f, 0.5f),
                colors = List(3) { Color(0.5f, 0.25f, 0.75f, 0.5f) },
                indices = triangleIndices,
                texture = solidBitmap(Color(0.8f, 0.6f, 0.4f, 0.5f)),
            )
        }

        // 乘色后 unpremultiplied RGB=(0.4, 0.15, 0.3)、alpha=0.25；叠白底约为 (217, 201, 210)。
        assertColor(image, 3, 3, red = 217, green = 201, blue = 210, tolerance = 2)
    }

    @Test
    fun `纹理坐标按原像素采样且最近邻不混入相邻色条`() {
        val texture = stripeBitmap()
        val image = paint(8, 6) {
            drawRect(Color.White)
            drawCurl3dMesh(
                positions = listOf(Offset(1f, 1f), Offset(7f, 1f), Offset(1f, 5f), Offset(7f, 5f)),
                textureCoordinates = listOf(Offset(0f, 0f), Offset(6f, 0f), Offset(0f, 4f), Offset(6f, 4f)),
                colors = List(4) { Color.White },
                indices = listOf(0, 1, 2, 1, 3, 2),
                texture = texture,
            )
        }

        for (x in 1..2) assertColor(image, x, 2, red = 255, green = 0, blue = 0)
        for (x in 3..4) assertColor(image, x, 2, red = 0, green = 255, blue = 0)
        for (x in 5..6) assertColor(image, x, 2, red = 0, green = 0, blue = 255)
    }

    private fun paint(width: Int, height: Int, block: DrawScope.() -> Unit): BufferedImage =
        Surface.makeRasterN32Premul(width, height).use { surface ->
            CanvasDrawScope().draw(
                Density(1f),
                LayoutDirection.Ltr,
                surface.canvas.asComposeCanvas(),
                Size(width.toFloat(), height.toFloat()),
            ) { block() }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use {
                    ImageIO.read(ByteArrayInputStream(it.bytes))
                }
            }
        }

    private fun solidBitmap(color: Color): ImageBitmap = Surface.makeRasterN32Premul(1, 1).use { surface ->
        CanvasDrawScope().draw(
            Density(1f), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(1f, 1f),
        ) {
            drawRect(color)
        }
        surface.makeImageSnapshot().toComposeImageBitmap()
    }

    private fun stripeBitmap(): ImageBitmap = Surface.makeRasterN32Premul(6, 4).use { surface ->
        CanvasDrawScope().draw(
            Density(1f), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(6f, 4f),
        ) {
            drawRect(Color.Red, size = Size(2f, 4f))
            drawRect(Color.Green, topLeft = Offset(2f, 0f), size = Size(2f, 4f))
            drawRect(Color.Blue, topLeft = Offset(4f, 0f), size = Size(2f, 4f))
        }
        surface.makeImageSnapshot().toComposeImageBitmap()
    }

    private fun repeatedUv(x: Float, y: Float) = List(3) { Offset(x, y) }

    private fun assertColor(
        image: BufferedImage,
        x: Int,
        y: Int,
        red: Int,
        green: Int,
        blue: Int,
        tolerance: Int = 1,
    ) {
        val actual = image.getRGB(x, y)
        assertChannel(red, actual ushr 16 and 0xff, "red", x, y, tolerance)
        assertChannel(green, actual ushr 8 and 0xff, "green", x, y, tolerance)
        assertChannel(blue, actual and 0xff, "blue", x, y, tolerance)
    }

    private fun assertChannel(expected: Int, actual: Int, channel: String, x: Int, y: Int, tolerance: Int) {
        assertTrue(
            abs(expected - actual) <= tolerance,
            "($x, $y) 的 $channel 应为 $expected±$tolerance，实际为 $actual",
        )
    }

    private companion object {
        val triangle = listOf(Offset(1f, 1f), Offset(9f, 1f), Offset(1f, 9f))
        val triangleIndices = listOf(0, 1, 2)
    }
}
