package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class VerticalPagePaintTest {
    @Test
    fun `末片靠右平移后注音原点仍将红色像素绘入基文右侧字格`() {
        val body = "<p>甲乙丙丁戊己庚辛<ruby>山<rt>H</rt></ruby>水</p>"
        val css = "html,body,p {margin:0;padding:0} p {font-family:monospace;font-size:16px;line-height:24px;" +
            "writing-mode:vertical-rl;height:32px;margin-left:10px;margin-right:10px} rt {font-size:12px;color:red}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
            val pages = paginateChapter(chapter, styleChapter(chapter), 100, 100, measurer, trimTextEdges = false)
            assertEquals(2, pages.size)
            assertEquals("甲乙丙丁戊己庚辛山水", pages.joinToString("") { it.sourceText })
            val page = pages.last()
            val line = page.lines.single()
            assertEquals(Rect(66f, 0f, 90f, 32f), line.rect)
            val ruby = line.verticalRubies.single().glyphs.single()
            assertEquals(90f, ruby.rotationDegrees)
            assertEquals(90f, ruby.rect.center.x)
            assertEquals(8f, ruby.rect.center.y, .01f)
            assertEquals(ruby.layout.getLineRight(0) - ruby.layout.getLineLeft(0), ruby.rect.height, .01f)
            val pixels = raster(page, prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black)))
            val ink = pixels.indices.filter { pixels[it] == Color.Red.toArgb() }
            assertTrue(ink.isNotEmpty(), "注音必须产生真实红色字形像素")
            val bounds = Rect(ink.minOf { it % 100 }.toFloat(), ink.minOf { it / 100 }.toFloat(),
                ink.maxOf { it % 100 } + 1f, ink.maxOf { it / 100 } + 1f)
            assertTrue(bounds.left >= ruby.rect.left - .5f && bounds.right <= ruby.rect.right + .5f)
            assertTrue(bounds.top >= ruby.rect.top - .5f && bounds.bottom <= ruby.rect.bottom + .5f)
        }
    }

    @Test
    fun `主题真实重测正立侧躺合并数字及竖排注音且不回写页几何来源`() {
        val body = "<p>甲AB<span style='text-combine-upright:digits'>1234</span>" +
            "<ruby>山<rt>note</rt></ruby><span style='color:red'>R</span><span style='color:transparent'>T</span></p>"
        val css = "html,body,p {margin:0;padding:0} p {font-size:20px;line-height:30px;writing-mode:vertical-rl} rt {font-size:10px}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
            val page = paginateChapter(chapter, styleChapter(chapter), 180, 240, measurer, trimTextEdges = false).single()
            val glyphs = page.lines.flatMap { it.verticalGlyphs }
            val rubyGlyphs = page.lines.flatMap { it.verticalRubies }.flatMap { it.glyphs }
            assertTrue(glyphs.any { it.rotationDegrees == 90f })
            assertTrue(glyphs.any { it.layout.layoutInput.text.text == "1234" })
            assertTrue(rubyGlyphs.isNotEmpty())
            val geometry = page.lines.map { Triple(it.rect, it.verticalGlyphs, it.verticalRubies) }
            val bounds = page.sourceText.indices.map { page.boundsForRange(it, it + 1) }
            val night = ReaderPaintPalette(Color.Black, Color(0xFFBABDB7))
            val paint = prepareReaderPagePaint(page, night)
            for (glyph in glyphs + rubyGlyphs) {
                val original = glyph.layout
                val painted = paint.layoutFor(original)
                assertGeometry(original, painted)
                when (original.layoutInput.text.text) {
                    "R", "T" -> assertSame(original, painted)
                    else -> assertNotSame(original.multiParagraph, painted.multiParagraph)
                }
            }
            assertEquals(geometry, page.lines.map { Triple(it.rect, it.verticalGlyphs, it.verticalRubies) })
            assertEquals(bounds, page.sourceText.indices.map { page.boundsForRange(it, it + 1) })
            val index = ChapterCfiIndex(chapter)
            for (offset in page.sourceText.indices) {
                val rect = page.boundsForRange(offset, offset + 1).single()
                val hit = assertNotNull(page.hitTest(rect.center, index))
                assertEquals(offset, hit.offset)
                assertEquals(hit.point, index.resolve(assertNotNull(hit.cfi)))
            }
            val pixels = raster(page, paint)
            assertTrue(pixels.any { it == Color(0xFFE6E6E6).toArgb() })
            assertTrue(pixels.any { it == Color.Red.toArgb() })
        }
    }

    private fun assertGeometry(before: TextLayoutResult, after: TextLayoutResult) {
        assertEquals(before.layoutInput.text.text, after.layoutInput.text.text)
        assertEquals(before.layoutInput.style, after.layoutInput.style)
        assertEquals(before.layoutInput.constraints, after.layoutInput.constraints)
        assertSame(before.layoutInput.fontFamilyResolver, after.layoutInput.fontFamilyResolver)
        assertEquals(before.size, after.size)
        assertEquals(before.lineCount, after.lineCount)
        for (index in 0 until before.lineCount) {
            assertEquals(before.getLineStart(index), after.getLineStart(index))
            assertEquals(before.getLineEnd(index), after.getLineEnd(index))
            assertEquals(before.getLineBaseline(index), after.getLineBaseline(index))
        }
        for (offset in before.layoutInput.text.indices) assertEquals(before.getBoundingBox(offset), after.getBoundingBox(offset))
    }

    private fun raster(page: ReaderPage, paint: ReaderPagePaint): IntArray =
        Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
                drawRect(paint.palette.background)
                drawReaderPage(page, paint)
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { data ->
                    val bitmap = ImageIO.read(ByteArrayInputStream(data.bytes))
                    bitmap.getRGB(0, 0, bitmap.width, bitmap.height, null, 0, bitmap.width)
                }
            }
        }
}
