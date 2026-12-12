package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.layout.drawFilteredImage
import org.jetbrains.skia.Surface
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import org.jetbrains.skia.SamplingMode
import kotlin.math.roundToInt

/** 先按 JPEG 支持的八分之一档解码，再线性缩放到内容视口的物理宽度。 */
internal fun sampleDesktopFullPage(bytes: ByteArray, width: Int): ImageBitmap? {
    if (bytes.size < 2 || bytes[0] != 0xff.toByte() || bytes[1] != 0xd8.toByte()) return null
    Data.makeFromBytes(bytes).use { data ->
        Codec.makeFromData(data).use { codec ->
            if (width >= codec.width) return null
            val height = (codec.height.toLong() * width / codec.width).toInt().coerceAtLeast(1)
            val step = (8.0 * width / codec.width).roundToInt().coerceIn(1, 8)
            fun dimension(value: Int) = (value * step + 7) / 8
            Bitmap().use { decoded ->
                if (!decoded.allocN32Pixels(dimension(codec.width), dimension(codec.height), true)) return null
                codec.readPixels(decoded)
                decoded.setImmutable()
                return decoded.resizeFullPage(width, height)
            }
        }
    }
}

private fun Bitmap.resizeFullPage(width: Int, height: Int): ImageBitmap? {
    val output = Bitmap()
    if (!output.allocN32Pixels(width, height, true)) return null
    Image.makeFromBitmap(this).use { source ->
        output.peekPixels()?.use { pixels ->
            var painted = false
            Surface.makeRasterDirect(pixels).use { surface ->
                CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                    Size(width.toFloat(), height.toFloat())) {
                    painted = drawFilteredImage(this@resizeFullPage.asComposeImageBitmap(),
                        Rect(0f, 0f, width.toFloat(), height.toFloat()))
                }
            }
            if (!painted && !source.scalePixels(pixels, SamplingMode.LINEAR, false)) return null
        } ?: return null
    }
    output.setImmutable()
    return output.asComposeImageBitmap()
}
