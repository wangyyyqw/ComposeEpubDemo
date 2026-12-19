package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals

class OpacityCssTest {
    @Test
    fun `opacity 默认值为1并按数字钳制`() {
        assertEquals(1f, styled("").find("div").style.opacity)
        assertEquals(.5f, styled(".outer { opacity: .5 }").find("div").style.opacity)
        assertEquals(1f, styled(".outer { opacity: 2 }").find("div").style.opacity)
        assertEquals(0f, styled(".outer { opacity: -0.25 }").find("div").style.opacity)
    }

    @Test
    fun `opacity 不继承但支持显式 inherit`() {
        val root = styled(".outer { opacity: .5 } .inner { opacity: .4 }").find("div")
        assertEquals(.5f, root.style.opacity)
        assertEquals(.4f, root.find("span").style.opacity)
        val inherited = styled(".outer { opacity: .5 } .inner { opacity: inherit }").find("div").find("span")
        assertEquals(.5f, inherited.style.opacity)
    }

    @Test
    fun `非法 opacity 不覆盖已有有效声明`() {
        val style = styled(".outer { opacity: .3; opacity: 50 % }").find("div").style
        assertEquals(.3f, style.opacity)
    }

    @Test
    fun 百分比透明度使用同一套级联和钳制规则() {
        assertEquals(.375f, styled(".outer { opacity:.3; opacity:37.5% }").find("div").style.opacity)
        assertEquals(0f, styled(".outer { opacity:-5% }").find("div").style.opacity)
        assertEquals(1f, styled(".outer { opacity:125% }").find("div").style.opacity)
    }

    private fun styled(css: String): StyledElement {
        val box = EpubElement("div", mapOf("class" to "outer"), listOf(
            EpubElement("span", mapOf("class" to "inner"), listOf(EpubText("半透明"))),
        ))
        val chapter = EpubChapter(
            0, "OPS/book.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(box)))),
            listOf(EpubStyleSheet("OPS/style.css", css)),
        )
        return styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null)
    }

    private fun StyledElement.find(tag: String): StyledElement =
        if (this.tag == tag) this
        else children.filterIsInstance<StyledElement>().firstNotNullOf { it.find(tag) }
}
