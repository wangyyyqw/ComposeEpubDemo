package dev.composeepub.demo.layout

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import dev.composeepub.demo.css.CssFontKerning
import dev.composeepub.demo.css.CssFontVariantCaps
import dev.composeepub.demo.css.CssStyle
import kotlin.test.Test
import kotlin.test.assertEquals

class CssFontShapingStyleTest {
    @Test
    fun 苹方回退系统黑体时嵌套粗体只用半粗字形() {
        val style = CssStyle(fontFamilies = listOf("PingFang SC"), fontWeight = 900)
        assertEquals(FontWeight.SemiBold, style.toSpanStyle(null, FontFamily.SansSerif).fontWeight)
        assertEquals(FontWeight.Black, style.toSpanStyle(null, FontFamily.Serif).fontWeight)
        val body = style.copy(fontWeight = 400)
        assertEquals(FontWeight.Normal, body.toSpanStyle(null, FontFamily.SansSerif).fontWeight)
        val other = style.copy(fontFamilies = listOf("sans-serif"))
        assertEquals(FontWeight.Black, other.toSpanStyle(null, FontFamily.SansSerif).fontWeight)
    }

    @Test
    fun `caps与kerning映射到跨度样式的OpenType特性`() {
        val cases = listOf(
            CssFontVariantCaps.Normal to "",
            CssFontVariantCaps.SmallCaps to "smcp",
            CssFontVariantCaps.AllSmallCaps to "smcp, c2sc",
            CssFontVariantCaps.PetiteCaps to "pcap",
            CssFontVariantCaps.AllPetiteCaps to "pcap, c2pc",
            CssFontVariantCaps.Unicase to "unic",
            CssFontVariantCaps.TitlingCaps to "titl",
        )
        for ((caps, expected) in cases) {
            assertEquals(expected, CssStyle(fontVariantCaps = caps).toSpanStyle(null, FontFamily.Serif).fontFeatureSettings)
        }
        assertEquals("", CssStyle().toSpanStyle(null, FontFamily.Serif).fontFeatureSettings)
        assertEquals("kern 0", CssStyle(fontKerning = CssFontKerning.None)
            .toSpanStyle(null, FontFamily.Serif).fontFeatureSettings)
        assertEquals("smcp, kern 0", CssStyle(fontVariantCaps = CssFontVariantCaps.SmallCaps,
            fontKerning = CssFontKerning.None).toSpanStyle(null, FontFamily.Serif).fontFeatureSettings)
    }
}
