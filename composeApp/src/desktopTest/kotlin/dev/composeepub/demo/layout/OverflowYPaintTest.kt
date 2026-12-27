package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

class OverflowYPaintTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `hidden 裁掉固定高度之外文字而 visible 保留溢出墨迹`() {
        val hidden = page("hidden")
        val visible = page("visible")
        assertTrue(hidden.lines.size >= 4)
        assertTrue(visible.lines.size >= 4)
        val cutoff = hidden.lines.first().rect.bottom + 1f
        val nextParagraph = visible.lines.last().rect.top
        val hiddenInk = inkBetween(paint(hidden), cutoff, nextParagraph, hidden.viewportWidth)
        val visibleInk = inkBetween(paint(visible), cutoff, nextParagraph, visible.viewportWidth)
        assertTrue(hiddenInk == 0, "overflow-y:hidden 盒外仍有 $hiddenInk 个正文墨点")
        assertTrue(visibleInk > 0, "overflow-y:visible 应在盒外保留正文墨迹")
    }

    @Test
    fun 单轴裁剪保留另一轴的可见溢出() {
        val red = java.awt.Color.RED.rgb
        val white = java.awt.Color.WHITE.rgb
        for ((rule, right, below) in listOf(
            Triple("visible", red, red), Triple("visible clip", red, white),
            Triple("clip visible", white, red), Triple("clip", white, white),
            Triple("hidden visible", white, white), Triple("visible auto", white, white),
        )) {
            val image = paint(overflowPage(rule))
            assertEquals(red, image.getRGB(20, 10), rule)
            assertEquals(right, image.getRGB(72, 10), rule)
            assertEquals(below, image.getRGB(20, 36), rule)
        }
    }

    private fun page(overflow: String): ReaderPage {
        val text = "甲乙丙丁戊己庚辛壬癸甲乙丙丁戊己"
        val body = EpubElement("body", mapOf("style" to "margin:0"), listOf(
            EpubElement("div", emptyMap(), listOf(EpubText(text))),
            EpubElement("p", emptyMap(), listOf(EpubText("后续段落与盒外文字分开"))),
        ))
        val chapter = EpubChapter(0, "OPS/overflow.xhtml", EpubElement("html", emptyMap(), listOf(body)),
            listOf(EpubStyleSheet("OPS/style.css",
                "body{margin:0}div{width:48px;height:24px;line-height:24px;font-size:16px;" +
                    "margin-bottom:100px;overflow-y:$overflow}p{margin:0;font-size:16px;line-height:24px}")))
        return paginateChapter(chapter, styleChapter(chapter), 180, 240, measurer, trimTextEdges = false).single()
    }

    private fun overflowPage(overflow: String): ReaderPage {
        val body = EpubElement("body", mapOf("style" to "margin:0"), listOf(
            EpubElement("div", mapOf("class" to "outer"), listOf(
                EpubElement("div", mapOf("class" to "inner"), emptyList()),
            )),
        ))
        val chapter = EpubChapter(0, "OPS/overflow-x.xhtml", EpubElement("html", emptyMap(), listOf(body)),
            listOf(EpubStyleSheet("OPS/style.css",
                ".outer{width:48px;height:24px;overflow:$overflow}.inner{width:100px;height:48px;background:#ff0000}")))
        return paginateChapter(chapter, styleChapter(chapter), 180, 240, measurer, trimTextEdges = false).single()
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

    private fun inkBetween(image: BufferedImage, top: Float, bottom: Float, width: Int): Int {
        val from = (top * image.height / 240f).toInt().coerceIn(0, image.height)
        val to = (bottom * image.height / 240f).toInt().coerceIn(from, image.height)
        return (from until to).sumOf { y ->
            (0 until width * image.width / 180).count { x ->
                val color = image.getRGB(x, y)
                ((color ushr 16) and 255) < 96 && ((color ushr 8) and 255) < 96 && (color and 255) < 96
            }
        }
    }
}
