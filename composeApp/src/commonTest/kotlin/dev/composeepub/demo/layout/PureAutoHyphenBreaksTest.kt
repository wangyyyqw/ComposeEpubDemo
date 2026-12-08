package dev.composeepub.demo.layout

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class PureAutoHyphenBreaksTest {
    @Test
    fun `whole original word breakpoints produce LF and retain source UTF16 boundaries`() {
        val plan = plan("hyphenation", width = 50f)
        assertEquals("hy\nphen\nation", plan.text)
        assertEquals(setOf(2, 7), plan.points)
        val map = checkNotNull(plan.map)
        assertEquals(listOf(0, 1, 2, 2, 3, 4, 5, 6, 6, 7, 8, 9, 10, 11),
            (0..plan.text.length).map { map.sourceAt(it) })
        assertEquals(listOf(0, 1, 2, 4, 5, 6, 7, 9, 10, 11, 12), (0..10).map(map::displayAt))
    }

    @Test
    fun `width allowance is exactly half a pixel and earliest syllable may overflow`() {
        assertEquals("hy\nphenation", plan("hyphenation", width = 30.5f).text)
        assertEquals("hyphenation", plan("hyphenation", width = 29.49f).text)
    }

    @Test
    fun `natural break skips only ASCII horizontal whitespace and keeps CRLF mapping`() {
        val source = "one   two\r\nthree"
        val plan = plan(source, width = 70f)
        assertEquals("one\ntwo\r\nthree", plan.text)
        assertEquals(emptySet(), plan.points)
        val map = checkNotNull(plan.map)
        assertEquals(3, map.sourceAt(4), "LF boundary remains at the original word end")
        assertEquals(7, map.sourceAt(5), "the next glyph maps past all skipped ASCII spaces")
        assertEquals(source.length, map.sourceAt(plan.text.length))
    }

    @Test
    fun `cancellation while finding original word syllables leaves retry independent`() {
        var checks = 0
        assertFailsWith<IllegalStateException> {
            pureAutomaticHyphenPlan("demonstration", 60f, 60f, 10f, { it.length * 10f }) {
                if (++checks == 5) error("cancel")
            }
        }
        assertEquals("demon\nstra\ntion", plan("demonstration", width = 60f).text)
    }

    private fun plan(text: String, width: Float) = pureAutomaticHyphenPlan(
        text = text,
        width = width,
        firstLineWidth = width,
        hyphenAdvance = 10f,
        measureText = { it.length * 10f },
        checkCancellation = {},
    )
}
