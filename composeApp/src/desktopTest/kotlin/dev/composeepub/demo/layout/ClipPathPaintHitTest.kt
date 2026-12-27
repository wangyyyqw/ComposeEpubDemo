package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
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
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.hitTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface

/** Spectacular #96 四种基本形状的链接墨迹、裁剪像素和页面命中对照。 */
class ClipPathPaintHitTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val shapes = listOf("inset", "circle", "ellipse", "polygon")

    @Test
    fun 四种clipPath形状的链接绘制区域与命中保持一致() {
        val chapter = chapter(shapes.map { shape -> EpubElement("div", mapOf("class" to shape), listOf(
            EpubElement("a", mapOf("href" to "#$shape"), listOf(EpubText("MMMMMMMMMMMMMMMMMMMM"))),
        )) })
        val styled = styleChapter(chapter)
        val page = paginateChapter(chapter, styled, 240, 600, measurer, trimTextEdges = false).single()
        val cfi = ChapterCfiIndex(chapter)
        val coordinates = ChapterTextCoordinates(chapter, styled)
        val groups = page.paintGroups.filter { it.clipPath != null }.sortedBy { it.borderBox.top }
        assertEquals(shapes.size, groups.size)
        val plain = chapter.copy(styleSheets = chapter.styleSheets +
            EpubStyleSheet("OPS/control.css", "div { clip-path:none!important }"))
        val control = paginateChapter(plain, styleChapter(plain), 240, 600, measurer, trimTextEdges = false).single()
        withPixels(page) { pixels ->
            for ((index, shape) in shapes.withIndex()) {
                val box = groups[index].borderBox
                val y = box.center.y.toInt()
                val x = (box.left + when (shape) {
                    "inset" -> 14
                    "ellipse" -> 22
                    else -> 168
                }).toInt()
                val outside = Offset(x + .5f, y + .5f)
                val original = assertNotNull(control.hitTest(outside, cfi), shape)
                assertEquals("#$shape", coordinates.nearestLink(original.point.sourcePath)?.href)
                assertEquals(Color.White.toArgb(), pixels.getColor(x, y), shape)
                assertEquals(null, page.hitTest(outside, cfi), shape)
                val ink = assertNotNull(findInk(pixels, box.center), shape)
                val hit = assertNotNull(page.hitTest(ink, cfi), shape)
                assertEquals("#$shape", coordinates.nearestLink(hit.point.sourcePath)?.href)
            }
        }
    }

    private fun findInk(pixels: Bitmap, center: Offset): Offset? {
        for (y in center.y.toInt() - 7..center.y.toInt() + 7) {
            for (x in center.x.toInt() - 20..center.x.toInt() + 20) {
                val color = Color(pixels.getColor(x, y))
                if (maxOf(color.red, color.green, color.blue) < .12f) return Offset(x + .5f, y + .5f)
            }
        }
        return null
    }

    private fun chapter(body: List<EpubNode>): EpubChapter {
        val css = """
            body { margin:0; padding:0; font-family:"builtin_song"; font-size:16px; line-height:1.4; }
            div { position:relative; width:180px; height:90px; margin:16px 0 14px 16px; padding:10px;
                box-sizing:border-box; color:transparent; background:#d94a3d; }
            .inset { clip-path:inset(12px 18px round 18px); }
            .circle { clip-path:circle(45% at 40% 55%); background:#2f7f78; }
            .ellipse { clip-path:ellipse(38% 32% at 60% 50%) padding-box; background:#d7a83f; }
            .polygon { clip-path:polygon(0 0, 100% 0, 72% 100%, 18% 82%); background:#4569a8; }
            a { display:block; margin:24px 0 0; white-space:nowrap; color:#000; text-decoration:none; }
        """.trimIndent()
        return EpubChapter(0, "OPS/clip-hit.xhtml", EpubElement("html", emptyMap(), listOf(
            EpubElement("body", emptyMap(), body))), listOf(EpubStyleSheet("OPS/clip-hit.css", css)))
    }

    private fun withPixels(page: ReaderPage, verify: (Bitmap) -> Unit) =
        Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
                drawRect(Color.White)
                drawReaderPage(page)
            }
            Bitmap().use { bitmap ->
                check(bitmap.allocPixels(surface.imageInfo))
                surface.makeImageSnapshot().use { check(it.readPixels(bitmap)) }
                verify(bitmap)
            }
        }
}
