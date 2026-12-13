package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.security.MessageDigest
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Color
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopGlyphCoverageTest {
    @Test
    fun `两次八位覆盖率的所有组合与硬件白纸合成一致`() {
        val pixels = render("سلام") {
            val info = ImageInfo(256, 256, ColorType.ALPHA_8, ColorAlphaType.PREMUL)
            for (shift in listOf(0, 8)) {
                val mask = ByteArray(256 * 256) { (it shr shift).toByte() }
                Image.makeRaster(info, mask, 256).use { image ->
                    Paint().use { drawContext.canvas.nativeCanvas.drawImage(image, 0f, 0f, it) }
                }
            }
        }
        // Apple M4 上两次独立绘制 R8 覆盖率到 BGR10_XR 白底，按从左到右、从上到下取灰度。
        val gray = ByteArray(pixels.size) { pixels[it].toByte() }
        val hash = MessageDigest.getInstance("SHA-256").digest(gray).joinToString("") { "%02x".format(it.toInt() and 255) }
        assertEquals("744c4b56253f57c5a71e9491bebc881472719509a136a06123f4390da8c6b06f", hash)
        assertTrue(pixels.indices.all {
            val value = gray[it].toInt() and 255
            pixels[it] == Color.makeRGB(value, value, value)
        })
    }

    @Test
    fun `有作者前景色时保留原色和先前的笔画`() {
        val pixels = render("سلام") {
            drawRect(androidx.compose.ui.graphics.Color.Black, size = Size(128f, 256f))
            drawRect(androidx.compose.ui.graphics.Color.Red, size = Size(256f, 128f))
        }
        assertEquals(Color.RED, pixels[0])
        assertEquals(Color.BLACK, pixels[255 * 256])
        assertEquals(Color.WHITE, pixels.last())
    }

    private fun render(text: String, draw: DrawScope.() -> Unit): IntArray =
        Surface.makeRasterN32Premul(256, 256).use { surface ->
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(256f, 256f)) {
                assertTrue(drawWhiteLinkLayer(Rect(0f, 0f, 256f, 256f), text, draw))
            }
            Bitmap().use { bitmap ->
                bitmap.allocPixels(surface.imageInfo)
                assertTrue(surface.readPixels(bitmap, 0, 0))
                IntArray(256 * 256) { bitmap.getColor(it % 256, it / 256) }
            }
        }
}
