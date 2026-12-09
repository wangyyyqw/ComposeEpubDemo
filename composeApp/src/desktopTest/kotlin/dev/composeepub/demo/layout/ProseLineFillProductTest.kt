package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssReaderStyle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 阶段49：验证正式正文行尾补距及其主要资格门禁。 */
class ProseLineFillProductTest {
    private val harness = ProseSpacingDefaultsHarness()
    private val prose = "甲乙丙丁戊己".repeat(10)

    @Test
    fun `正式长正文仅非末行补齐连续汉字间隙`() {
        val result = harness.fixture(
            "<p>$prose</p>",
            "p{text-align:left;text-spacing-trim:space-all}",
            width = 326,
            reader = CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 1.6f),
        )
        assertEquals(prose, result.pages.joinToString("") { it.sourceText })
        assertTrue(result.lines.size >= 3)
        val nonLast = result.lines.dropLast(1)
        assertTrue(nonLast.all { !it.spacing?.justifyGaps.isNullOrEmpty() })
        assertTrue(nonLast.all { it.textLayout.spacingWidth() >= 325.5f })
        assertTrue(result.lines.last().spacing?.justifyGaps.orEmpty().isEmpty())
    }

    @Test
    fun `作者字距和短正文禁止行尾补距`() {
        val spaced = harness.fixture(
            "<p>$prose</p>",
            "p{text-align:left;text-spacing-trim:space-all;word-spacing:1px}",
            width = 326,
            reader = CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 1.6f),
        )
        assertTrue(spaced.lines.all { it.spacing?.justifyGaps.orEmpty().isEmpty() })

        val short = harness.fixture(
            "<p>${prose.take(11)}</p>",
            "p{text-align:left;text-spacing-trim:space-all}",
            width = 326,
            reader = CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 1.6f),
        )
        assertTrue(short.lines.all { it.spacing?.justifyGaps.orEmpty().isEmpty() })
    }
}
