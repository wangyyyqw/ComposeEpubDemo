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
    fun 首行缩进按最终段落字号与书内根字号分别求值() {
        for (size in listOf(16f, 18f, 22f)) {
            for ((measure, expected) in listOf(
                "4ex" to 2 * size, "calc(1em + 2ex)" to 2 * size, "calc(1rem + 2ex)" to 14f + size,
                "min(2em, 38px)" to minOf(2 * size, 38f), "1rem" to 14f, "20px" to 20f,
            )) {
                val css = "html{font-size:14px}p{font-size:15px;text-indent:$measure}"
                val style = styled(css, text(), fontSize = size).element(0).style
                assertEquals(expected, style.textIndentLength.resolve(320f), .01f, "$measure $size")
            }
        }
    }

    @Test
    fun 首行缩进的混合百分比按最终行宽计算() {
        val body = styled("""
            p { font-size:15px }
            .mix { text-indent:calc(1em + 5%) }
            .root { text-indent:2rem }
        """, text(mapOf("class" to "mix")), text(mapOf("class" to "root")), fontSize = 22f)
        val mix = body.element(0).style.textIndentLength
        assertEquals(32f, body.element(1).style.textIndent)
        assertEquals(38f, mix.resolve(320f), .01f)
        assertEquals(52f, mix.resolve(600f), .01f)
    }

    @Test
    fun 居中与带框长段使用阅读行高且保留组件段距() {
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
                    val plain = decoration.isEmpty() && align == "left"
                    val shortTitle = index < nodes.lastIndex && (align == "center" || decoration.startsWith("border"))
                    assertEquals(if (shortTitle) 14f else 24f, paragraph.style.fontSize)
                    val keepLineHeight = !plain && index < nodes.lastIndex
                    assertEquals(if (keepLineHeight) 20f else 48f, paragraph.style.lineHeight, "$css 第 ${39 + index} 字")
                    val margin = if (plain) 10f else 3f
                    assertMargins(paragraph, margin, margin)
                }
            }
        }
    }

    @Test
    fun `短框保留书内边距和装饰`() {
        for (spacing in listOf(null, 0f, 10f, 40f)) {
            val style = styled("p { margin: 23px 7px 31px 9px; padding: 2px; border: 1px solid; }",
                node("p", EpubText("普通完整正文需要保留自己的横向内边距和边框。".repeat(2))),
                spacing = spacing).element(0).style
            assertEquals(CssLength(23f), style.margin.top)
            assertEquals(CssLength(31f), style.margin.bottom)
            assertEquals(CssLength(7f), style.margin.right)
            assertEquals(CssLength(9f), style.margin.left)
            assertEquals(CssLength(2f), style.padding.top)
            assertEquals(1f, style.border.top.width)
        }
    }

    @Test
    fun `阅读段距逐侧覆盖通用与祖先规则但保留当前元素的局部声明`() {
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
        assertMargins(body.element(0), 27f, 28f)
        assertMargins(body.element(1), 4f, 28f)
        assertMargins(body.element(2), 27f, 6f)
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
            assertMargins(body.element(0), 21f, 5f)
            assertMargins(body.element(1), 6f, 21f)
            assertMargins(body.element(2), 8f, 21f)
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
    fun `通用段距只覆盖普通正文且保留容器和提升块边距`() {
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
        assertMargins(paragraph, 24f, 10f)
        assertEquals(CssLength(15f), paragraph.style.margin.left)
        assertEquals(StyledElementSource.Before, paragraph.element(0).source)
        assertMargins(paragraph.element(0), 3f, 3f)
    }

    @Test
    fun 书内段距使用作者字号且阅读倍率覆盖普通段落的无单位行高() {
        val css = "body{line-height:1.8}p{margin:.4em 0}.tight{line-height:1.2}.loose{line-height:2.4;margin:1.5em 0}"
        val paragraphs = arrayOf(text(mapOf("class" to "tight")), text(mapOf("class" to "loose")))
        val body = styled(css, *paragraphs, spacing = null, fontSize = 18f)
        assertMargins(body.element(0), 6.4f, 6.4f)
        assertMargins(body.element(1), 24f, 24f)
        for (index in 0..1) assertEquals(28.8f, body.element(index).style.lineHeight!!, .001f)
        val compact = styled(css, *paragraphs, spacing = 0f, fontSize = 18f)
        assertMargins(compact.element(0), 0f, 0f)
        assertMargins(compact.element(1), 24f, 24f)
    }

    @Test
    fun 普通段落以阅读行高覆盖固定值和重要声明且局部百分比按最终字号计算() {
        val body = styled("""
            p { font-size:14px; line-height:20px }
            .important { line-height:2 !important }
            .local { line-height:140% }
        """, text(), text(mapOf("class" to "important")), text(mapOf("class" to "local")), fontSize = 18f)
        for (index in 0..1) assertEquals(28.8f, body.element(index).style.lineHeight!!, .001f)
        assertEquals(25.2f, body.element(2).style.lineHeight!!, .001f)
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
