package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.paintDisplayBoxPage
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ReadingGeometryRoundTripTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 字号和视口往返保持原文行界定位与像素() {
        val text = "春水渐涨，桥下的小船在两岸灯火之间缓缓穿行。"
        val html = "<div class='panel'><p>前段</p><p class='local'>$text</p><p>后段</p></div>"
        val css = """
            html,body,p { margin:0; padding:0; border:0 }
            .panel { width:280px }
            .local { font-size:18.4px; width:10em; margin:1em auto; text-indent:2em }
        """
        withEpubBook(progressBookEntries(listOf(html), css)) { book ->
            val chapter = book.loadChapter(0)
            val index = ChapterCfiIndex(chapter)
            fun pages(size: Float?, width: Int): List<ReaderPage> {
                val reader = size?.let { CssReaderStyle(fontSize = it) }
                val styled = prepareChapterStyles(chapter, 16f, null, reader, loadResource = book::readResource)
                return paginateChapter(chapter, styled.root, width, 128, measurer, trimTextEdges = false).also {
                    assertEquals("前段" + text + "后段", it.joinToString("") { page -> page.sourceText })
                }
            }
            val author = pages(null, 360)
            val reading = pages(18f, 360)
            val local = reading.flatMap { it.lines }.filter { it.firstOffset in 2 until text.length + 2 }
            assertTrue(local.size > 1)
            assertEquals(50f, local[1].layoutOrigin.x, .01f)
            assertEquals(86f, local.first().rect.left, .01f)
            assertEquals(180, local.first().textLayout.layoutInput.constraints.maxWidth)
            val page = reading.first { local.first() in it.lines }
            val bounds = page.boundsForRange(2, 3).single()
            assertEquals(86f, bounds.left, 1f)
            val hit = assertNotNull(page.hitTest(bounds.center, index))
            assertEquals(hit.point, index.resolve(assertNotNull(hit.cfi)))
            pages(24f, 300)
            assertSamePages(reading, pages(18f, 360))
            assertSamePages(author, pages(null, 360))
        }
    }

    @Test
    fun 真实小数宽度仍向下取整() {
        val css = "p { width:206.99px }"
        withEpubBook(progressBookEntries(listOf("<p>宽度</p>"), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, loadResource = book::readResource)
            val page = paginateChapter(chapter, styled.root, 360, 240, measurer).single()
            assertEquals(206, page.lines.single().textLayout.layoutInput.constraints.maxWidth)
        }
    }

    private fun assertSamePages(expected: List<ReaderPage>, actual: List<ReaderPage>) {
        assertEquals(expected.size, actual.size)
        for ((a, b) in expected.zip(actual)) {
            assertEquals(a.sourceText, b.sourceText)
            assertEquals(a.lines.map { it.firstCfi to it.rect }, b.lines.map { it.firstCfi to it.rect })
            assertContentEquals(pixels(a), pixels(b))
        }
    }

    @Test
    fun 平移后的独立续行只绘制一次() {
        val html = "<div>标准名后声明 8px</div>"
        val css = "body {margin:0} div {width:120px;font-size:17px;line-height:1.5;padding:6px;"
        fun render(move: String): ReaderPage {
            lateinit var page: ReaderPage
            withEpubBook(progressBookEntries(listOf(html), css + move + "}")) { book ->
                val chapter = book.loadChapter(0)
                val style = prepareChapterStyles(chapter, 16f, null, CssReaderStyle(fontSize = 18f),
                    loadResource = book::readResource)
                page = paginateChapter(chapter, style.root, 358, 180, measurer, trimTextEdges = false).single()
            }
            return page
        }
        val shifted = render("transform:translateX(9px)")
        val reference = render("margin-left:9px")
        assertEquals(2, shifted.lines.size)
        assertEquals("8px", shifted.textSlices.single { it.sourceLayout != null }.layout.layoutInput.text.text)
        assertEquals(shifted.sourceText, reference.sourceText)
        assertContentEquals(pixels(reference), pixels(shifted))
    }

    private fun pixels(page: ReaderPage): IntArray = paintDisplayBoxPage(page).let {
        it.getRGB(0, 0, it.width, it.height, null, 0, it.width)
    }
}
