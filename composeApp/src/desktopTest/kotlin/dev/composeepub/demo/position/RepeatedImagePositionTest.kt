package dev.composeepub.demo.position

import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderSourceMarkerKind
import dev.composeepub.demo.layout.paginateChapter
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Image

class RepeatedImagePositionTest {
    @Test
    fun `真实重复行内图进入可见页首且各页命中选区和图片CFI仍可达`() {
        val image = "<img id='picture' src='picture.png' width='14' height='10'/>"
        for (header in listOf(image + "H😀", "H😀$image")) {
            val rows = (0..7).joinToString("") { "<tr><td>row${it}😀</td></tr>" }
            fixture("<table><thead><tr><th>$header</th></tr></thead><tbody>$rows</tbody></table>", 80) { chapter, pages ->
                assertTrue(pages.size >= 3)
                val index = ChapterPageIndex(chapter, pages)
                val cfi = ChapterCfiIndex(chapter)
                val path = chapter.resolveFragment("picture")
                val value = assertNotNull(cfi.pointAt(path))
                val visible = pages.first().textSlices.flatMap { it.tableSources }.first().firstCfi
                for ((ordinal, page) in pages.withIndex()) {
                    val placed = page.images.single { it.domPath == path }
                    assertNotNull(placed.bitmap)
                    assertEquals(value, placed.cfi)
                    assertEquals(value, index.hitTest(ordinal, placed.contentRect.center)?.cfi)
                    val marker = page.positionLines().flatMap { it.sourceMarkers }
                        .single { it.kind == ReaderSourceMarkerKind.Image && it.domPath == path }
                    assertEquals(listOf(placed.contentRect), page.boundsForRange(marker.firstOffset, marker.endOffset))
                    assertEquals(visible, index.cfiForPage(ordinal), "第 $ordinal 页保存真实表头锚点")
                    assertEquals(0, index.pageForCfi(assertNotNull(index.cfiForPage(ordinal))))
                    assertTrue(index.containsCfi(ordinal, value))
                    if (ordinal > 0) assertTrue(page.firstCfi != visible, "正文页首仍是首次消费的来源")
                }
                assertEquals(0, index.pageForCfi(value))
                assertEquals(0, index.exactPageForCfi(value))
                val retained = ChapterPageIndex(chapter, pages.drop(1))
                assertEquals(0, retained.pageForCfi(value))
                assertEquals(visible, retained.cfiForPage(0))
                assertEquals(1, pages.sumOf { page -> page.sourceText.count { it == '\uFFFC' } })
            }
        }
    }

    @Test
    fun `普通行内首图和文字后图继续按首次消费来源生成页首和原文范围`() = fixture(
        "<p><img id='first' src='picture.png' width='14' height='10'/>A😀" +
            "<img id='second' src='picture.png' width='14' height='10'/>B</p>", 100,
    ) { chapter, pages ->
        val page = pages.single()
        val index = ChapterPageIndex(chapter, pages)
        val first = page.images.first()
        assertEquals("\uFFFCA😀\uFFFCB", page.sourceText)
        assertEquals(first.cfi, page.firstCfi)
        assertEquals(first.cfi, index.cfiForPage(0))
        for (image in page.images) {
            assertEquals(0, index.pageForCfi(assertNotNull(image.cfi)))
            assertEquals(image.cfi, index.hitTest(0, image.contentRect.center)?.cfi)
            val marker = page.lines.flatMap { it.sourceMarkers }.single { it.domPath == image.domPath }
            assertEquals(listOf(image.contentRect), page.boundsForRange(marker.firstOffset, marker.endOffset))
        }
    }

    @Test
    fun `零字符块图页没有行内marker仍保留原独立页首和元素CFI归属`() = fixture(
        "<img id='first' src='picture.png' style='display:block;width:14px;height:60px'/>" +
            "<img id='second' src='picture.png' style='display:block;width:14px;height:60px'/>", 60,
    ) { chapter, pages ->
        assertEquals(2, pages.size)
        val index = ChapterPageIndex(chapter, pages)
        for ((ordinal, page) in pages.withIndex()) {
            val image = page.images.single()
            assertTrue(page.lines.isEmpty() && page.tableLines.isEmpty())
            assertEquals("", page.sourceText)
            assertEquals(0 to 0, page.firstOffset to page.endOffset)
            assertEquals(image.cfi, page.firstCfi)
            assertEquals(image.cfi, index.cfiForPage(ordinal))
            assertEquals(ordinal, index.pageForCfi(assertNotNull(image.cfi)))
            assertEquals(ordinal, index.exactPageForCfi(image.cfi))
            assertEquals(image.cfi, index.hitTest(ordinal, image.contentRect.center)?.cfi)
        }
    }

    private fun fixture(body: String, height: Int, test: (EpubChapter, List<ReaderPage>) -> Unit) {
        val css = "html,body,p,table,th,td {margin:0;padding:0} " +
            "body {font-family:monospace;font-size:16px;line-height:24px} table {border-spacing:0}"
        val entries = progressBookEntries(listOf(body), css).toMutableMap()
        entries["OPS/picture.png"] = png()
        entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString().replace("</manifest>",
            "<item id='picture' href='picture.png' media-type='image/png'/></manifest>").encodeToByteArray()
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val bitmap = Image.makeFromEncoded(assertNotNull(book.readResource("OPS/picture.png"))).toComposeImageBitmap()
            val pages = paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), 180, height,
                TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr), trimTextEdges = false,
                imageFor = { path -> assertEquals("OPS/picture.png", path); bitmap })
            test(chapter, pages)
        }
    }

    private fun png(): ByteArray = ByteArrayOutputStream().also { output ->
        val image = BufferedImage(14, 10, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until image.height) for (x in 0 until image.width) image.setRGB(x, y, 0xff386641.toInt())
        check(ImageIO.write(image, "png", output))
    }.toByteArray()
}
