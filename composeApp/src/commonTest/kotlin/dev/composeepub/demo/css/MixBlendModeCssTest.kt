package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals

class MixBlendModeCssTest {
    /** 冻结实现对省略值实际取父值，与 CSS 标准定义的继承性不同。 */
    @Test
    fun `mix-blend-mode 解析六种模式且冻结行为默认继承`() {
        val modes = mapOf(
            "normal" to CssMixBlendMode.Normal,
            "multiply" to CssMixBlendMode.Multiply,
            "screen" to CssMixBlendMode.Screen,
            "overlay" to CssMixBlendMode.Overlay,
            "darken" to CssMixBlendMode.Darken,
            "lighten" to CssMixBlendMode.Lighten,
        )
        for ((raw, expected) in modes) {
            val outer = style(".outer { mix-blend-mode:$raw }").find("div")
            assertEquals(expected, outer.style.mixBlendMode)
            assertEquals(expected, outer.find("span").style.mixBlendMode)
        }
    }

    @Test
    fun `非法值与 initial 回到 normal 且大小写不敏感`() {
        assertEquals(
            CssMixBlendMode.Normal,
            style(".outer { mix-blend-mode:bogus }").find("div").style.mixBlendMode,
        )
        assertEquals(
            CssMixBlendMode.Multiply,
            style(".outer { mix-blend-mode:MULTIPLY }").find("div").style.mixBlendMode,
        )
        assertEquals(
            CssMixBlendMode.Normal,
            style(".outer { mix-blend-mode:screen; mix-blend-mode:initial }").find("div").style.mixBlendMode,
        )
    }

    @Test
    fun `无效声明不覆盖此前合法值`() {
        assertEquals(
            CssMixBlendMode.Multiply,
            style(".outer { mix-blend-mode:multiply; mix-blend-mode:bogus }").find("div").style.mixBlendMode,
        )
        assertEquals(
            CssMixBlendMode.Screen,
            style(".outer { mix-blend-mode:screen } .outer span { mix-blend-mode:bogus }")
                .find("span").style.mixBlendMode,
        )
    }

    @Test
    fun `unset与revert按冻结行为回退父值且initial重置`() {
        val unset = style(
            ".outer { mix-blend-mode:darken } .outer span { mix-blend-mode:unset }",
        ).find("span")
        assertEquals(CssMixBlendMode.Darken, unset.style.mixBlendMode)

        val reverted = style(
            ".outer { mix-blend-mode:screen } .outer span { mix-blend-mode:revert }",
        ).find("span")
        assertEquals(CssMixBlendMode.Screen, reverted.style.mixBlendMode)

        val initial = style(
            ".outer { mix-blend-mode:darken } .outer span { mix-blend-mode:initial }",
        ).find("span")
        assertEquals(CssMixBlendMode.Normal, initial.style.mixBlendMode)
    }

    @Test
    fun `显式 inherit 继承父级 mix-blend-mode`() {
        val child = style(
            ".outer { mix-blend-mode:darken } .outer span { mix-blend-mode:inherit }",
        ).find("span")
        assertEquals(CssMixBlendMode.Darken, child.style.mixBlendMode)
    }

    private fun style(css: String): StyledElement {
        val box = EpubElement("div", mapOf("class" to "outer"), listOf(
            EpubElement("span", emptyMap(), listOf(EpubText("混合模式"))),
        ))
        val chapter = EpubChapter(
            0, "OPS/mix-blend-mode.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(box)))),
            listOf(EpubStyleSheet("OPS/style.css", css)),
        )
        return styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null)
    }

    private fun StyledElement.find(tag: String): StyledElement =
        if (this.tag == tag) this
        else children.filterIsInstance<StyledElement>().firstNotNullOf { it.find(tag) }
}
