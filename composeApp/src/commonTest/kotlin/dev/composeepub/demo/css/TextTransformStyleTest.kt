package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals

class TextTransformStyleTest {
    @Test
    fun `继承初值非法赢家与revert按冻结真实级联保留父计算值`() {
        val values = listOf(
            "" to CssTextTransform.Uppercase,
            "inherit" to CssTextTransform.Uppercase,
            "unset" to CssTextTransform.Uppercase,
            "initial" to CssTextTransform.None,
            "none" to CssTextTransform.None,
            "lowercase" to CssTextTransform.Lowercase,
            "capitalize" to CssTextTransform.Capitalize,
            "  UpPeRcAsE  " to CssTextTransform.Uppercase,
            "invalid" to CssTextTransform.Uppercase,
            "revert" to CssTextTransform.Uppercase,
        )
        for ((value, mode) in values) {
            val rule = if (value.isEmpty()) "" else "#target{text-transform:$value}"
            val earlier = if (value.isEmpty()) "" else "p{text-transform:lowercase}"
            assertEquals(mode, style("body{text-transform:uppercase}$earlier$rule")
                .find("p").style.textTransform, value)
        }
        assertEquals(CssTextTransform.None, style("").find("p").style.textTransform)
    }

    @Test
    fun `作者变量重要声明和行内子样式仍真实计算但不改原始文本`() {
        val root = style("body{--case:uppercase}p{text-transform:var(--case)!important}" +
            "span{text-transform:lowercase}", "text-transform:capitalize")
        assertEquals(CssTextTransform.Uppercase, root.find("p").style.textTransform)
        assertEquals(CssTextTransform.Lowercase, root.find("span").style.textTransform)
        assertEquals("AbC", root.find("span").children.filterIsInstance<StyledText>().single().text)
    }

    private fun style(css: String, inline: String = ""): StyledElement {
        val p = EpubElement("p", mapOf("id" to "target", "style" to inline), listOf(
            EpubElement("span", emptyMap(), listOf(EpubText("AbC"))),
        ))
        val root = EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(p))))
        return styleChapter(EpubChapter(0, "OPS/text.xhtml", root, listOf(EpubStyleSheet("OPS/text.xhtml", css))))
    }

    private fun StyledElement.find(tag: String): StyledElement = if (this.tag == tag) this else
        children.filterIsInstance<StyledElement>().firstNotNullOf { runCatching { it.find(tag) }.getOrNull() }
}
