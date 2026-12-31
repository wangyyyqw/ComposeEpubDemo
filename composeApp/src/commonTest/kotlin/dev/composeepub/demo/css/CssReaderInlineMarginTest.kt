package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals

class CssReaderInlineMarginTest {
    @Test
    fun `空行内盒按最终父字号解算em且反复设置不累计缩放`() {
        val chapter = chapter(".box{display:inline-block;width:19px;height:11px;margin:0 .25em}")
        for ((target, expected) in listOf(18f to 4.5f, 24f to 6f, 12f to 3f, 18f to 4.5f, null to 4f)) {
            val box = box(chapter, target)
            assertEquals(target ?: 16f, box.style.fontSize)
            assertMargins(box, 0f, expected, 0f, expected)
            assertEquals(CssLength(19f), box.style.width)
            assertEquals(CssLength(11f), box.style.height)
            assertEquals(listOf(1, 0, 1, 0), box.sourcePath)
        }
    }

    @Test
    fun `普通行内块仅自身字号为rem时直接声明的rem外边距跟随阅读根字号`() {
        for ((font, parent, size, em, rem) in listOf(
            FontCase(".5em", "", 9f, 2.25f, 4f),
            FontCase(".5rem", "", 9f, 2.25f, 4.5f),
            FontCase("12px", "", 12f, 3f, 4f),
            FontCase("inherit", "font-size:.5em", 9f, 2.25f, 4f),
            FontCase(".5em", "font-size:.5em", 4.5f, 1.125f, 4f),
        )) {
            val box = box(chapter(".box{display:inline-block;font-size:$font;margin:.25em .25rem}", parent))
            assertEquals(size, box.style.fontSize)
            assertMargins(box, em, rem, em, rem)
        }
        assertMargins(box(chapter(".box{display:inline-block;margin:.25rem}")), 4f, 4f, 4f, 4f)
    }

    @Test
    fun 普通行内块自身字号为rem时先按书内字号计算盒子再调整文字和外边距() {
        val style = box(chapter(".box{display:inline-block;font-size:.5rem;width:3em;" +
            "padding:.25em;border:.125em solid;margin:0 .25rem}")).style
        assertEquals(9f, style.fontSize)
        assertEquals(CssLength(24f), style.width)
        assertEquals(CssLength(2f), style.padding.left)
        assertEquals(1f, style.border.left.effectiveWidth)
        assertEquals(CssLength(4.5f), style.margin.left)
    }

    @Test
    fun 普通行内标签按最终字号重算相对内距边框和外距() {
        val style = "body{font-size:16px}.box{padding:.25em calc(.125em + 2px);border:.125em solid;margin:0 .1875em}"
        for ((parent, size) in listOf("" to 22f, "font-size:125%" to 27.5f, "font-size:20px" to 20f)) {
            val element = box(chapter(style, parent), 22f)
            assertEquals(size, element.style.fontSize)
            assertMargins(element, 0f, .1875f * size, 0f, .1875f * size)
            assertEquals(.25f * size, element.style.padding.top.value)
            assertEquals(.125f * size + 2f, element.style.padding.right.resolve(300f))
            assertEquals(.125f * size, element.style.border.left.effectiveWidth)
        }
    }

    @Test
    fun `margin简写物理逻辑重要性和RTL使用当前侧的有效声明`() {
        val cases = listOf(
            "margin:.25em -.5em 3px 10%" to listOf(4.5f, -9f, 3f, 35.8f),
            "margin:.25em;margin-inline-start:-.5em!important;margin-left:3px" to listOf(4.5f, 4.5f, 4.5f, -9f),
            "margin-inline-start:.5em!important;margin-left:3px!important" to listOf(0f, 0f, 0f, 3f),
        )
        for ((declarations, expected) in cases) {
            val box = box(chapter(".box{display:inline-block;$declarations}"))
            assertMargins(box, expected[0], expected[1], expected[2], expected[3])
        }
        val rtl = box(chapter(".box{display:inline-block;margin:.25em;margin-inline-start:-.5em}", "direction:rtl"))
        assertMargins(rtl, 4.5f, -9f, 4.5f, 4.5f)
    }

