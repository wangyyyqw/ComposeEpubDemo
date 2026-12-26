package dev.composeepub.demo.css

import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.css.CssProperty.FontSize
import dev.composeepub.demo.css.CssProperty.MarginInlineStart
import dev.composeepub.demo.css.CssProperty.MarginLeft
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class CssSparseCascadeTest {
    @Test
    fun 空级联复用继承变量且仅有自定义属性也属于局部声明() {
        val cascade = CssCascade(trace = true)
        val inherited = mapOf("--parent" to "12px")
        assertFalse(cascade.hasLocalDeclarations())
        assertNull(cascade.traceWinner(FontSize, null))
        assertSame(inherited, cascade.resolveVariables(inherited) {})
        cascade.add(parseCssDeclarations("--size:var(--parent)"), CssOrigin.Author)
        assertTrue(cascade.hasLocalDeclarations())
        assertNull(cascade.winner(FontSize))
        assertEquals(mapOf("--parent" to "12px", "--size" to "12px"), cascade.resolveVariables(inherited) {})
    }

    @Test
    fun 变量展开回退保留默认样式顺序且追踪未缩放赢家() {
        val reading = CssReadingDeclarations.from(CssReaderStyle(fontSize = 20f), disableFixedFrame = false)
        val cascade = CssCascade(reading, "p", trace = true)
        cascade.add(parseCssDeclarations("margin-left:2px;margin-inline-start:3px"), CssOrigin.UserAgent)
        cascade.add(parseCssDeclarations("--rollback:revert;--size:12px;margin-left:var(--rollback);font-size:var(--size)"),
            CssOrigin.Author)
        cascade.resolveVariables(emptyMap()) {}
        val margin = assertNotNull(cascade.traceWinner(MarginLeft, MarginInlineStart))
        assertEquals(CssOrigin.UserAgent, margin.origin)
        assertEquals(MarginInlineStart, margin.original.property)
        assertEquals(3f, assertIs<CssMeasure>(margin.resolved.value).value)
        val size = assertNotNull(cascade.traceWinner(FontSize, null))
        assertEquals("var(--size)", assertIs<CssPendingValue>(size.original.value).text)
        assertEquals(12f, assertIs<CssMeasure>(size.resolved.value).value)
        assertEquals(15f, assertIs<CssMeasure>(cascade.winner(FontSize)?.value).value)
    }

    @Test
    fun 混排首行和脚注悬停伪元素继续使用各自级联() {
        val note = element("a", EpubText("[1]"), attributes = mapOf("class" to "note", "href" to "#n"))
        val paragraph = element("p", element("span", EpubText("潮汐 Log ١٢٣")), note)
        val css = """
            p::first-line { font-size:24px } p::first-letter { font-size:32px }
            .note { color:green; --size:12px } .note::after { content:'常态' }
            .note:hover { color:blue; --size:22px }
            .note:hover::after { content:'脚注'; font-size:var(--size) }
        """.trimIndent()
        val chapter = EpubChapter(0, "Text/a.xhtml", element("html", element("body", paragraph)),
            listOf(EpubStyleSheet("Text/a.css", css)))
        val reader = CssReaderStyle(fontSize = 20f)
        val body = styleChapter(chapter, reader).children.single() as StyledElement
        val styled = body.children.single() as StyledElement
        assertEquals(30f, styled.style.firstLine?.style?.fontSize)
        assertEquals(40f, styled.firstLetterStyle?.fontSize)
        assertEquals(20f, (styled.children.first() as StyledElement).style.fontSize)
        val current = styled.children.last() as StyledElement
        assertEquals("常态", ((current.children.last() as StyledElement).children.single() as StyledText).text)
        val viewport = CssViewport(IntSize(350, 800))
        val author = CssStyleSheets(viewport = viewport) { null }.readAuthor(chapter.styleSheets)
        val popup = assertNotNull(prepareFootnotePopupWithCancellation(chapter, listOf(0, 0, 1),
            FootnoteStyleContext(reader, viewport, author), { null }, {})).root
        assertEquals("脚注", (popup.children.single() as StyledText).text)
        assertEquals(15f, popup.style.fontSize)
        assertEquals(0xFF008000u, popup.style.color)
    }

    private fun element(tag: String, vararg children: EpubNode, attributes: Map<String, String> = emptyMap()) =
        EpubElement(tag, attributes, children.toList())
}
