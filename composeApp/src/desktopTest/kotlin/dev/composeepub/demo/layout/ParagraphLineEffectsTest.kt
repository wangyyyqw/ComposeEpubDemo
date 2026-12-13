package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ParagraphLineEffectsTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `首行按实际字号断行并恢复正文行高与来源`() {
        val text = "天地玄黄宇宙洪荒".repeat(3)
        val page = page(text, "p::first-line{font-size:2em;color:red}", 129)
        assertEquals(text, page.sourceText)
        assertEquals(listOf(4, 12, 20, 24), page.lines.map { it.endOffset }, page.lines.first().spanAt(0).toString())
        val first = page.lines.first()
        val rest = page.lines[1]
        assertEquals(32f, first.fontSizeAt(0))
        assertEquals(16f, rest.fontSizeAt(0))
        assertEquals(Color.Red, first.spanAt(0).color)
        assertTrue(first.rect.height > rest.rect.height)
        assertTrue(page.boundsForRange(3, 5).isNotEmpty())
        assertNotNull(rest.firstCfi)
    }

    @Test
    fun `首行只覆盖继承属性且首字与子元素显式样式仍生效`() {
        val css = "p:first-line{font-size:32px;color:red}p::first-letter{color:blue}em{font-size:24px;color:green}"
        val page = page("甲<em>乙</em><span>丙丁戊己庚辛</span>", css, 129)
        val first = page.lines.first()
        assertEquals(4, first.endOffset)
        assertEquals(Color.Blue, first.spanAt(0).color)
        assertEquals(24f, first.fontSizeAt(1))
        assertEquals(Color(0xff008000), first.spanAt(1).color)
        assertEquals(Color.Red, first.spanAt(2).color)
        assertEquals(32f, first.fontSizeAt(2))
        assertEquals(16f, page.lines[1].fontSizeAt(0))
    }

    @Test
    fun `继承的句读悬挂只扩大非末两端对齐行且不移动断点`() {
        val text = "中文中文中文中，后续内容。"
        val css = "p{font-size:15px;text-align:justify;text-spacing-trim:space-all}"
        val original = page(text, css, 121)
        val hanging = page(text, css + "body{hanging-punctuation:allow-end}", 121)
        assertEquals(8, original.lines.first().endOffset)
        assertEquals(original.lines.map { it.endOffset }, hanging.lines.map { it.endOffset })
        assertEquals(original.lines.first().rect.width + 15f, hanging.lines.first().rect.width, .2f)
        assertEquals(original.lines.last().rect.width, hanging.lines.last().rect.width, .01f)
        val hard = page("甲乙，<br/>丙丁。", css + "p{hanging-punctuation:allow-end}", 121)
        assertTrue(hard.lines.first().hardBreak)
        assertTrue(hard.lines.first().rect.width < 121f)
    }

    @Test
    fun `单行省略号占据实测宽度且不向原文和选区伪造字符`() {
        val text = "A\u0301甲乙丙𠀀丁戊己庚辛壬癸"
        val css = "p{white-space:nowrap;text-overflow:ellipsis}"
        val page = page(text, css, 89)
        val line = page.lines.single()
        val display = line.textLayout.layoutInput.text.text
        assertTrue(display.endsWith('…') && text.startsWith(display.dropLast(1)))
        assertTrue(display.length < text.length && line.rect.width <= 89.01f)
        assertTrue(display.lastIndex in justifyGraphemeBoundaries(text) {})
        assertEquals(text, page.sourceText)
        assertEquals(text.length, line.endOffset)
        assertEquals(display.lastIndex, line.sourceRuns.maxOf { it.layoutEnd })
        assertTrue(page.boundsForRange(display.lastIndex, text.length).isEmpty())
        val clip = page(text, "p{white-space:nowrap;text-overflow:clip}", 89)
        assertEquals(text, clip.lines.single().textLayout.layoutInput.text.text)
        assertEquals(clip.endCfi, page.endCfi)
        assertEquals(text, page(text, css, 600).lines.single().textLayout.layoutInput.text.text)
    }

    private fun ReaderLine.spanAt(offset: Int): SpanStyle {
        val input = textLayout.layoutInput
        return input.text.spanStyles.filter { layoutStart + offset in it.start until it.end }
            .fold(input.style.toSpanStyle()) { span, range -> span.merge(range.item) }
    }

    private fun ReaderLine.fontSizeAt(offset: Int): Float {
        val size = spanAt(offset).fontSize
        return if (size.isEm) size.value * textLayout.layoutInput.style.fontSize.value else size.value
    }

    private fun page(body: String, css: String, width: Int): ReaderPage {
        val sheet = "html,body,p{margin:0;padding:0}p{font-size:16px;line-height:1.5;text-align:left;text-indent:0}" + css
        lateinit var page: ReaderPage
        withEpubBook(progressBookEntries(listOf("<p>$body</p>"), sheet)) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseLineHeight = null, loadResource = book::readResource)
            page = paginateChapter(chapter, styled.root, width, 800, measurer, trimTextEdges = false).single()
        }
        return page
    }
}