    @Test
    fun `像素百分比auto负值calc和显式继承不整体乘字号比例`() {
        assertMargins(box(chapter(".box{display:inline-block;margin:3px auto -2px 10%}")), 3f, 0f, -2f, 35.8f)
        val calc = "margin-top:calc(.25em + 3px);margin-right:calc(.25rem + 2px);" +
            "margin-bottom:calc(10% - .25em);margin-left:calc(.25em - 8px)"
        assertMargins(box(chapter(".box{display:inline-block;$calc}")), 7.5f, 6f, 31.3f, -3.5f)
        val rooted = "font-size:.5rem;margin-top:calc(.25em + 3px);margin-right:calc(.25rem + 2px);margin-left:-.25em"
        assertMargins(box(chapter(".box{display:inline-block;$rooted}")), 5f, 6f, 0f, -2.25f)
        assertMargins(box(chapter(".box{display:inline-block;margin-left:inherit;margin-right:.25em}",
            "margin-left:.5em")), 0f, 4.5f, 0f, 9f)
    }

    @Test
    fun `正文段距和表格边距采用书内字号且保留横向缩进和预格式行高`() {
        val chapter = chapter("p{margin:1em} body{line-height:1.7} .box{display:inline-block;margin:.25em}",
            additional = listOf(node("table", node("caption", EpubText("表题")),
                node("tr", node("td", EpubText("格内"), node("span", EpubText("格内行内"), attributes = mapOf("class" to "box")))))),
        )
        val reading = prepareChapterStyles(chapter, 16f, null, CssReaderStyle(fontSize = 18f)).root
        val authored = prepareChapterStyles(chapter, 16f, null,
            CssReaderStyle(fontSize = null)).root
        val paragraph = nodes(reading).first { it.tag == "p" }
        assertEquals(18f, paragraph.style.fontSize)
        assertMargins(paragraph, 16f, 18f, 16f, 18f)
        assertEquals(16f, nodes(authored).first { it.tag == "table" }.style.fontSize)
        assertEquals(16f, nodes(reading).first { it.tag == "table" }.style.fontSize)
        assertMargins(nodes(reading).last { it.tag == "span" }, 4f, 4f, 4f, 4f)
        val caption = nodes(reading).first { it.tag == "caption" }
        assertEquals(16f, caption.style.fontSize)
        assertEquals(27.2f, caption.style.lineHeight)
        for ((structured, expected) in listOf(false to 34f, true to null)) {
            val pre = node("pre", EpubText("组件 abc"), attributes = mapOf("style" to
                if (structured) "line-height:normal;text-align:center" else ""))
            val input = chapter("", additional = listOf(pre))
            val result = prepareChapterStyles(input, 16f, null,
                CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 2f)).root
            assertEquals(expected, nodes(result).first { it.tag == "pre" }.style.lineHeight)
        }
    }

    private fun assertMargins(element: StyledElement, top: Float, right: Float, bottom: Float, left: Float) {
        val margin = element.style.margin
        listOf(top, right, bottom, left).zip(listOf(margin.top, margin.right, margin.bottom, margin.left)).forEach { (expected, length) ->
            assertEquals(expected, length.resolve(358f), .00001f)
        }
    }

    private data class FontCase(val font: String, val parent: String, val size: Float, val em: Float, val rem: Float)

    private fun box(chapter: EpubChapter, target: Float? = 18f) = nodes(prepareChapterStyles(chapter, 16f, null,
        CssReaderStyle(fontSize = target)).root).single { it.attributes["class"] == "box" }

    private fun chapter(css: String, parent: String = "", additional: List<EpubNode> = emptyList()): EpubChapter {
        val paragraph = node("p", EpubText("前 "), node("span", node("span", attributes = mapOf("class" to "box")),
            attributes = mapOf("style" to parent)), EpubText(" 后"))
        val root = node("html", node("head"), node("body", paragraph, *additional.toTypedArray()))
        return EpubChapter(0, "OPS/c.xhtml", root, listOf(EpubStyleSheet("OPS/main.css",
            "html,body,p{margin:0;padding:0} p{font-size:1em;line-height:1.7;text-align:left} $css")))
    }

    private fun node(tag: String, vararg children: EpubNode, attributes: Map<String, String> = emptyMap()) =
        EpubElement(tag, attributes, children.toList())

    private fun nodes(root: StyledElement): List<StyledElement> = listOf(root) + root.children.filterIsInstance<StyledElement>().flatMap(::nodes)
}
