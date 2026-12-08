package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CssFontPropertiesTest {
    @Test
    fun `字体特性继承初值和非法赢家遵循冻结规则`() {
        val inherited = styled("body{font-variant-caps:all-petite-caps;font-kerning:none;font-stretch:125%;font-size-adjust:.6}")
        assertEquals(CssFontVariantCaps.AllPetiteCaps, inherited.style.fontVariantCaps)
        assertEquals(CssFontKerning.None, inherited.style.fontKerning)
        assertEquals(125f, inherited.style.fontStretch)
        assertEquals(.6f, inherited.style.fontSizeAdjust)

        val reset = styled("body{font-variant-caps:small-caps;font-kerning:none;font-stretch:125%;font-size-adjust:.6}#target{font-variant-caps:initial;font-kerning:normal;font-stretch:initial;font-size-adjust:none}")
        assertEquals(CssFontVariantCaps.Normal, reset.style.fontVariantCaps)
        assertEquals(CssFontKerning.Normal, reset.style.fontKerning)
        assertEquals(100f, reset.style.fontStretch)
        assertNull(reset.style.fontSizeAdjust)

        val invalid = styled("body{font-variant-caps:small-caps;font-kerning:none;font-stretch:125%;font-size-adjust:.6}#target{font-variant-caps:nope;font-kerning:nope;font-stretch:220%;font-size-adjust:-1}")
        assertEquals(CssFontVariantCaps.SmallCaps, invalid.style.fontVariantCaps)
        assertEquals(CssFontKerning.None, invalid.style.fontKerning)
        assertEquals(125f, invalid.style.fontStretch)
        assertEquals(.6f, invalid.style.fontSizeAdjust)
    }

    @Test
    fun `font简写解析caps拉伸并重置未写属性`() {
        val element = styled("body{font-variant-caps:petite-caps;font-stretch:150%;font-size-adjust:.7}#target{font:italic 600 small-caps condensed 18px/1.25 serif}")
        assertEquals(true, element.style.italic)
        assertEquals(600, element.style.fontWeight)
        assertEquals(CssFontVariantCaps.SmallCaps, element.style.fontVariantCaps)
        assertEquals(75f, element.style.fontStretch)
        assertNull(element.style.fontSizeAdjust)
        assertEquals(18f, element.style.fontSize)

        val defaults = styled("#target{font:normal 16px serif}")
        assertEquals(CssFontVariantCaps.Normal, defaults.style.fontVariantCaps)
        assertEquals(100f, defaults.style.fontStretch)
        assertNull(defaults.style.fontSizeAdjust)
    }

    private fun styled(css: String): StyledElement {
        val paragraph = EpubElement("p", mapOf("id" to "target"), listOf(EpubText("Abc")))
        val body = EpubElement("body", emptyMap(), listOf(paragraph))
        val html = EpubElement("html", emptyMap(), listOf(body))
        val chapter = EpubChapter(0, "OPS/text.xhtml", html, listOf(EpubStyleSheet("OPS/text.xhtml", css)))
        return (styleChapter(chapter).children.single() as StyledElement).children.single() as StyledElement
    }
}
