package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals

class CssReaderParagraphSpacingTest {
    @Test
    fun 带装饰的普通正文不因字数改变行高和段距() {
        for (decoration in listOf("", "border:1px solid", "padding-left:2px")) {
            for (align in listOf("left", "center")) {
                val css = "p{font-size:14px;line-height:20px;margin:3px;text-align:$align;$decoration}"
                val nodes = (39..41).map { node("p", EpubText("文".repeat(it))) }
                val chapter = EpubChapter(0, "OPS/chapter.xhtml", node("html", node("body", *nodes.toTypedArray())),
                    listOf(EpubStyleSheet("OPS/style.css", css)))
                val reader = CssReaderStyle(fontSize = 24f, lineHeightMultiplier = 2f, paragraphSpacing = 10f)
                val body = styleChapter(chapter, reader).element(0)
                for (index in nodes.indices) {
                    val paragraph = body.element(index)
                    assertEquals(21f, paragraph.style.fontSize)
                    assertEquals(if (align == "left") 42f else 30f, paragraph.style.lineHeight)
                    val margin = if (align == "left") 10f else 4.5f
                    assertMargins(paragraph, margin, margin)
                }
            }
        }
    }

    @Test
    fun `未指定阅读段距保留作者值且零到四十均真实覆盖上下侧`() {
        for (spacing in listOf(null, 0f, 10f, 40f)) {
            val style = styled("p { margin: 23px 7px 31px 9px; padding: 2px; border: 1px solid; }",
                node("p", EpubText("普通完整正文需要保留自己的横向内边距和边框。".repeat(2))),
                spacing = spacing).element(0).style
            assertEquals(CssLength(spacing ?: 23f), style.margin.top)
            assertEquals(CssLength(spacing ?: 31f), style.margin.bottom)
            assertEquals(CssLength(7f), style.margin.right)
            assertEquals(CssLength(9f), style.margin.left)
            assertEquals(CssLength(2f), style.padding.top)
            assertEquals(1f, style.border.top.width)
        }
    }

    @Test
    fun `祖先限定是正文基准而目标限定和内联只保留声明侧`() {
        val body = styled("""
            p { margin: 23px 0 31px; }
            .wrapper p { margin-bottom: 29px; }
            .top { margin-top: 3px; }
            #bottom { margin-bottom: 4px; }
            [data-local] { margin-top: 5px; }
        """, node("div", text(), text(mapOf("class" to "top")), text(mapOf("id" to "bottom")),
            text(mapOf("data-local" to "")), text(mapOf("style" to "margin-top: 8px")),
            text(mapOf("style" to "margin: -3px 9px 4px 6px")),
            attributes = mapOf("class" to "wrapper"))).element(0)
        assertMargins(body.element(0), 10f, 10f)
        assertMargins(body.element(1), 3f, 10f)
        assertMargins(body.element(2), 10f, 4f)
        assertMargins(body.element(3), 5f, 10f)
        assertMargins(body.element(4), 8f, 10f)
        assertMargins(body.element(5), -3f, 4f)
        assertEquals(CssLength(6f), body.element(5).style.margin.left)
    }

    @Test
    fun `where is not伪类是当前元素限定且不以specificity猜测`() {
        for (selector in listOf("p:where(p)", "p:is(p)", "p:not(div)")) {
            assertMargins(styled("$selector { margin-top: 3px; }", text()).element(0), 3f, 10f)
        }
        val body = styled(":where(.wrapper) p { margin-top: 3px; }",
            node("div", text(), attributes = mapOf("class" to "wrapper")))
        assertMargins(body.element(0).element(0), 10f, 10f)
    }

    @Test
    fun `只有物理逻辑竞胜后的局部作者侧保留且尊重important`() {
        val body = styled("""
            .lost { margin-top: 3px; }
            p { margin-top: 27px !important; margin-bottom: 28px !important; }
            .won { margin-block-start: 4px !important; }
            .logical-lost { margin-block-start: 5px; }
            .bottom { margin-block-end: 6px !important; }
        """, text(mapOf("class" to "lost")), text(mapOf("class" to "won")),
            text(mapOf("class" to "logical-lost bottom")))
        assertMargins(body.element(0), 10f, 10f)
        assertMargins(body.element(1), 4f, 10f)
        assertMargins(body.element(2), 10f, 6f)
    }

