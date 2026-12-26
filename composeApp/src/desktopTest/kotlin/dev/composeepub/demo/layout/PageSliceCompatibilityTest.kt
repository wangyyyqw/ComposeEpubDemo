package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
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
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface

class PageSliceCompatibilityTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 变换后的单切片只画本页原文且续页链接可命中() {
        val chapter = chapter("font:20px/24px monospace;transform:translateY(-10px)")
        val styled = styleChapter(chapter)
        val pages = paginateChapter(chapter, styled, 140, 30, measurer, trimTextEdges = false)
        assertEquals(2, pages.size)
        val (first, second) = pages
        val firstSlice = first.textSlices.single()
        val secondSlice = second.textSlices.single()
        assertSame(firstSlice.layout, secondSlice.layout)
        assertEquals(2, firstSlice.layout.lineCount)
        val step = first.paintPlan.stepsFor(firstSlice.paintGroupId).filterIsInstance<ReaderPaintStep.Text>().single()
        assertEquals(ReaderPaintStep.TextClip.Band, step.clip)
        val link = second.lines.single().sourceRuns.first()
        val bounds = second.boundsForRange(link.firstOffset, link.firstOffset + 1).single()
        val cfi = ChapterCfiIndex(chapter)
        val hit = assertNotNull(second.hitTest(bounds.center, cfi))
        assertEquals(link.domPath, hit.point.sourcePath)
        assertEquals(hit.point, cfi.resolve(assertNotNull(hit.cfi)))
        assertEquals("#target", ChapterTextCoordinates(chapter, styled).nearestLink(hit.point.sourcePath)?.href)
        assertEquals(null, first.hitTest(bounds.center + Offset(30f, 10f), cfi))
        assertEquals(null, second.hitTest(Offset(bounds.center.x, -1f), cfi))
        for (paper in listOf(Color.White, Color.Black)) {
            val foreground = if (paper == Color.White) Color.Black else Color.White
            pixels(first, ReaderPaintPalette(paper, foreground)) { bitmap ->
                for (y in 0 until first.viewportHeight) {
                    for (x in 36..68) assertEquals(paper, Color(bitmap.getColor(x, y)))
                }
            }
        }
        val scroll = ScrollChapterLayout.fromPages(0, pages).segments.last().content
        val scrollBounds = scroll.boundsForRange(link.firstOffset, link.firstOffset + 1).single()
        assertEquals(hit.point, scroll.hitTest(scrollBounds.center, cfi)?.point)
    }

    @Test
    fun 低行高下链接底色和底边位于前行文字与本行文字之间() {
        val chapter = chapter("font:26px/18px monospace")
        val page = paginateChapter(chapter, styleChapter(chapter), 140, 100, measurer, trimTextEdges = false).single()
        val (first, second) = page.lines
        val steps = page.paintPlan.stepsFor(null)
        val previousInk = steps.indexOfFirst { it is ReaderPaintStep.Text && it.order == first.paintOrder }
        val background = steps.indexOfFirst { it is ReaderPaintStep.Background && it.item.inlineOrder == second.paintOrder }
        val border = steps.indexOfFirst { it is ReaderPaintStep.Border && it.item.inlineOrder == second.paintOrder }
        val linkInk = steps.indexOfFirst { it is ReaderPaintStep.Text && it.order == second.paintOrder }
        assertTrue(previousInk in 0 until background && background < border && border < linkInk)
        val palette = ReaderPaintPalette(Color.White, Color.Black)
        val paint = prepareReaderPagePaint(page, palette)
        assertTrue(paint.underlines.values.any { it.isNotEmpty() })
    }

    private fun chapter(paragraphStyle: String): EpubChapter {
        val link = EpubElement("a", mapOf("href" to "#target"), listOf(EpubText("MMMMMM")))
        val paragraph = EpubElement("p", mapOf("id" to "target"), listOf(
            EpubText("gg"), EpubElement("br", emptyMap(), emptyList()), link, EpubText(" Z"),
        ))
        val body = EpubElement("body", emptyMap(), listOf(paragraph))
        val css = "html,body,p{margin:0;padding:0}p{$paragraphStyle}" +
            "a{background:#ffffa0;color:red;border-bottom:1px solid blue;text-decoration:underline}"
        return EpubChapter(0, "OPS/sample.xhtml", EpubElement("html", emptyMap(), listOf(body)),
            listOf(EpubStyleSheet("OPS/sample.css", css)))
    }

    private fun pixels(page: ReaderPage, palette: ReaderPaintPalette, verify: (Bitmap) -> Unit) {
        Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
            val paint = prepareReaderPagePaint(page, palette)
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
                drawRect(palette.background)
                drawReaderPage(page, paint)
            }
            Bitmap().use { bitmap ->
                check(bitmap.allocPixels(surface.imageInfo))
                surface.makeImageSnapshot().use { check(it.readPixels(bitmap)) }
                verify(bitmap)
            }
        }
    }
}
