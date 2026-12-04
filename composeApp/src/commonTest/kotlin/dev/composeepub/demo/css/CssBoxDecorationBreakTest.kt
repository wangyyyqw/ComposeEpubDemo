package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CssBoxDecorationBreakTest {
    @Test
    fun `标准和前缀独立参与重要性特异性与声明顺序`() {
        val result = styledChild("""
            p { box-decoration-break:clone; -webkit-box-decoration-break:slice }
            #child { box-decoration-break:slice; -webkit-box-decoration-break:clone !important }
            p { box-decoration-break:clone; -webkit-box-decoration-break:slice !important }
        """.trimIndent())
        assertEquals(CssBoxDecorationBreak.Slice, result.style.boxDecorationBreak)
        assertEquals(CssBoxDecorationBreak.Clone, result.style.webkitBoxDecorationBreak)
        val later = styledChild("""
            p { box-decoration-break:slice !important; box-decoration-break:clone;
                -webkit-box-decoration-break:clone; -webkit-box-decoration-break:slice }
        """.trimIndent())
        assertEquals(CssBoxDecorationBreak.Slice, later.style.boxDecorationBreak)
        assertEquals(CssBoxDecorationBreak.Slice, later.style.webkitBoxDecorationBreak)
        val inline = styledChild("p { box-decoration-break:slice; -webkit-box-decoration-break:clone }",
            child = "box-decoration-break:clone;-webkit-box-decoration-break:slice")
        assertEquals(CssBoxDecorationBreak.Clone, inline.style.boxDecorationBreak)
        assertEquals(CssBoxDecorationBreak.Slice, inline.style.webkitBoxDecorationBreak)
    }

    @Test
    fun `未声明不继承显式继承各自父键且缺父键使用Other`() {
        val parent = "box-decoration-break:clone;-webkit-box-decoration-break:slice"
        val absent = styledChild(parent = parent)
        assertNull(absent.style.boxDecorationBreak)
        assertNull(absent.style.webkitBoxDecorationBreak)
        val inherit = "box-decoration-break:inherit;-webkit-box-decoration-break:inherit"
        val inherited = styledChild(parent = parent, child = inherit)
        assertEquals(CssBoxDecorationBreak.Clone, inherited.style.boxDecorationBreak)
        assertEquals(CssBoxDecorationBreak.Slice, inherited.style.webkitBoxDecorationBreak)
        val noParent = styledChild(child = inherit)
        assertEquals(CssBoxDecorationBreak.Other, noParent.style.boxDecorationBreak)
        assertEquals(CssBoxDecorationBreak.Other, noParent.style.webkitBoxDecorationBreak)
        for (keyword in listOf("initial", "unset")) {
            val initial = styledChild(parent = parent,
                child = "box-decoration-break:$keyword;-webkit-box-decoration-break:$keyword")
            assertEquals(CssBoxDecorationBreak.Other, initial.style.boxDecorationBreak)
            assertEquals(CssBoxDecorationBreak.Other, initial.style.webkitBoxDecorationBreak)
        }
    }

    @Test
    fun `未知值和revert保留获胜标准键不会回退前缀`() {
        for (value in listOf("unknown", "normal", "revert", "revert-layer", "slice clone")) {
            val result = styledChild(child = "box-decoration-break:slice;box-decoration-break:$value;-webkit-box-decoration-break:clone")
            assertEquals(CssBoxDecorationBreak.Other, result.style.boxDecorationBreak, value)
            assertEquals(CssBoxDecorationBreak.Clone, result.style.webkitBoxDecorationBreak, value)
        }
        val prefix = styledChild(child = "-webkit-box-decoration-break:slice;-webkit-box-decoration-break:revert")
        assertNull(prefix.style.boxDecorationBreak)
        assertEquals(CssBoxDecorationBreak.Other, prefix.style.webkitBoxDecorationBreak)
        val cascade = CssCascade()
        cascade.add(parseCssDeclarations("box-decoration-break:slice;display:block"), CssOrigin.UserAgent)
        cascade.add(parseCssDeclarations("box-decoration-break:revert;display:revert"), CssOrigin.Author)
        val result = CssStyleComputer(cascade, ComputedCss(CssStyle(), null), null, DEFAULT_FONT_SIZE).compute().style
        assertEquals(CssBoxDecorationBreak.Other, result.boxDecorationBreak)
        assertEquals(CssDisplay.Block, result.display, "其他属性的通用revert行为保持")
    }

    @Test
    fun `大小写空声明与阅读覆盖保留装饰策略及原始来源`() {
        val css = "p { BOX-DECORATION-BREAK:CLONE; -WEBKIT-BOX-DECORATION-BREAK:SLICE; box-decoration-break: }"
        val authored = styledChild(css)
        val reading = styledChild(css, reader = CssReaderStyle(fontSize = 22f, lineHeightMultiplier = 1.8f))
        assertEquals(CssBoxDecorationBreak.Clone, authored.style.boxDecorationBreak)
        assertEquals(CssBoxDecorationBreak.Slice, authored.style.webkitBoxDecorationBreak)
        assertEquals(authored.style.boxDecorationBreak, reading.style.boxDecorationBreak)
        assertEquals(authored.style.webkitBoxDecorationBreak, reading.style.webkitBoxDecorationBreak)
        assertEquals(authored.children, reading.children)
        assertEquals(listOf(0, 0, 0), reading.sourcePath)
        assertNull(styledChild(child = "webkit-box-decoration-break:clone").style.webkitBoxDecorationBreak,
            "无连字符的未知属性不能误认为厂商前缀")
    }
}

private fun styledChild(
    css: String = "", parent: String = "", child: String = "", reader: CssReaderStyle? = null,
): StyledElement {
    val element = EpubElement("p", mapOf("id" to "child", "style" to child), listOf(EpubText("前😀后")))
    val container = EpubElement("div", mapOf("style" to parent), listOf(element))
    val root = EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(container))))
    val chapter = EpubChapter(0, "OPS/chapter.xhtml", root, listOf(EpubStyleSheet("OPS/book.css", css)))
    val styled = prepareChapterStyles(chapter, readerStyle = reader).root
    return ((styled.children.single() as StyledElement).children.single() as StyledElement).children.single() as StyledElement
}
