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
import dev.composeepub.demo.css.CssBackgroundClip
import dev.composeepub.demo.css.CssBorderSide
import dev.composeepub.demo.css.CssBorderStyle
import dev.composeepub.demo.css.CssBorders
import dev.composeepub.demo.css.CssClipPath
import dev.composeepub.demo.css.CssClipPathKind
import dev.composeepub.demo.css.CssInsets
import dev.composeepub.demo.css.CssLength
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UniformBorderPaintTest {
    @Test
    fun `完整及克隆等边实线框匹配冻结半透明覆盖`() {
        val box = Rect(4.2f, 5.7f, 53.6f, 40.1f)
        val side = CssBorderSide(2f, CssBorderStyle.Solid, 0xA6333333u)
        val sides = CssBorders(side, side, side, side)
        // 同款 flutter_tester 独立绘制的 BGRA 摘要，覆盖全部 192×150 像素。
        val reference = "f19edf36ec73707ca690e2bb56f82e1ce042aeaea8f122231d3e13673a217e7b"
        for (border in listOf(ReaderBorder(sides, box, true, true),
            ReaderBorder(sides, box, false, false, clone = true))) {
            val pixels = raster { drawReaderBorder(border, BlendMode.SrcOver) }
            assertEquals(reference, MessageDigest.getInstance("SHA-256").digest(pixels)
                .joinToString("") { "%02x".format(it.toInt() and 255) })
        }
    }

    @Test
    fun `恒色描边保留原生黑色边框的完整几何覆盖`() {
        val box = Rect(4.2f, 5.7f, 53.6f, 40.1f)
        val side = CssBorderSide(2f, CssBorderStyle.Solid, 0xFF000000u)
        val border = ReaderBorder(CssBorders(side, side, side, side), box, true, true)
        val reference = raster { drawRect(Color.Black, box.deflate(1f).topLeft,
            box.deflate(1f).size, style = Stroke(2f)) }
        assertContentEquals(reference, raster { drawReaderBorder(border, BlendMode.SrcOver) })
    }

    @Test
    fun `零宽实线框不绘制发丝线`() {
        val side = CssBorderSide(0f, CssBorderStyle.Solid, 0xFF333333u)
        val border = ReaderBorder(CssBorders(side, side, side, side), Rect(4f, 5f, 54f, 41f), true, true)
        assertContentEquals(raster {}, raster { drawReaderBorder(border, BlendMode.SrcOver) })
    }

    @Test
    fun `表格分片末端裁掉边框的抗锯齿外沿`() {
        val side = CssBorderSide(1f, CssBorderStyle.Solid, 0xFF666666u)
        val border = ReaderBorder(CssBorders(side, side, side, side),
            Rect(4f, 6.25f, 54f, 40.75f), true, true, tableCell = true)
        val original = raster { drawReaderBorder(border, BlendMode.SrcOver) }
        val clipped = raster { drawReaderBorder(border.copy(clipBottom = 40.75f), BlendMode.SrcOver) }
        fun channel(bytes: ByteArray, y: Int) = bytes[(y * 192 + 60) * 4].toInt() and 255
        assertTrue(channel(clipped, 122) > channel(original, 122))
        assertEquals(0x66, channel(clipped, 120))
        assertEquals(255, channel(clipped, 123))
    }

    @Test
    fun `未触及表格分片下沿的边框保持原覆盖率`() {
        val side = CssBorderSide(1f, CssBorderStyle.Solid, 0xFF666666u)
        val border = ReaderBorder(CssBorders(side, side, side, side),
            Rect(4f, 6.25f, 54f, 40.75f), true, true, tableCell = true)
        assertContentEquals(raster { drawReaderBorder(border, BlendMode.SrcAtop) },
            raster { drawReaderBorder(border.copy(clipBottom = 45f), BlendMode.SrcAtop) })
    }

    @Test
    fun `白纸单元格四边与冻结软件绘制的整框及分片覆盖一致`() {
        val side = CssBorderSide(1f, CssBorderStyle.Solid, 0xFF666666u)
        val border = ReaderBorder(CssBorders(side, side, side, side),
            Rect(4.4f, 6.25f, 54.4f, 40.75f), true, true, tableCell = true)
        // flutter_tester 在三倍纸面先裁分片，再依次画上、下、左、右四条线，取全图 BGRA。
        val references = mapOf(
            45.2f to "7755bfc4d8fd79cd1a818bbaa3d83b32023a546d8e24cf9f417b6b2926c1cc3c",
            40.75f to "019c04360890d5532ce0bcbf5e1b3bf511b6050a1211f1aa1b7837aae752980d",
        )
        for ((bottom, reference) in references) {
            val pixels = raster { drawReaderBorder(border.copy(clipBottom = bottom), BlendMode.SrcAtop) }
            assertEquals(reference, MessageDigest.getInstance("SHA-256").digest(pixels)
                .joinToString("") { "%02x".format(it.toInt() and 255) }, "分片下沿 $bottom")
        }
    }

    @Test
    fun `四边混合线型保留虚线方端和双线间隙并绘制圆点`() {
        fun side(style: CssBorderStyle) = CssBorderSide(4f, style, 0xFF000000u)
        val sides = CssBorders(side(CssBorderStyle.Solid), side(CssBorderStyle.Dashed),
            side(CssBorderStyle.Dotted), side(CssBorderStyle.Double))
        val box = Rect(4f, 5f, 176.5f, 42.7f)
        val pixels = raster(width = 600) { drawReaderBorder(ReaderBorder(sides, box, true, true), BlendMode.SrcOver) }
        fun ink(x: Int, y: Int) = channel(pixels, x, y, 600)
        assertEquals(0, ink(60, 16))
        assertEquals(0, ink(528, 51))
        assertEquals(255, ink(528, 43))
        assertEquals(0, ink(13, 60))
        assertEquals(255, ink(18, 60))
        assertEquals(0, ink(23, 60))
        assertEquals(0, ink(42, 122))
        assertEquals(255, ink(36, 127))
        assertEquals(255, ink(54, 122))
    }

    @Test
    fun 多色圆角保留弧线和每一侧的颜色且双线有空隙() {
        val radius = CssClipPath(CssClipPathKind.Inset, insetRadiiX = List(4) { CssLength(16f) })
        for (style in listOf(CssBorderStyle.Solid, CssBorderStyle.Double)) {
            val dark = CssBorderSide(6f, style, 0xFF000000u)
            // 品红在 RGBA 和 BGRA 下的通道顺序相同。
            val magenta = CssBorderSide(9f, style, 0xFFFF00FFu)
            val sides = CssBorders(dark, magenta, dark, magenta)
            val box = ReaderBackgroundBox(sides, CssInsets(), CssBackgroundClip.BorderBox, radius)
            val border = ReaderBorder(sides, Rect(4f, 5f, 60f, 45f), true, true, roundedBox = box)
            val pixels = raster { drawReaderBorder(border, BlendMode.SrcOver) }
            fun pixel(x: Int, y: Int, component: Int = 0) = pixels[(y * 192 + x) * 4 + component].toInt() and 255
            assertEquals(255, pixel(15, 18, 1))
            assertEquals(0, pixel(96, 18))
            assertEquals(255, pixel(16, 75))
            assertEquals(0, pixel(16, 75, 1))
            assertEquals(0, pixel(27, 30, 1))
            assertEquals(255, pixel(48, 48, 1))
            val gap = if (style == CssBorderStyle.Double) 255 else 0
            assertEquals(gap, pixel(96, 24))
            assertEquals(gap, pixel(25, 75, 1))
        }
    }

    @Test
    fun 超高圆角等比缩小后再计算内圈和底色() {
        val side = CssBorderSide(8f, CssBorderStyle.Solid, 0xFF000000u)
        val sides = CssBorders(side, side, side, side)
        fun draw(scale: Float): ByteArray {
            val radius = CssClipPath(CssClipPathKind.Inset,
                insetRadiiX = listOf(22f, 12f, 14f, 22f).map { CssLength(it * scale) },
                insetRadiiY = listOf(20f, 10f, 14f, 20f).map { CssLength(it * scale) })
            val box = ReaderBackgroundBox(sides, CssInsets(), CssBackgroundClip.PaddingBox, radius)
            val rect = Rect(4f, 5f, 60f, 45f)
            val border = ReaderBorder(sides, rect, true, true, roundedBox = box)
            return raster {
                val inner = box.paddingBox(rect)
                drawPath(box.innerShape(rect, inner).shape(inner), Color.Gray)
                drawReaderBorder(border, BlendMode.SrcOver)
            }
        }
        assertContentEquals(draw(1f), draw(2f))
    }

    @Test
    fun 闭合圆角从左上切点起笔并均分虚线和圆点的间隔() {
        val radius = CssClipPath(CssClipPathKind.Inset, insetRadiiX = List(4) { CssLength(38f) })
        for (style in listOf(CssBorderStyle.Dashed, CssBorderStyle.Dotted)) {
            val side = CssBorderSide(6f, style, 0xFF000000u)
            val sides = CssBorders(side, side, side, side)
            val box = ReaderBackgroundBox(sides, CssInsets(), CssBackgroundClip.BorderBox, radius)
            val border = ReaderBorder(sides, Rect(0f, 0f, 272f, 76f), true, true, roundedBox = box)
            val pixels = raster(816, 228) { drawReaderBorder(border, BlendMode.SrcOver) }
            fun ink(x: Int) = channel(pixels, x * 3, 9, 816)
            // Chrome 三倍纸面，直段从 38px 开始。检查首尾两个周期，防止余量堆在接缝处。
            if (style == CssBorderStyle.Dashed) {
                for (x in listOf(38, 218)) {
                    assertEquals(0, ink(x + 2))
                    assertEquals(255, ink(x + 14))
                }
            } else {
                for (x in listOf(38, 218)) {
                    assertEquals(0, ink(x))
                    assertEquals(255, ink(x + 6))
                }
            }
        }
    }

    @Test
    fun 细虚线按绘制密度选择长短周期() {
        val side = CssBorderSide(2f, CssBorderStyle.Dashed, 0xFF000000u)
        val sides = CssBorders(side, side, side, side)
        val radius = CssClipPath(CssClipPathKind.Inset, insetRadiiX = List(4) { CssLength(38f) })
        val rounded = ReaderBackgroundBox(sides, CssInsets(), CssBackgroundClip.BorderBox, radius)
        val border = ReaderBorder(sides, Rect(0f, 0f, 272f, 76f), true, true, roundedBox = rounded)
        fun ink(density: Float): Int {
            val pixels = raster(816, 228, density) { drawReaderBorder(border, BlendMode.SrcOver) }
            return channel(pixels, 43 * 3, 3, 816)
        }
        assertEquals(0, ink(1f))
        assertEquals(255, ink(3f))
    }

    @Test
    fun 缺边虚线沿底部圆角绘制且不补画顶边() {
        val side = CssBorderSide(2f, CssBorderStyle.Dashed, 0xFF000000u)
        val sides = CssBorders(left = side, right = side, bottom = side)
        val radii = listOf(0f, 0f, 15f, 15f).map { CssLength(it) }
        val radius = CssClipPath(CssClipPathKind.Inset, insetRadiiX = radii, insetRadiiY = radii)
        val box = ReaderBackgroundBox(sides, CssInsets(), CssBackgroundClip.BorderBox, radius)
        val border = ReaderBorder(sides, Rect(4f, 5f, 60f, 45f), true, true, roundedBox = box)
        val pixels = raster { drawReaderBorder(border, BlendMode.SrcOver) }
        assertTrue((21..170).all { channel(pixels, it, 17) == 255 })
        for (x in listOf(14, 176)) {
            assertTrue((22..83).any { channel(pixels, x, it) == 0 })
            assertTrue((119..134).all { channel(pixels, x, it) == 255 })
        }
        for (xs in listOf(19..45, 147..172)) {
            assertTrue(xs.any { x -> (103..126).any { y -> channel(pixels, x, y) < 80 } })
        }
        val bottom = (60..130).map { channel(pixels, it, 132) }
        assertTrue(0 in bottom && 255 in bottom)
    }

    @Test
    fun `圆角点线在分页续片只绘制有效侧边`() {
        val side = CssBorderSide(4f, CssBorderStyle.Dotted, 0xFF000000u)
        val sides = CssBorders(side, side, side, side)
        val radius = CssClipPath(CssClipPathKind.Inset, insetRadiiX = List(4) { CssLength(8f) },
            insetRadiiY = List(4) { CssLength(8f) })
        val rounded = ReaderBackgroundBox(sides, CssInsets(), CssBackgroundClip.BorderBox, radius)
        val border = ReaderBorder(sides, Rect(4f, 5f, 54f, 41f), true, true, roundedBox = rounded)
        val full = raster { drawReaderBorder(border, BlendMode.SrcOver) }
        val continued = raster { drawReaderBorder(border.copy(starts = false, ends = false), BlendMode.SrcOver) }
        val top = (42..138).map { channel(full, it, 21) }
        assertTrue(0 in top && 255 in top)
        assertTrue((42..138).all { channel(continued, it, 21) == 255 && channel(continued, it, 117) == 255 })
        assertTrue((39..98).any { channel(continued, 18, it) == 0 })
    }

    @Test
    fun `单独短侧边保留居中圆点并裁切到盒范围`() {
        val side = CssBorderSide(4f, CssBorderStyle.Dotted, 0xFF000000u)
        val border = ReaderBorder(CssBorders(left = side), Rect(4f, 5f, 8f, 8f), true, true)
        val pixels = raster { drawReaderBorder(border, BlendMode.SrcOver) }
        assertEquals(0, channel(pixels, 18, 19))
        assertEquals(255, channel(pixels, 18, 14))
        assertEquals(255, channel(pixels, 18, 24))
    }

    private fun channel(pixels: ByteArray, x: Int, y: Int, width: Int = 192): Int =
        pixels[(y * width + x) * 4].toInt() and 255

    private fun raster(width: Int = 192, height: Int = 150, density: Float = 1f, draw: DrawScope.() -> Unit): ByteArray =
        Surface.makeRasterN32Premul(width, height).use { surface ->
            CanvasDrawScope().draw(Density(density), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(width.toFloat(), height.toFloat())) {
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
