package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CssTextCombineUprightTest {
    @Test
    fun `三种合法作者值大小写与空白走正式样式入口`() {
        assertEquals(CssTextCombineUpright.None, CssStyle().textCombineUpright)
        for ((value, expected) in listOf("none" to CssTextCombineUpright.None,
            "all" to CssTextCombineUpright.All, "digits" to CssTextCombineUpright.Digits,
            " \tDIGITS\n " to CssTextCombineUpright.Digits)) {
            val element = styledCombineChild(parent = "writing-mode:vertical-rl;text-orientation:upright",
                child = "TEXT-COMBINE-UPRIGHT:$value")
            assertEquals(expected, element.style.textCombineUpright, value)
            assertEquals(expected, styledCombineChild(child = "-webkit-text-combine:$value").style.textCombineUpright)
            assertEquals(CssWritingMode.VerticalRl, element.style.writingMode)
            assertEquals(CssTextOrientation.Upright, element.style.textOrientation)
        }
    }

    @Test
    fun `继承初值与全局关键字沿用现有级联合同`() {
        assertEquals(CssTextCombineUpright.None, styledCombineChild().style.textCombineUpright)
        for ((value, expected) in listOf("all" to CssTextCombineUpright.All, "digits" to CssTextCombineUpright.Digits)) {
            val parent = "text-combine-upright:$value"
            assertEquals(expected, styledCombineChild(parent = parent).style.textCombineUpright)
            for (keyword in listOf("inherit", "unset")) {
                assertEquals(expected, styledCombineChild(parent = parent,
                    child = "text-combine-upright:$keyword").style.textCombineUpright, keyword)
            }
            for (reset in listOf("none", "initial")) {
                assertEquals(CssTextCombineUpright.None, styledCombineChild(parent = parent,
                    child = "text-combine-upright:$reset").style.textCombineUpright, reset)
            }
        }
    }

    @Test
    fun `非法值不覆盖先前合法声明或继承值`() {
        for (value in listOf("digits 2", "digits 4", "digits 5", "all none", "none all", "all all",
            "inherit all", "normal", "0", "revert-layer", "unknown", "")) {
            val child = "text-combine-upright:all;text-combine-upright:$value !important"
            assertEquals(CssTextCombineUpright.All, styledCombineChild(child = child).style.textCombineUpright, value)
            assertEquals(CssTextCombineUpright.Digits, styledCombineChild(parent = "text-combine-upright:digits",
                child = "text-combine-upright:$value").style.textCombineUpright, value)
        }
        assertEquals(CssTextCombineUpright.None, styledCombineChild(child = "-webkit-text-combine:all none").style.textCombineUpright)
    }

    @Test
    fun `重要性特异性声明顺序与行内优先级决定获胜值`() {
        val specificity = styledCombineChild("p { text-combine-upright:all } #child { text-combine-upright:digits }")
        assertEquals(CssTextCombineUpright.Digits, specificity.style.textCombineUpright)
        val later = styledCombineChild(child = "text-combine-upright:all;text-combine-upright:digits")
        assertEquals(CssTextCombineUpright.Digits, later.style.textCombineUpright)
        val important = styledCombineChild("p { text-combine-upright:all !important }", child = "text-combine-upright:none")
        assertEquals(CssTextCombineUpright.All, important.style.textCombineUpright)
        val inline = styledCombineChild("#child { text-combine-upright:none !important }",
            child = "text-combine-upright:digits !important;text-combine-upright:all")
        assertEquals(CssTextCombineUpright.Digits, inline.style.textCombineUpright)
    }

    @Test
    fun `revert回退UA获胜值缺少UA值时继承父级`() {
        val parent = ComputedCss(CssStyle(textCombineUpright = CssTextCombineUpright.Digits), null)
        val cascade = CssCascade()
        cascade.add(parseCssDeclarations("text-combine-upright:all"), CssOrigin.UserAgent)
        cascade.add(parseCssDeclarations("text-combine-upright:none;text-combine-upright:revert"), CssOrigin.Author)
        val result = CssStyleComputer(cascade, parent, null, DEFAULT_FONT_SIZE).compute().style
        assertEquals(CssTextCombineUpright.All, result.textCombineUpright)
        val withoutUa = styledCombineChild(parent = "text-combine-upright:digits",
            child = "text-combine-upright:all;text-combine-upright:revert")
        assertEquals(CssTextCombineUpright.Digits, withoutUa.style.textCombineUpright)
    }

    @Test
    fun `阅读覆盖与伪元素保留作者值和原文来源`() {
        val css = "#child::before { content:'2024';text-combine-upright:all }"
        val authored = styledCombineChild(css, parent = "text-combine-upright:digits")
        val reading = styledCombineChild(css, parent = "text-combine-upright:digits",
            reader = CssReaderStyle(fontSize = 22f, lineHeightMultiplier = 1.8f))
        assertEquals(CssTextCombineUpright.Digits, authored.style.textCombineUpright)
        assertEquals(authored.style.textCombineUpright, reading.style.textCombineUpright)
        assertEquals(listOf(0, 0, 0), reading.sourcePath)
        assertEquals(authored.children.filterIsInstance<StyledText>(), reading.children.filterIsInstance<StyledText>())
        val generated = reading.children.filterIsInstance<StyledElement>().single()
        assertEquals(StyledElementSource.Before, generated.source)
        assertEquals(CssTextCombineUpright.All, generated.style.textCombineUpright)
        assertNull(generated.sourcePath)
    }
}

private fun styledCombineChild(
    css: String = "", parent: String = "", child: String = "", reader: CssReaderStyle? = null,
): StyledElement {
    val element = EpubElement("p", mapOf("id" to "child", "style" to child), listOf(EpubText("前2024😀后")))
    val container = EpubElement("div", mapOf("style" to parent), listOf(element))
    val root = EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(container))))
    val chapter = EpubChapter(0, "OPS/combine.xhtml", root, listOf(EpubStyleSheet("OPS/combine.css", css)))
    val styled = prepareChapterStyles(chapter, readerStyle = reader).root
    return ((styled.children.single() as StyledElement).children.single() as StyledElement).children.single() as StyledElement
}
