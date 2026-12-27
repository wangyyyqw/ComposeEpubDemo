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
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.hitTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface

/** #68 同址交叠链接：像素由 z-index 决定，命中由可点的最上层链接决定。 */
class ZIndexLinkHitTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 正反层级和pointerEventsNone同时核对重叠像素与链接命中() {
        val cases = listOf(
            Case(2, 1, null, "#a", Color.Red),
            Case(1, 2, null, "#b", Color.Blue),
            Case(2, 1, "a", "#b", Color.Red),
            Case(1, 2, "b", "#a", Color.Blue),
        )
        for (case in cases) verify(case)
    }

    private fun verify(case: Case) {
        val chapter = chapter(case)
        val styled = styleChapter(chapter)
        val page = paginateChapter(chapter, styled, 260, 200, measurer, trimTextEdges = false).single()
        val pixels = paint(page)
        val cfi = ChapterCfiIndex(chapter)
        val coordinates = ChapterTextCoordinates(chapter, styled)
        val links = chapter.links.associateBy { it.href }
        val a = assertNotNull(links["#a"])
        val b = assertNotNull(links["#b"])
        val pixel = pixels.color(30, 120)
        assertEquals(case.topColor.toArgb(), pixel, "重叠背景应由最上层 z-index 决定")

        val aRun = firstGlyph(page, a.sourcePath)
        val bRun = firstGlyph(page, b.sourcePath)
        assertEquals(aRun, bRun, "两个链接字形应实际重叠")
        var inkPixels = 0
        for (y in aRun.top.toInt()..<aRun.bottom.toInt()) {
            for (x in aRun.left.toInt()..<aRun.right.toInt()) {
                if (!pixels.color(x, y).isWhiteInk()) continue
                val hit = assertNotNull(page.hitTest(Offset(x + .5f, y + .5f), cfi), "前景链接墨迹应可命中")
                assertEquals(case.hitHref, coordinates.nearestLink(hit.point.sourcePath)?.href)
                inkPixels++
            }
        }
        assertTrue(inkPixels > 0, "重叠处应有可采样的链接前景像素")
        assertEquals(case.hitHref, coordinates.nearestLink(assertNotNull(page.hitTest(aRun.center, cfi)).point.sourcePath)?.href)
    }

    private fun chapter(case: Case): EpubChapter {
        val pointerA = if (case.pointerNone == "a") "pointer-events:none;" else ""
        val pointerB = if (case.pointerNone == "b") "pointer-events:none;" else ""
        val css = """
            html,body { margin:0; padding:0; }
            a { position:absolute; display:block; left:20px; top:20px; width:160px; height:120px;
                box-sizing:border-box; padding-top:45px; text-align:center; color:white; font:20px/30px monospace; }
            .a { z-index:${case.zA}; background:red; $pointerA }
            .b { z-index:${case.zB}; background:blue; $pointerB }
        """.trimIndent()
        val body = listOf("a" to "#a", "b" to "#b").map { (className, href) ->
            EpubElement("a", mapOf("class" to className, "href" to href), listOf(EpubText("LINK")))
        }
        return EpubChapter(0, "OPS/z-hit.xhtml", EpubElement("html", emptyMap(), listOf(
            EpubElement("body", emptyMap(), body))), listOf(EpubStyleSheet("OPS/z-hit.css", css)))
    }

    private fun firstGlyph(page: ReaderPage, linkPath: List<Int>): androidx.compose.ui.geometry.Rect {
        for (line in page.lines) for (run in line.sourceRuns) if (run.domPath.take(linkPath.size) == linkPath) {
            val rect = line.textLayout.getBoundingBox(run.layoutStart).translate(line.layoutOrigin).intersect(line.rect)
            if (!rect.isEmpty) return rect
        }
        error("链接来源没有文字行：$linkPath")
    }

    private data class Case(val zA: Int, val zB: Int, val pointerNone: String?, val hitHref: String, val topColor: Color)
    private data class Raster(val width: Int, val colors: IntArray) {
        fun color(x: Int, y: Int): Int = colors[y * width + x]
    }

    private fun paint(page: ReaderPage): Raster = Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
        CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
            Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
            drawRect(Color.White)
            drawReaderPage(page)
        }
        Bitmap().use { bitmap ->
            check(bitmap.allocPixels(surface.imageInfo))
            surface.makeImageSnapshot().use { check(it.readPixels(bitmap)) }
            Raster(page.viewportWidth, IntArray(page.viewportWidth * page.viewportHeight) { index ->
                bitmap.getColor(index % page.viewportWidth, index / page.viewportWidth)
            })
        }
    }

    private fun Int.isWhiteInk(): Boolean {
        val color = Color(this)
        return color.red > .95f && color.green > .95f && color.blue > .95f
    }
}
