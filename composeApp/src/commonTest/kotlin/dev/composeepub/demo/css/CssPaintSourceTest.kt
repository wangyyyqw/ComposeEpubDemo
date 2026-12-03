package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CssPaintSourceTest {
    @Test
    fun `真正作者获胜色与UA继承关键字区分来源`() {
        for ((declaration, explicit) in listOf("" to false, "inherit" to false, "unset" to false,
            "revert" to false, "initial" to true, "currentColor" to true, "red" to true)) {
            val paragraph = style("p { color: $declaration }").children.single() as StyledElement
            assertEquals(explicit, paragraph.style.hasExplicitTextColor, declaration)
        }
        val paragraph = style("p { color: red !important; color: revert }").children.single() as StyledElement
        assertEquals(0xFFFF0000u, paragraph.style.color)
        assertTrue(paragraph.style.hasExplicitTextColor)
    }

    @Test
    fun `祖先作者来源沿继承与initial保留生成内容同样消费`() {
        val body = style("body { color: red } p { color: initial } p::before { content: '引'; color: inherit }")
        val paragraph = body.children.single() as StyledElement
        assertTrue(body.style.hasExplicitTextColor)
        assertTrue(paragraph.style.hasExplicitTextColor)
        assertTrue((paragraph.children.first() as StyledElement).style.hasExplicitTextColor)
        assertFalse(style("").style.hasExplicitTextColor)
    }

    private fun style(css: String): StyledElement {
        val path = "EPUB/paint.xhtml"
        val paragraph = EpubElement("p", emptyMap(), listOf(EpubText("正文")))
        val root = EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(paragraph))))
        val chapter = EpubChapter(0, path, root, listOf(EpubStyleSheet(path, css)))
        return styleChapter(chapter).children.single() as StyledElement
    }
}
