package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssBorderSide
import dev.composeepub.demo.css.CssBorderStyle
import dev.composeepub.demo.css.CssBorders
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertContentEquals

class UniformBorderPaintTest {
    @Test
    fun `完整及克隆等边实线框只描边一次`() {
        val box = Rect(4.2f, 5.7f, 53.6f, 40.1f)
        val side = CssBorderSide(2f, CssBorderStyle.Solid, 0xA6333333u)
        val sides = CssBorders(side, side, side, side)
        val reference = raster { drawRect(Color(0xA6333333), box.deflate(1f).topLeft,
            box.deflate(1f).size, style = Stroke(2f)) }
        for (border in listOf(ReaderBorder(sides, box, true, true),
            ReaderBorder(sides, box, false, false, clone = true))) {
            assertContentEquals(reference, raster { drawReaderBorder(border, BlendMode.SrcOver) })
        }
    }

    @Test
    fun `零宽实线框不绘制发丝线`() {
        val side = CssBorderSide(0f, CssBorderStyle.Solid, 0xFF333333u)
        val border = ReaderBorder(CssBorders(side, side, side, side), Rect(4f, 5f, 54f, 41f), true, true)
        assertContentEquals(raster {}, raster { drawReaderBorder(border, BlendMode.SrcOver) })
    }

    private fun raster(draw: DrawScope.() -> Unit): ByteArray =
        Surface.makeRasterN32Premul(192, 150).use { surface ->
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(192f, 150f)) {
                drawRect(Color.White)
                scale(3f, pivot = Offset.Zero, block = draw)
            }
            Bitmap().use { bitmap ->
                check(bitmap.allocPixels(surface.imageInfo))
                surface.makeImageSnapshot().use { check(it.readPixels(bitmap)) }
                checkNotNull(bitmap.readPixels())
            }
        }
}
