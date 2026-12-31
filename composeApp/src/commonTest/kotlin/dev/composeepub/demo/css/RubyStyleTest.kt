package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RubyStyleTest {
    @Test
    fun `ruby对齐继承默认全局关键字重要性和非法声明走正式级联`() {
        for ((value, expected) in listOf("start" to CssRubyAlign.Start, "center" to CssRubyAlign.Center,
            "space-between" to CssRubyAlign.SpaceBetween, "space-around" to CssRubyAlign.SpaceAround)) {
            val body = styleChapter(chapter("body { ruby-align:$value; ruby-position:under }" )).child()
            assertEquals(expected, body.child().style.rubyAlign)
            assertEquals(expected, body.child().child().style.rubyAlign)
            assertEquals(CssRubyPosition.Under, body.child().child().style.rubyPosition)
        }
        assertEquals(CssRubyAlign.SpaceAround, styleChapter(chapter("")).child().style.rubyAlign)
        val initial = styleChapter(chapter("body { ruby-align:start } rt { ruby-align:initial }" )).child().child().child()
        assertEquals(CssRubyAlign.SpaceAround, initial.style.rubyAlign)
        val inherited = styleChapter(chapter("body { ruby-align:center } rt { ruby-align:unset; ruby-align:invalid }"))
        assertEquals(CssRubyAlign.Center, inherited.child().child().child().style.rubyAlign)
        val important = styleChapter(chapter("rt { ruby-align:start !important; ruby-align:center }"))
        assertEquals(CssRubyAlign.Start, important.child().child().child().style.rubyAlign)
    }

    @Test
    fun `rt默认半字号保留分数并继承阅读字号`() {
        val authored = styleChapter(chapter("body { font-size:25.2px }" )).child().child()
        assertEquals(12.6f, authored.child().style.fontSize)
        val reading = styleChapter(chapter(""), readerStyle = CssReaderStyle(fontSize = 18.4f)).child().child()
        assertEquals(9.2f, reading.child().style.fontSize)
    }

    @Test
    fun `长注音不污染阅读覆盖的短标题结构判断`() {
        val ruby = EpubElement("ruby", emptyMap(), listOf(EpubText("山"),
            EpubElement("rt", emptyMap(), listOf(EpubText("annotation".repeat(20))))))
        val p = EpubElement("p", emptyMap(), listOf(ruby))
        val book = chapter("p { text-align:center; line-height:normal }", p)
        val styled = styleChapter(book, readerStyle = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 2f)).child().child()
        assertNull(styled.style.lineHeight)
    }

    @Test
    fun 带注短题按折叠后的正文判断四十字边界() {
        val css = "p { text-align:center; font-size:22px; line-height:normal }"
        val reading = CssReaderStyle(fontSize = 16f)
        for ((count, size) in listOf(38 to 22f, 39 to 16f)) {
            val ruby = EpubElement("ruby", emptyMap(), listOf(EpubText("山"),
                EpubElement("rp", emptyMap(), listOf(EpubText("（"))),
                EpubElement("rt", emptyMap(), listOf(EpubText("shān"))),
                EpubElement("rp", emptyMap(), listOf(EpubText("）")))))
            val p = EpubElement("p", emptyMap(), listOf(EpubText("云".repeat(count) + "  "),
                EpubElement("span", emptyMap(), listOf(EpubText("  "), ruby)), EpubText("  ")))
            val styled = styleChapter(chapter(css, p), readerStyle = reading).child().child()
            assertEquals(size, styled.style.fontSize)
        }
    }

    private fun chapter(css: String, content: EpubElement = EpubElement("ruby", emptyMap(), listOf(
        EpubText("山"), EpubElement("rt", emptyMap(), listOf(EpubText("shan"))),
    ))): EpubChapter = EpubChapter(0, "OPS/ruby.xhtml", EpubElement("html", emptyMap(), listOf(
        EpubElement("body", emptyMap(), listOf(content)),
    )), listOf(EpubStyleSheet("OPS/ruby.css", css)))

    private fun StyledElement.child(): StyledElement = children.filterIsInstance<StyledElement>().first()
}