    @Test
    fun `竖排和方向将实际逻辑获胜方映射到上下侧`() {
        for (mode in listOf("vertical-rl", "vertical-lr")) {
            val body = styled("""
                p { writing-mode: $mode; direction: rtl; margin: 21px; }
                .start { margin-inline-start: 5px; }
                .end { margin-inline-end: 6px; }
                .physical { margin-inline-end: 8px !important; margin-top: 9px; }
            """, text(mapOf("class" to "start")), text(mapOf("class" to "end")),
                text(mapOf("class" to "physical")))
            assertMargins(body.element(0), 10f, 5f)
            assertMargins(body.element(1), 6f, 10f)
            assertMargins(body.element(2), 8f, 10f)
            assertEquals(CssLength(21f), body.element(0).style.margin.left)
        }
    }

    @Test
    fun `标题匿名列表组件结构标题和紧凑块保留作者盒模型`() {
        val body = styled("""
            h1, pre, li, reader-anonymous, p { margin: 20px; }
            .structured { text-align: center; }
            .tight { line-height: 1; } .compact { font-size: .7em; }
        """, node("h1", EpubText("标题")), node("pre", EpubText("预格式")), node("li", EpubText("列表")),
            node("reader-anonymous", EpubText("匿名")), text(mapOf("class" to "structured")),
            node("div", text(mapOf("class" to "compact")), attributes = mapOf("class" to "tight")),
            node("table", node("tr", node("td", text()))))
        for (index in 0..4) assertMargins(body.element(index), 20f, 20f)
        assertMargins(body.element(5).element(0), 20f, 20f)
        assertMargins(body.element(6).element(0).element(0).element(0), 20f, 20f)
    }

    @Test
    fun `含块容器仅自身豁免而后代正文正常覆盖拆分行内片段豁免`() {
        val body = styled("body, div, p { margin: 20px; }",
            node("div", EpubText("块前"), text(), EpubText("块后")),
            node("span", text()), text())
        assertMargins(body, 20f, 20f)
        assertMargins(body.element(0), 20f, 20f)
        assertMargins(body.element(0).element(1), 10f, 10f)
        assertMargins(body.element(1).element(0), 20f, 20f)
        assertMargins(body.element(2), 10f, 10f)
    }

    @Test
    fun `段距覆盖不破坏相对阅读字号边距继承和生成内容`() {
        val body = styled("""
            p { margin: 1em; }
            .local { font-size: .75em; margin-top: 2em; }
            p::before { content: '前'; margin: 3px; }
        """, text(mapOf("class" to "local")), fontSize = 20f)
        val paragraph = body.element(0)
        assertMargins(paragraph, 30f, 10f)
        assertEquals(CssLength(15f), paragraph.style.margin.left)
        assertEquals(StyledElementSource.Before, paragraph.element(0).source)
        assertMargins(paragraph.element(0), 3.75f, 3.75f)
    }

    private fun assertMargins(element: StyledElement, top: Float, bottom: Float) {
        assertEquals(top, element.style.margin.top.value, .001f)
        assertEquals(bottom, element.style.margin.bottom.value, .001f)
    }

    private fun text(attributes: Map<String, String> = emptyMap()) = node("p", EpubText("普通正文"), attributes = attributes)
    private fun node(tag: String, vararg children: EpubNode, attributes: Map<String, String> = emptyMap()) =
        EpubElement(tag, attributes, children.toList())
    private fun StyledElement.element(index: Int) = children[index] as StyledElement
    private fun styled(css: String, vararg nodes: EpubNode, spacing: Float? = 10f, fontSize: Float? = null): StyledElement {
        val chapter = EpubChapter(0, "OPS/chapter.xhtml", node("html", node("body", *nodes)),
            listOf(EpubStyleSheet("OPS/style.css", css)))
        return styleChapter(chapter, CssReaderStyle(fontSize = fontSize, paragraphSpacing = spacing),
            baseFontSize = 16f, baseLineHeight = null).element(0)
    }
}
