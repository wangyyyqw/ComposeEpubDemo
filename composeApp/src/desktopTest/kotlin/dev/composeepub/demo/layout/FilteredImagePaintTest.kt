package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FilteredImagePaintTest {
    @Test
    fun `整页纹理按像素中心插值并夹取两端纹素`() {
        Surface.makeRasterN32Premul(2, 1).use { source ->
            source.canvas.clear(0xFFFF0000.toInt())
            org.jetbrains.skia.Paint().use { paint ->
                paint.color = 0xFF00FF00.toInt()
                source.canvas.drawRect(org.jetbrains.skia.Rect.makeXYWH(1f, 0f, 1f, 1f), paint)
            }
            source.makeImageSnapshot().use { image ->
                val bitmap = image.toComposeImageBitmap()
                Surface.makeRasterN32Premul(3, 1).use { output ->
                    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, output.canvas.asComposeCanvas(), Size(3f, 1f)) {
                        drawRect(Color.White)
                        assertTrue(drawFilteredImage(bitmap, Rect(0f, 0f, 3f, 1f)))
                        assertFalse(drawFilteredImage(bitmap, Rect(0f, 0f, .5f, .25f)))
                    }
                    Bitmap().use { read ->
                        check(read.allocPixels(output.imageInfo))
                        output.makeImageSnapshot().use { check(it.readPixels(read)) }
                        assertEquals(0xFFFF0000.toInt(), read.getColor(0, 0))
                        assertEquals(0xFF808000.toInt(), read.getColor(1, 0))
                        assertEquals(0xFF00FF00.toInt(), read.getColor(2, 0))
                    }
                }
            }
        }
    }
}
