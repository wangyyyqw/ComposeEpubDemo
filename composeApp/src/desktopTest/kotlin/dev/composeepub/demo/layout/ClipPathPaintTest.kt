package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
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

class ClipPathPaintTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `inset 圆角按作者内缩和边框盒裁剪实绘背景`() {
        val image = paint(page(
            "div{width:180px;height:90px;margin:16px;padding:10px;box-sizing:border-box;" +
                "background:#d94a3d;clip-path:inset(12px 18px round 18px)}",
        ))
        assertColor(image, 16, 16, Color.White)
        assertColor(image, 40, 40, Color(0xd9, 0x4a, 0x3d))
        assertColor(image, 172, 40, Color(0xd9, 0x4a, 0x3d))
        assertColor(image, 80, 27, Color.White)
        assertColor(image, 80, 28, Color(0xd9, 0x4a, 0x3d))
        assertColor(image, 180, 40, Color.White)
    }

    @Test
    fun `polygon 百分比按边框盒各轴裁掉右下外侧`() {
        val image = paint(page(
            "div{width:180px;height:90px;margin:16px;background:#4569a8;" +
                "clip-path:polygon(0 0,100% 0,72% 100%,18% 82%)}",
        ))
        assertColor(image, 20, 20, Color(0x45, 0x69, 0xa8))
        assertColor(image, 190, 20, Color(0x45, 0x69, 0xa8))
        assertColor(image, 190, 100, Color.White)
        assertColor(image, 20, 100, Color.White)
    }

    @Test
    fun `circle 百分比半径和中心按边框盒计算`() {
        val image = paint(page(
            "div{width:180px;height:90px;margin:16px;background:#2f7f78;" +
                "clip-path:circle(45% at 40% 55%)}",
        ))
        assertColor(image, 88, 65, Color(0x2f, 0x7f, 0x78))
        assertColor(image, 16, 16, Color.White)
    }

    @Test
    fun `ellipse 指定半径中心与 padding-box 的外侧不绘制`() {
        val image = paint(page(
            "div{width:180px;height:90px;margin:16px;padding:10px;box-sizing:border-box;" +
                "background:#d7a83f;clip-path:ellipse(38% 32% at 60% 50%) padding-box}",
        ))
        assertColor(image, 124, 61, Color(0xd7, 0xa8, 0x3f))
        assertColor(image, 16, 61, Color.White)
    }

    @Test
    fun `祖先平移同时移动裁剪形状与绘制背景`() {
        val image = paint(page(
            "div{width:100px;height:60px;margin:16px;background:#4569a8;" +
                "clip-path:inset(0 20px 0 0);transform:translateX(30px)}",
        ))
        assertColor(image, 20, 35, Color.White)
        assertColor(image, 50, 35, Color(0x45, 0x69, 0xa8))
        assertColor(image, 135, 35, Color.White)
    }

    private fun page(css: String): ReaderPage {
        val path = "OPS/clip.xhtml"
        val chapter = EpubChapter(0, path,
            EpubElement("html", emptyMap(), listOf(EpubElement("body", mapOf("style" to "margin:0"),
                listOf(EpubElement("div", emptyMap(), emptyList()))))),
            listOf(EpubStyleSheet("OPS/style.css", "body{margin:0}$css")))
        return paginateChapter(chapter, styleChapter(chapter), 240, 180, measurer, trimTextEdges = false).single()
    }

    private fun paint(page: ReaderPage): BufferedImage =
        Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
                drawRect(Color.White)
                drawReaderPage(page)
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use {
                    ImageIO.read(ByteArrayInputStream(it.bytes))
                }
            }
        }

    private fun assertColor(image: BufferedImage, x: Int, y: Int, expected: Color) {
        assertEquals(expected.toArgb(), image.getRGB(x, y), "pixel($x,$y)")
    }
}
