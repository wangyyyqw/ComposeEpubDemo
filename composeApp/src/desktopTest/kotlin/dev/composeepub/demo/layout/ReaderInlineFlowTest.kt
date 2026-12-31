package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReaderInlineFlowTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    private fun page(body: String, css: String, gap: Float = 10f): ReaderPage {
        val reset = "html,body,div {margin:0;padding:0} body {line-height:1.3} "
        lateinit var result: ReaderPage
        withEpubBook(progressBookEntries(listOf(body), reset + css)) { book ->
            val chapter = book.loadChapter(0)
            val root = styleChapter(chapter, CssReaderStyle(fontSize = 20f, paragraphSpacing = gap), baseFontSize = 16f)
            result = paginateChapter(chapter, root, 364, 713, measurer, trimTextEdges = false) { ImageBitmap(80, 45) }.single()
        }
        return result
    }

    @Test
    fun 行内文字宽度随字号变化且相邻色块间只折叠一次空格() {
        val css = "div {font-size:105%;width:10em;margin:auto;text-align:center;border-bottom:1px solid #000;background:#eee}" +
            "b {padding:3px 3px 1px;background:#f47920}"
        fun title(separator: String) = page("<div>" + "春夏秋冬风雨".map { "<b>$it</b>" }.joinToString(separator) + "</div>", css)
        val one = title(" ")
        assertEquals(210f, one.backgrounds.maxOf { it.rect.width }, .1f)
        assertEquals("春 夏 秋 冬 风 雨", one.sourceText)
        val line = one.lines.single()
        assertEquals(line.rect, title(" \n  ").lines.single().rect)
        val noGap = title("").lines.single().rect.width
        val space = line.textLayout.getBoundingBox(1).width
        assertTrue(space > 0f)
        assertEquals(noGap + 5 * space, line.rect.width, .1f)
        assertEquals(line.rect.width, title("   ").lines.single().rect.width, .1f)
    }

    @Test
    fun 居中的行内色块保留不换行空格的宽度() {
        val css = "div {text-align:center} b {padding:0 3px;background:#f47920}"
        val label = "<b>春</b>"
        val plain = page("<div>$label</div>", css).lines.single()
        val spaced = page("<div>\u00a0$label</div>", css).lines.single()
        assertTrue(spaced.rect.width > plain.rect.width)
        assertEquals(182f, spaced.rect.center.x, .1f)
        val trailing = page("<div>$label\u00a0</div>", css).lines.single()
        assertEquals(spaced.rect.width, trailing.rect.width, .1f)
    }

    @Test
    fun 纯图片行使用折叠段距且局部外边距优先() {
        val img = "<img src='art.png'/>"
        val row = "<div class='row'>$img $img</div>"
        val css = "img {width:40%;margin:3px} div {text-align:center}"
        fun distance(gap: Float, extra: String = ""): Float {
            val images = page(row + row, css + extra, gap).images
            assertEquals(4, images.size)
            assertEquals(145.6f, images.first().contentRect.width, .1f)
            assertEquals(81.9f, images.first().contentRect.height, .1f)
            return images[2].contentRect.top - images[0].contentRect.top
        }
        val base = distance(0f)
        assertEquals(base + 10f, distance(10f), .1f)
        assertEquals(base, distance(10f, ".row {margin:0}"), .1f)
        assertEquals(base + 4f, distance(10f, ".row {margin:4px 0}"), .1f)
    }

    @Test
    fun 页首负外边距同时上移浮动与普通图且浮动结束后恢复整行居中() {
        val html = "<div class='side'><div><img src='a.png'/></div></div>" +
            "<div class='right'><img src='b.png'/></div><h2>标题</h2>"
        val css = "html,body,div{margin:0;padding:0}.side{float:left;width:50%;margin-bottom:10px}" +
            ".right{text-align:right;margin:-32px 0 0}h2{margin:-40px 0 0;text-align:center}"
        withEpubBook(progressBookEntries(listOf(html), css)) { book ->
            val chapter = book.loadChapter(0)
            val root = styleChapter(chapter, CssReaderStyle(fontSize = 20f, paragraphSpacing = 10f), 16f)
            val page = paginateChapterWithImageMetadata(chapter, root, 364, 713, measurer,
                checkCancellation = {}, paperBounds = Rect(-10f, -83f, 374f, 770f),
                imageFor = { ImageBitmap(80, if (it.endsWith("a.png")) 120 else 190) }).single()
            assertEquals(2, page.images.size)
            assertTrue(page.hasImageMarginOverflow)
            for (image in page.images) {
                assertEquals(-32f, image.contentRect.top, .1f)
                assertTrue(page.blockImageClips.getValue(image.paintOrder).clipEdges.top)
            }
            val title = page.lines.single().rect
            assertEquals(118f, title.top, .1f)
            assertEquals(182f, title.center.x, .1f)
        }
    }
}
