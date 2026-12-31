package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.decodeDisplayBoxOriginal
import dev.composeepub.demo.ui.displayBoxPng
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class InlineBaselineParityTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val bitmap = assertNotNull(decodeDisplayBoxOriginal(displayBoxPng(20, 20)))
    private val note = "<img src='note.png' zy-footnote='掌阅注文'/>"

    @Test
    fun 行内脚注缺图时保留注释与句号并可点击() {
        val body = "<p>示例“公司”<img class='small qqreader-footnote' src='../../EPUB/Images/note.png' alt='公司名称说明'/>。</p>"
        withEpubBook(progressBookEntries(listOf(body), "body{font-size:20px}")) { book ->
            val chapter = book.loadChapter(0)
            val root = prepareChapterStyles(chapter, 16f, null, null).root
            val page = paginateChapterWithImageMetadata(chapter, root, 340, 530, measurer, trimTextEdges = false,
                checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication) { null }.single()
            val marker = page.images.single()
            assertEquals(10f, marker.rect.width, .01f)
            assertNotNull(marker.imageFit?.icon)
            assertEquals("示例“公司”\uFFFC。", page.lines.single().textLayout.layoutInput.text.text)
            val hit = page.hitTest(marker.rect.center, ChapterCfiIndex(chapter))
            assertEquals(assertNotNull(marker.cfi), hit?.cfi)
            assertEquals("公司名称说明", book.resolveLink(chapter, assertNotNull(marker.domPath))?.footnote?.text)
        }
    }

    @Test
    fun 带注号段落在冒号与开引号之间断行并保留图像位置() {
        render("<p>甲乙丙丁：“戊己$note。”</p>", "p{width:100px;font-family:serif;text-align:justify}") { chapter, page ->
            val lines = page.lines.map { it.textLayout.layoutInput.text.text.substring(it.layoutStart, it.layoutEnd) }
            assertEquals(listOf("甲乙丙丁：", "“戊己\uFFFC。”"), lines)
            val image = page.images.single()
            assertEquals(assertNotNull(image.cfi), page.hitTest(image.rect.center, ChapterCfiIndex(chapter))?.cfi)
        }
    }

    @Test
    fun 引号内的末字与注号和分号一起换行() {
        render("<p>甲乙丙“丁戊”$note；己</p>", "p{width:121px;font-family:serif}") { _, page ->
            val lines = page.lines.map { it.textLayout.layoutInput.text.text.substring(it.layoutStart, it.layoutEnd) }
            assertEquals(listOf("甲乙丙“丁", "戊”\uFFFC；己"), lines)
        }
    }

    @Test
    fun 注号与句读遇到行尾时连同前一个汉字换行且仍可命中() {
        for (width in listOf(76, 82)) {
            render("<p>甲乙丙丁$note。戊</p>", "p{width:${width}px;font-family:serif}") { chapter, page ->
                val lines = page.lines.map { it.textLayout.layoutInput.text.text.substring(it.layoutStart, it.layoutEnd) }
                assertEquals(listOf("甲乙丙", "丁\uFFFC。戊"), lines, "宽度 $width")
                val image = page.images.single()
                assertTrue(image.rect.center.y > page.lines.first().rect.bottom)
                assertEquals(assertNotNull(image.cfi), page.hitTest(image.rect.center, ChapterCfiIndex(chapter))?.cfi)
            }
        }
    }

    @Test
    fun 无样式包装保留最近偏移且离开元素后恢复() {
        for (box in listOf("p", "td")) {
            val text = "A<sup><a href='#x'><span>1</span></a></sup>B<sub><span>2</span></sub>C"
            val body = if (box == "p") "<p>$text</p>" else "<table><tr><td>$text</td></tr></table>"
            render(body) { _, page ->
                val line = (page.lines + page.tableLines).single()
                assertEquals(-7f, shift(line, 1, 14.94f), .001f)
                assertEquals(4.6f, shift(line, 3, 14.94f), .001f)
                for (i in listOf(0, 2, 4)) assertEquals(0f, shift(line, i, 18f), .001f)
            }
        }
    }

    @Test
    fun 上下标相对父级累加且改颜色不重置偏移() {
        val text = "<sup style='font-size:.6em'>1</sup><sup><sup>2</sup></sup>" +
            "<sup><span style='color:red'>3</span></sup><span style='vertical-align:3px'><span>4</span></span>" +
            "<sup><span style='vertical-align:-7px'>5</span></sup>"
        for (body in listOf("<p>A${text}B</p>", "<table><tr><td>A${text}B</td></tr></table>")) {
            render(body) { _, page ->
                val line = (page.lines + page.tableLines).single()
                assertEquals(-7f, shift(line, 1, 10.8f), .001f)
                assertEquals(-12.98f, shift(line, 2, 12.4002f), .001f)
                assertEquals(-7f, shift(line, 3, 14.94f), .001f)
                assertEquals(-3f, shift(line, 4, 18f), .001f)
                assertEquals(0f, shift(line, 5, 14.94f), .001f)
                assertEquals(0f, shift(line, 6, 18f), .001f)
            }
        }
    }

    @Test
    fun 掌阅注号跟随正文半字号且不受图片尺寸和上标干扰() {
        val css = "img{width:64px!important;height:80px;min-width:50px;margin:4px;vertical-align:bottom}"
        for (target in listOf(18f, 26f)) {
            val size = 18f
            render("<p>A<sup><a href='#x'>$note</a></sup>B</p>", css, target) { chapter, page ->
                val image = page.images.single()
                val line = page.lines.single()
                assertEquals(Size(size / 2, size / 2), image.rect.size)
                assertEquals(size / 2 + size / 3 + 1, line.baseline - image.rect.top, .001f)
                assertEquals(size / 2, line.textLayout.layoutInput.placeholders.single().item.width.value, .001f)
                assertEquals(assertNotNull(image.cfi), page.hitTest(image.rect.center, ChapterCfiIndex(chapter))?.cfi)
            }
        }
    }

    @Test
    fun 非方形掌阅图片等比居中且占位保持正方形() {
        val wide = assertNotNull(decodeDisplayBoxOriginal(displayBoxPng(40, 20)))
        render("<p>A$note,B</p>", "img{width:81px;height:81px}", image = wide) { chapter, page ->
            val line = page.lines.single()
            val bounds = page.images.single().rect
            val placeholder = line.textLayout.layoutInput.placeholders.single().item
            assertEquals(9f, placeholder.width.value, .001f)
            assertEquals(9f, placeholder.height.value, .001f)
            assertEquals(Size(9f, 4.5f), bounds.size)
            assertEquals(11.5f, line.baseline - bounds.center.y, .001f)
            assertEquals(page.images.single().cfi, page.hitTest(bounds.center, ChapterCfiIndex(chapter))?.cfi)
        }
    }

    @Test
    fun 单元格与正文均以包裹注号的实际文字字号为准() {
        val text = "<span style='font-size:20px'>A<sup><a>$note</a></sup>B</span>"
        for (body in listOf("<p>$text</p>", "<table><tr><td>$text</td></tr></table>")) {
            render(body) { _, page ->
                val line = (page.lines + page.tableLines).single()
                val image = page.images.single()
                assertEquals(Size(10f, 10f), image.rect.size)
                assertEquals(10f + 20f / 3 + 1, line.baseline - image.rect.top, .001f)
            }
        }
    }

    @Test
    fun 顶对齐的多看上标图贴近正文字顶且不撑高行距() {
        val token = "<sup><a class='duokan-footnote' href='#m2'><img src='note.png'/></a></sup>"
        val css = ".duokan-footnote img{height:1em;width:auto;line-height:100%;vertical-align:top}"
        val icon = assertNotNull(decodeDisplayBoxOriginal(displayBoxPng(64, 85)))
        render("<p>平地木$token，……</p>", css, image = icon) { chapter, page ->
            val line = page.lines.single()
            val image = page.images.single()
            assertEquals(18f, line.baseline - image.rect.top, .01f)
            assertEquals(18f * .83f, image.rect.height, .01f)
            assertEquals(28.8f, line.rect.height, .01f)
            assertEquals(image.cfi, page.hitTest(image.rect.center, ChapterCfiIndex(chapter))?.cfi)
        }
    }

    @Test
    fun 多看图按上标父字号居中且百分比行高保留小数() {
        val token = "<sup><a class='duokan-footnote' href='#note_1'><img src='note.png'/></a></sup>"
        val css = "p{line-height:130%;font-family:sans-serif}a{color:#696969}.duokan-footnote img{width:1.3em;vertical-align:middle}"
        render("<p>GMC Suburban 正在飞驰。</p>", css) { _, page ->
            assertEquals(23.4f, page.lines.single().rect.height, .001f)
        }
        render("<p>GMC Suburban${token}正在飞驰。</p>", css) { _, page ->
            val line = page.lines.single()
            val image = page.images.single()
            assertEquals(19.422f, image.rect.width, .001f)
            val distance = 19.422f / 2 + 18f * .83f / 4 + 7f
            assertEquals(distance, line.baseline - image.rect.top, .001f)
            assertTrue(line.rect.height > 23.4f)
            assertTrue(line.rect.contains(image.rect.center))
        }
    }

    @Test
    fun 上下标和偏移包装在正文和单元格中只移动图盒一次() {
        val css = "img,.box{display:inline-block;width:18px;height:18px;vertical-align:middle}"
        for (objectHtml in listOf("<img src='note.png'/>", "<span class='box'></span>")) {
            val text = "甲<sup><a>$objectHtml</a></sup><sub>$objectHtml</sub>" +
                "<span style='vertical-align:3px'><span>$objectHtml</span></span>乙"
            for (body in listOf("<p>$text</p>", "<table><tr><td>$text</td></tr></table>")) {
                render(body, css) { _, page ->
                    val line = (page.lines + page.tableLines).single()
                    val rects = page.images.map { it.rect } + page.inlineBoxes.map { it.rect }
                    assertEquals(3, rects.size)
                    val middle = 9f + 18f * .83f / 4
                    for ((rect, offset) in rects.zip(listOf(middle + 7f, middle - 4.6f, 16.5f))) {
                        assertEquals(offset, line.baseline - rect.top, .001f)
                    }
                }
            }
        }
    }

    @Test
    fun 背景注号按原书尺寸排版并保留精确命中() {
        val css = "span{display:inline-block;width:12px;height:10px;background-image:url(note.png)}"
        val marker = "data-wr-footernote='说明'"
        render("<p>A<span $marker></span>B<span></span>C<span $marker style='height:10%'></span>D</p>", css) { chapter, page ->
            val boxes = page.inlineBoxes
            assertEquals(12f, boxes.first().rect.width, .001f)
            assertEquals(10f, boxes.first().rect.height, .001f)
            assertEquals(12f, boxes[1].rect.width, .001f)
            assertEquals(12f, boxes[2].rect.width, .001f)
            val edge = boxes.first().rect.centerRight - androidx.compose.ui.geometry.Offset(.5f, 0f)
            assertEquals(assertNotNull(boxes.first().cfi), page.hitTest(edge, ChapterCfiIndex(chapter))?.cfi)
        }
    }

    @Test
    fun 普通图保留作者偏移且居中支持字体比例() {
        val body = "<p>A<img src='note.png' zy-footnote=' ' style='vertical-align:middle'/>B" +
            "<img src='note.png' style='vertical-align:3px'/>C</p>"
        render(body, "p{font-size-adjust:.8}img{width:18px}") { _, page ->
            val line = page.lines.single()
            assertEquals(16.2f, line.baseline - page.images.first().rect.top, .001f)
            assertEquals(21f, line.baseline - page.images.last().rect.top, .001f)
        }
    }

    @Test
    fun 行高只计一次位移且保留真正撑高的外部盒() {
        render("<p>A<span style='vertical-align:3px'><span>B</span></span>C</p>") { _, page ->
            assertEquals(31.8f, page.lines.single().rect.height, .001f)
        }
        render("<p>A<img src='note.png'/>B</p>", "p{line-height:130%}img{width:50.25px}") { _, page ->
            assertTrue(page.lines.single().rect.height > 50.25f)
            assertEquals(50.25f, page.images.single().rect.height, .001f)
        }
    }

    @Test
    fun 小数行高连续排版不累计取整误差() {
        render("<p>" + List(12) { "ABC" }.joinToString("<br/>") + "</p>", "p{line-height:130%}") { _, page ->
            assertEquals(12, page.lines.size)
            assertEquals(23.4f * 12, page.lines.last().rect.bottom, .001f)
        }
    }

    private fun shift(line: ReaderLine, offset: Int, size: Float): Float {
        val input = line.textLayout.layoutInput
        val span = input.text.spanStyles.lastOrNull { offset in it.start until it.end }?.item ?: return 0f
        val style = TextStyle(fontSize = size.sp, fontFamily = span.fontFamily ?: input.style.fontFamily,
            fontWeight = span.fontWeight, fontStyle = span.fontStyle)
        val ascent = measurer.measure(AnnotatedString("x"), style).naturalFontExtents().ascent
        return -ascent * (span.baselineShift?.multiplier ?: 0f)
    }

    private fun render(
        body: String, extra: String = "", size: Float? = null, image: ImageBitmap = bitmap,
        verify: (EpubChapter, ReaderPage) -> Unit,
    ) {
        val css = "html,body,p,td{margin:0;padding:0}body{font-size:18px;line-height:1.6}$extra"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val reader = size?.let { CssReaderStyle(fontSize = it) }
            val root = prepareChapterStyles(chapter, 16f, null, reader).root
            val pages = paginateChapterWithImageMetadata(chapter, root, 340, 530, measurer, trimTextEdges = false,
                checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication) { image }
            verify(chapter, pages.single())
        }
    }
}
