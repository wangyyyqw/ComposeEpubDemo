package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.decodeDisplayBoxOriginal
import dev.composeepub.demo.ui.displayBoxPng
import dev.composeepub.demo.ui.paintDisplayBoxPage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class InlineImageMarginPaginationTest {
    @Test
    fun `上标脚注图片的链接下划线不穿过图标外边距且仍能命中`() {
        fun pixels(decoration: String): IntArray {
            val body = "<p>注<sup><a href='#note' style='color:red;text-decoration:$decoration'>" +
                "<img src='picture.png'/></a></sup></p>"
            var result: IntArray? = null
            render(body, 18f, "margin:0 6px") { chapter, _, pages ->
                val page = pages.single()
                val image = page.images.single()
                val index = ChapterCfiIndex(chapter)
                assertEquals(assertNotNull(image.cfi), page.hitTest(image.contentRect.center, index)?.cfi)
                val raster = paintDisplayBoxPage(page)
                result = raster.getRGB(0, 0, raster.width, raster.height, null, 0, raster.width)
            }
            return assertNotNull(result)
        }
        assertTrue(pixels("none").contentEquals(pixels("underline")))
    }

    @Test
    fun `图片注释按物理像素四点覆盖并保留左右两种源色`() {
        render("<p><a href='#note'><img src='picture.png'/></a>乙</p>", 18f, "margin:0 3.6px") { _, _, pages ->
            val page = pages.single()
            val rect = page.images.single().contentRect
            assertEquals(3.6f, rect.left, .001f)
            val y = rect.center.y.toInt()
            val pixels = paintDisplayBoxPage(page)
            // 阅读字号 18 下覆盖 3.6 至 21.6，采样点落在两侧边缘。
            assertEquals(156, pixels.getRGB(3, y) shr 16 and 255)
            assertEquals(185, pixels.getRGB(21, y) shr 16 and 255)
            assertEquals(0xff386641.toInt(), pixels.getRGB(4, y))
            assertEquals(0xff7353a5.toInt(), pixels.getRGB(20, y))
        }
    }

    @Test
    fun `真实图片与普通后缀的相对边距跟随各自字号`() {
        val body = "<p>甲<img src='picture.png'/><sup><img src='picture.png'/></sup><span>后</span></p>"
        for (target in listOf(16f, 18f, 22f)) render(body, target) { _, root, _ ->
            val images = nodes(root).filter { it.tag == "img" }
            assertEquals(.2f * target, images[0].style.margin.left.resolve(200f))
            assertEquals(.2f * .83f * target, images[1].style.margin.left.resolve(200f), .00001f)
            assertEquals(.2f * target, nodes(root).single { it.tag == "span" }.style.margin.left.resolve(200f))
        }
    }

    @Test
    fun `首尾及行中图片占位含两侧边距且内容原尺寸绘制命中共享几何`() {
        for (body in listOf("<p>甲<img src='picture.png'/>乙</p>", "<p><img src='picture.png'/>乙</p>",
            "<p>甲<img src='picture.png'/></p>")) {
            var plainWidth = 0f
            var plainImageLeft = 0f
            render(body, 18f, "margin:0") { _, _, pages ->
                plainWidth = pages.single().lines.single().rect.width
                plainImageLeft = pages.single().images.single().contentRect.left
            }
            render(body, 18f) { chapter, root, pages ->
                val page = pages.single()
                val image = page.images.single()
                assertEquals(plainWidth + 7.2f, page.lines.single().rect.width, .0001f)
                assertEquals(plainImageLeft + 3.6f, image.contentRect.left, .0001f)
                assertEquals(18f, image.contentRect.width, .0001f)
                assertEquals(18f, image.contentRect.height, .0001f)
                val index = ChapterCfiIndex(chapter)
                assertEquals(DocumentPoint(assertNotNull(image.domPath), null), index.resolve(assertNotNull(image.cfi)))
                assertEquals(image.cfi, page.hitTest(image.contentRect.center, index)?.cfi)
                assertEquals(ChapterTextCoordinates(chapter, root).text, pages.joinToString("") { it.sourceText })
                val pixels = paintDisplayBoxPage(page)
                assertEquals(0xff386641.toInt(), pixels.getRGB((image.contentRect.left + 4f).toInt(), image.contentRect.center.y.toInt()))
            }
        }
    }

    @Test
    fun `边距参与换行且不同阅读字号下原文图片叶CFI不漂移`() {
        val body = "<p>甲<img src='picture.png'/>乙<img src='picture.png'/>丙</p>"
        var source: String? = null
        var anchors: List<String?>? = null
        for (target in listOf(16f, 18f, 22f)) render(body, target, width = 50) { _, _, pages ->
            val images = pages.flatMap { it.images }
            val lines = pages.flatMap { it.lines }
            val placeholders = lines.flatMap { it.textLayout.layoutInput.placeholders }.distinctBy { it.start }
            assertTrue(placeholders.all { kotlin.math.abs(it.item.width.value - (18f + .4f * target)) < .0001f })
            val text = pages.joinToString("") { it.sourceText }
            if (source == null) { source = text; anchors = images.map { it.cfi } }
            assertEquals(source, text)
            assertEquals(anchors, images.map { it.cfi })
            assertEquals(2, images.size)
            assertTrue(lines.size > 1)
        }
    }

    @Test
    fun `百分比负边距按真实包含宽解算而上下边距参与行盒`() {
        render("<p>甲<img src='picture.png'/>乙</p>", 18f,
            "margin:5px 10% 7px -2px;vertical-align:baseline") { _, _, pages ->
            val page = pages.single()
            val image = page.images.single()
            val placeholder = page.lines.single().textLayout.layoutInput.placeholders.single().item
            assertEquals(36f, placeholder.width.value)
            assertEquals(30f, placeholder.height.value)
            assertEquals(page.lines.single().baseline - 18f - 7f, image.contentRect.top, .0001f)
            assertEquals(Size(18f, 18f), image.contentRect.size)
        }
    }

    @Test
    fun 段内图标按最终字号计算长宽并保留固定像素() {
        for (size in listOf(16f, 22f)) {
            render("<p>路标<img src='picture.png'/>在前</p>", size, "width:1em;height:1em") { chapter, root, pages ->
                val page = pages.single()
                val image = page.images.single()
                assertEquals(size, image.contentRect.width, .01f)
                assertEquals(size, image.contentRect.height, .01f)
                assertEquals(image.cfi, page.hitTest(image.contentRect.center, ChapterCfiIndex(chapter))?.cfi)
                assertEquals(ChapterTextCoordinates(chapter, root).text, page.sourceText)
            }
            render("<p>路标<img src='picture.png'/>在前</p>", size) { _, _, pages ->
                assertEquals(18f, pages.single().images.single().contentRect.height, .01f)
            }
        }
    }

    private fun render(body: String, target: Float, imageStyle: String = "", width: Int = 200,
        test: (EpubChapter, StyledElement, List<ReaderPage>) -> Unit) {
        val css = "html,body,p{margin:0;padding:0}body{font-size:1em;line-height:20px}" +
            "img{width:18px;height:18px;margin:0 .2em;vertical-align:middle;$imageStyle}span{margin-left:.2em}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val root = prepareChapterStyles(chapter, 16f, null, CssReaderStyle(fontSize = target)).root
            val bitmap = assertNotNull(decodeDisplayBoxOriginal(displayBoxPng(18, 18)))
            val pages = paginateChapter(chapter, root, width, 250,
                TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr), imageFor = { bitmap })
            test(chapter, root, pages)
        }
    }

    private fun nodes(root: StyledElement): List<StyledElement> =
        listOf(root) + root.children.filterIsInstance<StyledElement>().flatMap(::nodes)
}
