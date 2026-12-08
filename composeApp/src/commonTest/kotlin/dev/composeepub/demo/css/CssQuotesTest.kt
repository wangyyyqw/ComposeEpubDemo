package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CssQuotesTest {
    @Test
    fun `quotes解析auto none成对字符串及转义`() {
        assertEquals(CssQuotes.Auto, cssQuotes(" AUTO "))
        assertEquals(CssQuotes.None, cssQuotes("none"))
        assertEquals(CssQuotes.Pairs(listOf(CssQuotePair("a\"", "b\\"))),
            cssQuotes("\"a\\\"\" 'b\\\\'"))
        assertNull(cssQuotes("'one' 'two' 'odd'"))
        assertNull(cssQuotes("'one''two'"))
        assertNull(cssQuotes("unknown"))
    }

    @Test
    fun `quote token保留原有content顺序和文本`() {
        assertEquals(listOf(
            CssContentPart.Quote(CssQuoteToken.Open),
            CssContentPart.Attribute("reader_footer_note"),
            CssContentPart.Quote(CssQuoteToken.Close),
            CssContentPart.Quote(CssQuoteToken.NoOpen),
            CssContentPart.Quote(CssQuoteToken.NoClose),
        ), cssContent("open-quote attr(reader_footer_note) close-quote no-open-quote no-close-quote"))
    }

    @Test
    fun `quotes沿继承级联并支持initial及无效值赢家`() {
        assertEquals(CssQuotes.Auto, styledQuotes().style.quotes)
        val parent = "quotes:'《' '》' '「' '」'"
        val inherited = styledQuotes(parent = parent)
        assertEquals(CssQuotes.Pairs(listOf(CssQuotePair("《", "》"), CssQuotePair("「", "」"))), inherited.style.quotes)
        assertEquals(inherited.style.quotes, inherited.element(0).style.quotes)
        assertEquals(CssQuotes.Auto, styledQuotes(parent = parent, child = "quotes:initial").element(0).style.quotes)
        assertEquals(inherited.style.quotes, styledQuotes(parent = parent, child = "quotes:'odd' !important").element(0).style.quotes)
        assertEquals(CssQuotePair("「", "」"), cssQuotePairAt(checkNotNull(inherited.element(0).style.quotes), 8))
    }

    private fun styledQuotes(parent: String = "", child: String = ""): StyledElement {
        val note = EpubElement("a", mapOf("style" to child), listOf(EpubText("note")))
        val container = EpubElement("div", mapOf("style" to parent), listOf(note))
        val chapter = EpubChapter(0, "OPS/quotes.xhtml", EpubElement("html", emptyMap(), listOf(
            EpubElement("body", emptyMap(), listOf(container)),
        )), listOf(EpubStyleSheet("OPS/quotes.css", "")))
        return prepareChapterStyles(chapter).root.element(0).element(0)
    }

    private fun StyledElement.element(index: Int): StyledElement = children[index] as StyledElement
}
