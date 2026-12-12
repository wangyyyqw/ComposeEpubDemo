package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.asSkiaBitmap
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class DesktopFullPageDecodeTest {
    @Test
    fun `JPEG原生档位已经等于目标尺寸时不再次量化纹素`() {
        val picture = BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB)
        for (y in 0..15) for (x in 0..15) {
            picture.setRGB(x, y, ((x * 13) shl 16) or ((y * 13) shl 8) or 0x45)
        }
        val bytes = ByteArrayOutputStream().use { out ->
            check(ImageIO.write(picture, "jpg", out))
            out.toByteArray()
        }
        val actual = assertNotNull(sampleDesktopFullPage(bytes, 14)).asSkiaBitmap()
        assertEquals(14, actual.width)
        assertEquals(14, actual.height)
        // 7/8 原生 JPEG 档位独立解码，不使用正式缩放或纹理着色器生成期望颜色。
        Data.makeFromBytes(bytes).use { data ->
            Codec.makeFromData(data).use { codec ->
                Bitmap().use { expected ->
                    check(expected.allocN32Pixels(14, 14, true))
                    codec.readPixels(expected)
                    for (y in 0..13) for (x in 0..13) {
                        assertEquals(expected.getColor(x, y), actual.getColor(x, y), "纹素($x,$y)")
                    }
                }
            }
        }
    }
}
