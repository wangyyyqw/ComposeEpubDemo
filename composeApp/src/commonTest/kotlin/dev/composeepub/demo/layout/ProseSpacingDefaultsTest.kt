package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.CssTextSpacingTrim
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** 冻结正文分类与最终行内继承；作者树经正式样式入口后才交给投影。 */
class ProseSpacingDefaultsTest {
    private val prose = "普通正文需要保留作者语义并且独立补齐默认排版。".repeat(3)

    @Test
    fun `作者对齐与标点挤压分别屏蔽自己的默认值`() {
        val cases = listOf(
            Triple("", CssTextAlign.Justify, CssTextSpacingTrim.TrimAll),
            Triple("body{text-align:left}", CssTextAlign.Left, CssTextSpacingTrim.TrimAll),
            Triple("#target{text-align:initial}", CssTextAlign.Start, CssTextSpacingTrim.TrimAll),
            Triple("body{text-spacing-trim:space-all}", CssTextAlign.Justify, CssTextSpacingTrim.Normal),
            Triple("#target{text-spacing-trim:invalid}", CssTextAlign.Justify, CssTextSpacingTrim.TrimAdjacent),
        )
        for ((css, align, trim) in cases) {
            val style = projected(paragraph(), css).find("target").style
            assertEquals(align, style.textAlign, css)
            assertEquals(trim, style.textSpacingTrim, css)
        }
    }

    @Test
    fun `只有绘制装饰的多层行内元素继承最终正文默认`() {
        val p = node("p", node("span", node("strong", EpubText(prose),
            attributes = mapOf("id" to "nested")), attributes = mapOf("id" to "paint")),
            attributes = mapOf("id" to "target"))
        val root = projected(p, "#paint{color:red;background:yellow;text-decoration:underline}")
        for (id in listOf("target", "paint", "nested")) assertDefaults(root.find(id).style, id)
    }

    @Test
    fun `行内显式初值保留而其后代读取局部最终值`() {
        val p = node("p", EpubText("前文"), node("span", node("strong", EpubText(prose),
            attributes = mapOf("id" to "nested")), attributes = mapOf("id" to "local")),
            attributes = mapOf("id" to "target"))
        val root = projected(p, "#local{text-align:initial;text-spacing-trim:space-all}")
        assertDefaults(root.find("target").style)
        for (id in listOf("local", "nested")) {
            assertEquals(CssTextAlign.Start, root.find(id).style.textAlign, id)
            assertEquals(CssTextSpacingTrim.Normal, root.find(id).style.textSpacingTrim, id)
        }
    }

    @Test
    fun `排除标签与命名空间语义沿祖先链阻止正文默认`() {
        for (tag in listOf("h1", "li", "td", "pre", "code", "nav", "figcaption")) {
            assertUnchanged(projected(node(tag, paragraph())).find("target").style, tag)
        }
        for ((attribute, value) in listOf("epub:type" to "x:verse", "role" to "doc-footnote",
            "class" to "lead POETRY", "class" to "x:caption")) {
            val ancestor = node("section", paragraph(), attributes = mapOf(attribute to value))
            assertUnchanged(projected(ancestor).find("target").style, "$attribute=$value")
            val local = paragraph().copy(attributes = mapOf("id" to "target", attribute to value))
            assertUnchanged(projected(local).find("target").style, "局部$attribute=$value")
        }
        assertDefaults(projected(paragraph().copy(attributes = mapOf("id" to "target", "class" to "paragraph")))
            .find("target").style)
    }

    @Test
    fun `特殊排版组件和保留容器不获得正文默认`() {
        for (declaration in listOf("direction:rtl", "writing-mode:vertical-rl", "white-space:nowrap",
            "position:absolute", "position:fixed", "float:left", "display:inline-block", "column-count:2",
            "column-width:100px", "initial-letter:2")) {
            assertUnchanged(projected(paragraph(), "#target{$declaration}").find("target").style, declaration)
        }
        for (declaration in listOf("display:flex", "column-count:2", "column-width:100px", "float:left")) {
            val container = node("section", paragraph(), attributes = mapOf("id" to "container"))
            assertUnchanged(projected(container, "#container{$declaration}").find("target").style, declaration)
        }
    }

    @Test
    fun 作者模式带框正文以四十个可见基字区分短题() {
        val css = "#target{border:1px solid transparent}"
        val text = "甲".repeat(40)
        assertUnchanged(projected(paragraph(text), css).find("target").style)
        assertDefaults(projected(paragraph(text + "乙"), css).find("target").style)
    }

