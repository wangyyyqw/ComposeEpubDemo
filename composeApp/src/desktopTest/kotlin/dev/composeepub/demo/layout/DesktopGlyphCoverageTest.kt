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
import org.jetbrains.skia.PictureRecorder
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

    @Test
    fun `透明纸面压缩后延迟回放仍保留预乘颜色和灰阶`() {
        val rgba = ByteArray(256 * 256 * 4)
        for (pixel in 0 until 256 * 256) {
            val x = pixel % 256
            val y = pixel / 256
            rgba[4 * pixel] = x.toByte()
            rgba[4 * pixel + 1] = (if (x % 4 == 0) x else 255 - x).toByte()
            rgba[4 * pixel + 2] = (if (x % 4 == 0) x else x * 13 + y * 3).toByte()
            rgba[4 * pixel + 3] = y.toByte()
        }
        val picture = PictureRecorder().use { recorder ->
            val canvas = recorder.beginRecording(org.jetbrains.skia.Rect.makeWH(256f, 256f))
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, canvas.asComposeCanvas(), Size(256f, 256f)) {
                assertTrue(drawWhiteLinkLayer(Rect(0f, 0f, 256f, 256f), null) {
                    val info = ImageInfo(256, 256, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
                    Image.makeRaster(info, rgba, 1024).use { drawContext.canvas.nativeCanvas.drawImage(it, 0f, 0f) }
                })
            }
            recorder.finishRecordingAsPicture()
        }
        val pixels = picture.use {
            Surface.makeRasterN32Premul(256, 256).use { surface ->
                surface.canvas.drawPicture(it)
                surface.colors()
            }
        }
        // 旧白纸着色器输出的 BGRA 摘要，按行覆盖全部透明度和 256 档源色。
        val bgra = ByteArray(rgba.size) { (pixels[it / 4] ushr (8 * (it % 4))).toByte() }
        val hash = MessageDigest.getInstance("SHA-256").digest(bgra).joinToString("") { "%02x".format(it.toInt() and 255) }
        assertEquals("1ae11e62731dbb9418dd09940be3b9f5f301f1b3b6cd90a8f113fded9b85ea6b", hash)
    }

    private fun render(text: String, draw: DrawScope.() -> Unit): IntArray =
        Surface.makeRasterN32Premul(256, 256).use { surface ->
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(256f, 256f)) {
                assertTrue(drawWhiteLinkLayer(Rect(0f, 0f, 256f, 256f), text, draw))
            }
            surface.colors()
        }

    private fun Surface.colors(): IntArray = Bitmap().use { bitmap ->
        bitmap.allocPixels(imageInfo)
        assertTrue(readPixels(bitmap, 0, 0))
        IntArray(256 * 256) { bitmap.getColor(it % 256, it / 256) }
    }
}
