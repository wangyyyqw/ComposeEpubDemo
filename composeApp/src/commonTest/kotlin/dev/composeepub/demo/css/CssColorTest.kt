package dev.composeepub.demo.css

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CssColorTest {
    @Test
    fun `hsl supports comma modern slash and hue units`() {
        assertEquals(0xFFFF0000u, cssColor("hsl(0, 100%, 50%)"))
        assertEquals(0x8000FF00u, cssColor("hsl(120 100% 50% / 50%)"))
        assertEquals(0x4000FFFFu, cssColor("hsla(0.5turn,100%,50%,25%)"))
        assertEquals(0xFF80FF00u, cssColor("hsl(100grad 100% 50%)"))
    }

    @Test
    fun `hsl clamps channels and normalizes negative hue`() {
        assertEquals(0xFF00FF00u, cssColor("hsl(-240deg, 120%, 50%)"))
        assertEquals(0xFF808080u, cssColor("hsl(1rad 0% 50%)"))
    }

    @Test
    fun `hsl rejects missing percent channels and malformed alpha`() {
        assertNull(cssColor("hsl(120, 1, 50%)"))
        assertNull(cssColor("hsl(120 100% 50% / nope)"))
        assertNull(cssColor("hsl(120 100% 50% / 50% / 20%)"))
    }
}