    @Test
    fun `短结构块以作者边框与横向内边距判定且阅读覆盖不改变结果`() {
        for (reader in listOf(null, CssReaderStyle(fontSize = 30f))) {
            for (declaration in listOf("border:1px solid transparent", "padding-left:1px", "padding-right:1px")) {
                val short = paragraph("结构短文")
                assertUnchanged(projected(short, "#target{$declaration}", reader).find("target").style, declaration)
                assertDefaults(projected(paragraph(), "#target{$declaration}", reader).find("target").style, declaration)
            }
            for (declaration in listOf("border:0 solid red", "border:1px none red", "padding-left:-1px")) {
                assertDefaults(projected(paragraph("结构短文"), "#target{$declaration}", reader).find("target").style,
                    declaration)
            }
        }
    }

    @Test
    fun `紧凑组件按作者字号与祖先行高判定并保留严格九成边界`() {
        val container = node("section", paragraph(), attributes = mapOf("id" to "container"))
        for (reader in listOf(null, CssReaderStyle(fontSize = 30f, lineHeightMultiplier = 2f))) {
            assertUnchanged(projected(container, "#container{line-height:1}#target{font-size:16px}", reader)
                .find("target").style)
            assertDefaults(projected(container, "#container{line-height:1}#target{font-size:18px}", reader)
                .find("target").style)
            assertDefaults(projected(container, "#container{line-height:1.1}#target{font-size:16px}", reader)
                .find("target").style)
        }
    }

    @Test
    fun `普通源码换行先折叠而BR和保留换行阻止正文默认`() {
        assertDefaults(projected(paragraph("甲乙\n 丙丁\t戊己")).find("target").style)
        val broken = node("p", EpubText("甲乙"), node("br"), EpubText("丙丁"),
            attributes = mapOf("id" to "target"))
        assertUnchanged(projected(broken).find("target").style)
        val preserved = node("p", EpubText("甲乙"), node("span", EpubText("丙\n丁"),
            attributes = mapOf("style" to "white-space:pre-line")), attributes = mapOf("id" to "target"))
        assertUnchanged(projected(preserved).find("target").style)
    }

    @Test
    fun `隐藏结构标签仍按原始选择器子树阻止正文默认`() {
        for (tag in listOf("div", "br")) {
            val hidden = node(tag, attributes = mapOf("id" to "hidden"))
            val content = node("p", EpubText("甲乙"), hidden, EpubText(prose),
                attributes = mapOf("id" to "target"))
            val root = projected(content, "#hidden{display:none}")
            assertUnchanged(root.find("target").style, tag)
        }
    }

    @Test
    fun `跨多层行内提升的块及其后代不会重新获得正文默认`() {
        val inner = node("div", paragraph(), attributes = mapOf("id" to "promoted"))
        val content = node("div", node("span", node("em", inner)), attributes = mapOf("id" to "outer"))
        val root = projected(content)
        for (id in listOf("outer", "promoted", "target")) assertUnchanged(root.find(id).style, id)
    }

    @Test
    fun `关闭阅读器默认两端对齐仍独立补齐标点挤压`() {
        val reader = CssReaderStyle(justifyUnspecifiedProse = false)
        val root = projected(node("p", node("span", EpubText(prose), attributes = mapOf("id" to "paint")),
            attributes = mapOf("id" to "target")), "#paint{color:red}", reader)
        for (id in listOf("target", "paint")) {
            assertEquals(CssTextAlign.Start, root.find(id).style.textAlign, id)
            assertEquals(CssTextSpacingTrim.TrimAll, root.find(id).style.textSpacingTrim, id)
        }
    }

    private fun projected(content: EpubElement, css: String = "", reader: CssReaderStyle? = null): StyledElement {
        val root = node("html", node("body", content))
        val path = "OPS/prose.xhtml"
        val chapter = EpubChapter(0, path, root,
            listOf(EpubStyleSheet(path, "body{font-size:20px;line-height:32px}$css")))
        return applyProseSpacingDefaults(prepareChapterStyles(chapter, baseLineHeight = null, readerStyle = reader).root)
    }

    private fun paragraph(text: String = prose): EpubElement = node("p", EpubText(text), attributes = mapOf("id" to "target"))

    private fun node(tag: String, vararg children: EpubNode, attributes: Map<String, String> = emptyMap()): EpubElement =
        EpubElement(tag, attributes, children.toList())

    private fun StyledElement.find(id: String): StyledElement {
        fun search(node: StyledElement): StyledElement? = if (node.attributes["id"] == id) node else
            node.children.filterIsInstance<StyledElement>().firstNotNullOfOrNull(::search)
        return assertNotNull(search(this), id)
    }

    private fun assertDefaults(style: CssStyle, message: String = "") {
        assertEquals(CssTextAlign.Justify, style.textAlign, message)
        assertEquals(CssTextSpacingTrim.TrimAll, style.textSpacingTrim, message)
    }

    private fun assertUnchanged(style: CssStyle, message: String = "") {
        assertEquals(CssTextAlign.Start, style.textAlign, message)
        assertEquals(CssTextSpacingTrim.TrimAdjacent, style.textSpacingTrim, message)
    }
}
