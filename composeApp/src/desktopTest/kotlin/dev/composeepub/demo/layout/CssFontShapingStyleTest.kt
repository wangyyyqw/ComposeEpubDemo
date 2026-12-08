package dev.composeepub.demo.layout

import androidx.compose.ui.text.font.FontFamily
import dev.composeepub.demo.css.CssFontKerning
import dev.composeepub.demo.css.CssFontVariantCaps
import dev.composeepub.demo.css.CssStyle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CssFontShapingStyleTest {
    @Test
    fun `caps与kerning映射到跨度样式的OpenType特性`() {
        val cases = listOf(
            CssFontVariantCaps.Normal to null,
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
        assertNull(CssStyle().toSpanStyle(null, FontFamily.Serif).fontFeatureSettings)
        assertEquals("kern 0", CssStyle(fontKerning = CssFontKerning.None)
            .toSpanStyle(null, FontFamily.Serif).fontFeatureSettings)
        assertEquals("smcp, kern 0", CssStyle(fontVariantCaps = CssFontVariantCaps.SmallCaps,
            fontKerning = CssFontKerning.None).toSpanStyle(null, FontFamily.Serif).fontFeatureSettings)
    }
}
