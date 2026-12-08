package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals

class CssTextAutospaceTest {
    @Test
    fun `自动间距声明按冻结初值继承重置和非法赢家计算`() {
        assertEquals(CssTextAutospace.None, styled("").style.textAutospace)
        assertEquals(CssTextAutospace.Normal, styled("body{text-autospace:ideograph-alpha}").style.textAutospace)
        assertEquals(CssTextAutospace.None, styled("body{text-autospace:normal}#target{text-autospace:initial}").style.textAutospace)
        assertEquals(
            CssTextAutospace.Normal,
            styled("body{text-autospace:normal}#target{text-autospace:no-autospace}#target{text-autospace:invalid}").style.textAutospace,
        )
    }

    private fun styled(css: String): StyledElement {
        val paragraph = EpubElement("p", mapOf("id" to "target"), listOf(EpubText("中A")))
        val body = EpubElement("body", emptyMap(), listOf(paragraph))
        val html = EpubElement("html", emptyMap(), listOf(body))
        val chapter = EpubChapter(0, "OPS/text.xhtml", html, listOf(EpubStyleSheet("OPS/text.xhtml", css)))
        return (styleChapter(chapter).children.single() as StyledElement).children.single() as StyledElement
    }
}
