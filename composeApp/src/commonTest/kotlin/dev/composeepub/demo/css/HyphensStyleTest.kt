package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals

class HyphensStyleTest {
    @Test
    fun `默认manual且非法赢家继承而不恢复较早none`() {
        assertEquals(CssHyphens.Manual, style("").style.hyphens)
        for ((value, expected) in listOf("" to CssHyphens.Auto, "inherit" to CssHyphens.Auto,
            "unset" to CssHyphens.Auto, "initial" to CssHyphens.Manual, "none" to CssHyphens.None,
            "manual" to CssHyphens.Manual, "AuTo" to CssHyphens.Auto, "invalid" to CssHyphens.Auto,
            "revert" to CssHyphens.Auto)) {
            val child = if (value.isEmpty()) "" else "p{hyphens:none}#target{hyphens:$value}"
            assertEquals(expected, style("body{hyphens:auto}$child").style.hyphens, value)
        }
    }

    @Test
    fun `两种前缀别名与标准属性共同级联且变量重要声明保留原文`() {
        for (property in listOf("hyphens", "-epub-hyphens", "-webkit-hyphens")) {
            val element = style("body{--hy:none;hyphens:auto}p{$property:var(--hy)!important}", "hyphens:manual")
            assertEquals(CssHyphens.None, element.style.hyphens, property)
            assertEquals("ab\u00ADcd", element.children.filterIsInstance<StyledText>().single().text)
        }
        assertEquals(CssHyphens.Auto, style("p{-epub-hyphens:none;-webkit-hyphens:manual;hyphens:auto}").style.hyphens)
    }

    private fun style(css: String, inline: String = ""): StyledElement {
        val p = EpubElement("p", mapOf("id" to "target", "style" to inline), listOf(EpubText("ab\u00ADcd")))
        val html = EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(p))))
        val styled = styleChapter(EpubChapter(0, "OPS/text.xhtml", html, listOf(EpubStyleSheet("OPS/text.xhtml", css))))
        return (styled.children.filterIsInstance<StyledElement>().single()).children.filterIsInstance<StyledElement>().single()
    }
}
