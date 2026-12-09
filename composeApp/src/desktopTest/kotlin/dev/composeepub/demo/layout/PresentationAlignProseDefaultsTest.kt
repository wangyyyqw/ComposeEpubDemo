package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.StyledElement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** HTML align 仍参与作者树计算，但按冻结 UA 提示处理，不屏蔽正式正文默认。 */
class PresentationAlignProseDefaultsTest {
    private val harness = ProseSpacingDefaultsHarness()
    private val text = "甲乙丙丁戊己庚辛壬癸".repeat(6)

    @Test
    fun `长正文align展示提示在正式分页中等价于显式justify与trimAll`() {
        for (reader in listOf(null, CssReaderStyle(fontSize = 20f, lineHeightMultiplier = null))) {
            for ((value, align) in listOf("left" to CssTextAlign.Left, "center" to CssTextAlign.Center,
                "right" to CssTextAlign.Right)) {
                val body = "<p align='$value'>$text</p>"
                val actual = harness.fixture(body, reader = reader)
                val authorStyle = paragraph(actual.styled).style
                assertEquals(align, authorStyle.textAlign, value)
                assertFalse(authorStyle.hasDeclaredTextAlign, value)
                val expected = harness.fixture(body,
                    "p{text-align:justify;text-spacing-trim:trim-all}", reader = reader)
                assertEquivalent(expected, actual, value)
                assertProseSpacingSource(actual, text)
            }
        }
    }

    @Test
    fun `Raw仍保留align提示而作者对齐继续屏蔽正式默认`() {
        val body = "<p align='center'>$text</p>"
        val raw = harness.fixture(body, contract = ChapterLayoutContract.RawViewport)
        val explicit = harness.fixture(body, "p{text-align:center}", contract = ChapterLayoutContract.RawViewport)
        assertEquivalent(explicit, raw)
        val publication = harness.fixture(body)
        assertTrue(raw.lines.first().rect.left > publication.lines.first().rect.left)
        val authored = harness.fixture(body, "p{text-align:left}")
        val expected = harness.fixture(body, "p{text-align:left;text-spacing-trim:trim-all}")
        assertTrue(paragraph(authored.styled).style.hasDeclaredTextAlign)
        assertEquivalent(expected, authored)
        assertProseSpacingSource(raw, text)
        assertProseSpacingSource(authored, text)
    }

    private fun paragraph(root: StyledElement): StyledElement = root.children.filterIsInstance<StyledElement>()
        .single { it.tag == "body" }.children.filterIsInstance<StyledElement>().single { it.tag == "p" }

    private fun assertEquivalent(expected: ProseSpacingFixture, actual: ProseSpacingFixture, message: String = "") {
        assertEquals(expected.pages.map { it.firstOffset to it.endOffset },
            actual.pages.map { it.firstOffset to it.endOffset }, message)
        assertEquals(expected.lines.map { Triple(it.firstOffset, it.endOffset, it.rect) },
            actual.lines.map { Triple(it.firstOffset, it.endOffset, it.rect) }, message)
        assertEquals(expected.lines.map { it.spacing?.fingerprint },
            actual.lines.map { it.spacing?.fingerprint }, message)
    }
}
