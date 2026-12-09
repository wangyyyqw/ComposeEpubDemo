package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class TextJustifyStyleTest {
    @Test
    fun `冻结十二级联观测和revert非法赢家保持同一计算行为`() {
        val cases = listOf(
            Triple("", "", CssTextJustify.Distribute),
            Triple("p{text-justify:inherit}", "", CssTextJustify.Distribute),
            Triple("p{text-justify:initial}", "", CssTextJustify.Auto),
            Triple("p{text-justify:unset}", "", CssTextJustify.Distribute),
            Triple("p{text-justify:none}", "", CssTextJustify.Distribute),
            Triple("p{text-justify:invalid-a15}", "", CssTextJustify.Distribute),
            Triple("p{text-justify:inter-word}#target{text-justify:none}", "", CssTextJustify.Distribute),
            Triple("p{text-justify:normal}", "", CssTextJustify.Auto),
            Triple("p{text-justify:  InTeR-WoRd  }", "", CssTextJustify.InterWord),
            Triple("p{text-justify:inter-word}#target{text-justify:inter-character}", "", CssTextJustify.InterCharacter),
            Triple("#target{text-justify:distribute}", "text-justify:inter-word", CssTextJustify.InterWord),
            Triple("p{text-justify:inter-word!important}", "text-justify:inter-character", CssTextJustify.InterWord),
            Triple("p{text-justify:inter-word}#target{text-justify:revert}", "", CssTextJustify.Distribute),
        )
        cases.forEachIndexed { index, (css, inline, expected) ->
            val p = styled("body{text-justify:distribute}$css", inline).find("p")
            assertEquals(expected, p.style.textJustify, "级联案例$index")
            assertEquals(index !in setOf(0, 1, 3), p.style.hasExplicitTextJustify)
            assertTrue(p.style.hasAuthoredProseSpacing)
        }
        assertEquals(CssTextJustify.Auto, styled("").find("p").style.textJustify)
        assertFalse(styled("").find("p").style.hasAuthoredProseSpacing)
    }

    @Test
    fun `各正式模式保留为不同计算样式和键且normal归一auto`() {
        val values = listOf("auto", "inter-word", "inter-character", "distribute", "justify-all")
        val styles = values.map { styled("p{text-justify:$it}").find("p").style }
        assertEquals(CssTextJustify.entries, styles.map { it.textJustify })
        assertEquals(styles.size, styles.toSet().size)
        assertEquals(styles.first(), styled("p{text-justify:normal}").find("p").style)
        assertNotEquals(styled("").find("p").style, styles.first())
    }

    @Test
    fun `显式字词距单独记录而不冒充正文对齐声明来源`() {
        val reader = CssReaderStyle()
        val defaults = styled("", reader = reader).find("p").style
        assertEquals(CssTextAlign.Start, defaults.textAlign)
        assertFalse(defaults.hasDeclaredTextAlign)
        assertFalse(defaults.hasDeclaredTextSpacingTrim)
        for (rule in listOf("body{text-justify:auto}", "p{text-justify:auto}", "span{text-justify:auto}",
            "span{text-justify:invalid}", "span{letter-spacing:0}", "span{word-spacing:normal}")) {
            val root = styled(rule, reader = reader)
            assertEquals(CssTextAlign.Start, root.find("p").style.textAlign, rule)
            assertFalse(root.find("p").style.hasDeclaredTextAlign, rule)
            assertFalse(root.find("p").style.hasDeclaredTextSpacingTrim, rule)
            assertTrue(root.find("span").style.hasAuthoredProseSpacing, rule)
        }
        assertEquals(CssTextAlign.Justify,
            styled("p{text-align:justify;text-justify:auto}", reader = reader).find("p").style.textAlign)
    }

    @Test
    fun `末行对齐缺省继承显式auto和initial遵循冻结解析`() {
        assertEquals(null, styled("").find("p").style.textAlignLast)
        for (value in listOf("inherit", "unset", "invalid", "revert")) {
            assertEquals(CssTextAlign.Center,
                styled("body{text-align-last:center}p{text-align-last:$value}").find("p").style.textAlignLast)
        }
        for (value in listOf("auto", "initial")) {
            assertEquals(CssTextAlign.Start,
                styled("body{text-align-last:center}p{text-align-last:$value}").find("p").style.textAlignLast)
        }
    }

    @Test
    fun `根元素inherit和unset没有类型化父值时保留显式身份及auto初值`() {
        for (value in listOf("inherit", "unset")) {
            val root = styled("html{text-justify:$value;text-align-last:$value}", reader = CssReaderStyle())
            assertEquals(CssTextJustify.Auto, root.style.textJustify)
            assertEquals(CssTextAlign.Start, root.style.textAlignLast)
            assertTrue(root.style.hasExplicitTextJustify)
            assertTrue(root.style.hasAuthoredProseSpacing)
            assertEquals(CssTextAlign.Start, root.find("p").style.textAlign)
        }
    }

    private fun styled(css: String, inline: String = "", reader: CssReaderStyle? = null): StyledElement {
        val p = EpubElement("p", mapOf("id" to "target", "style" to inline), listOf(EpubText("普通正文需要保留声明来源并按冻结行为排版。".repeat(4)),
            EpubElement("span", emptyMap(), listOf(EpubText("行内正文")))))
        val root = EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(p))))
        return prepareChapterStyles(EpubChapter(0, "EPUB/text.xhtml", root, listOf(EpubStyleSheet("EPUB/text.xhtml", css))),
            readerStyle = reader).root
    }

    private fun StyledElement.find(tag: String): StyledElement = if (this.tag == tag) this else
        children.filterIsInstance<StyledElement>().firstNotNullOf { runCatching { it.find(tag) }.getOrNull() }
}
