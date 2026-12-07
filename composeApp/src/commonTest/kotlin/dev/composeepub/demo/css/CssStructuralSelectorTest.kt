package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CssStructuralSelectorTest {
    @Test
    fun `同类型结构伪类忽略文本和其他标签并支持倒序和负步进`() {
        val cases = listOf(
            "p:first-of-type" to listOf("p1"),
            "p:last-of-type" to listOf("p3"),
            "p:only-of-type" to emptyList(),
            "h1:only-of-type" to listOf("heading"),
            "span:first-of-type" to listOf("span1"),
            "span:last-of-type" to listOf("span2"),
            "span:only-of-type" to emptyList(),
            "p:nth-of-type(2)" to listOf("p2"),
            "p:nth-of-type(2n + 1)" to listOf("p1", "p3"),
            "p:nth-of-type(-n+2)" to listOf("p1", "p2"),
            "p:nth-last-of-type(1)" to listOf("p3"),
            "p:nth-last-of-type(even)" to listOf("p2"),
            "p:nth-last-of-type(-n + 2)" to listOf("p2", "p3"),
            "span:nth-last-of-type(odd)" to listOf("span2"),
            "p:nth-of-type(0)" to emptyList(),
            "p:nth-of-type(-1)" to emptyList(),
        )
        for ((selector, expected) in cases) {
            val body = styleChapter(chapter("$selector { color: red }", siblings())).element(0)
            val matched = body.children.filterIsInstance<StyledElement>().filter { it.style.color == 0xFFFF0000u }
            assertEquals(expected, matched.map { it.attributes.getValue("id") }, selector)
        }
    }

    @Test
    fun `嵌套同类型选择器和生成内容保留原文节点位置`() {
        val root = styleChapter(chapter("""
            section > p:nth-of-type(2)::before { content: '前'; }
            section > p:first-of-type { color: green; }
            p:nth-of-type(2) + aside { color: blue; }
        """.trimIndent(), listOf(node("section", "section", siblings()))))
        val section = root.element(0).element(0)
        assertEquals(0xFF008000u, section.element(2).style.color)
        assertNull(section.element(3).style.color)
        val second = section.element(3)
        val before = second.element(0)
        assertEquals(StyledElementSource.Before, before.source)
        assertNull(before.sourcePath)
        assertEquals(listOf(StyledText("前")), before.children)
        assertEquals(StyledText("p2", listOf(0, 0, 3, 0)), second.children[1])
        assertEquals(0xFF0000FFu, section.element(4).style.color)
    }

    @Test
    fun `同类型伪类保留类级specificity并拒绝无效函数参数`() {
        for (source in listOf("p:first-of-type", "p:last-of-type", "p:only-of-type", "p:nth-of-type(2)", "p:nth-last-of-type(odd)")) {
            assertEquals(CssSpecificity(classes = 1, types = 1), assertNotNull(parseCssSelectors(source)).single().specificity)
        }
        for (source in listOf("p:nth-of-type()", "p:nth-of-type(2n+)", "p:nth-last-of-type(word)")) {
            assertNull(parseCssSelectors(source), source)
        }
    }

    private fun siblings(): List<EpubNode> = listOf(
        EpubText("\n"), node("h1", "heading"), node("p", "p1"), node("P", "p2"), node("aside", "aside"),
        node("span", "span1"), EpubText("文本不计入类型序号"), node("p", "p3"), node("span", "span2"),
    )

    private fun node(tag: String, id: String, children: List<EpubNode> = listOf(EpubText(id))) =
        EpubElement(tag, mapOf("id" to id), children)

    private fun chapter(css: String, children: List<EpubNode>) = EpubChapter(
        0, "OPS/chapter.xhtml", EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), children))),
        listOf(EpubStyleSheet("OPS/book.css", css)),
    )

    private fun StyledElement.element(index: Int): StyledElement = children[index] as StyledElement
}
