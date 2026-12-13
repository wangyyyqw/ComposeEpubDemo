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
    fun `正式reader字号长正文补齐余量且断点和CFI保持不变`() {
        // 整数视口中的作者盒保留 Flutter 的实际小数内容宽，直接使用原 0.1px 容差。
        val author = "body{font-size:16px}.prose{width:325.6266667px;font-size:0.8em;text-indent:2em;" +
            "text-align:left;text-spacing-trim:space-all}"
        val result = harness.fixture(
            "<p class='prose'>$prose</p>",
            author,
            width = 326,
            reader = CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 1.6f),
        )
        val natural = harness.fixture(
            "<p class='prose'>$prose</p>",
            author + ".prose{letter-spacing:0px}",
            width = 326,
            reader = CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 1.6f),
        )
        assertEquals(prose, result.pages.joinToString("") { it.sourceText })
        assertEquals(listOf(21, 44, 60), result.lines.map { it.endOffset },
            result.lines.joinToString { "end=${it.endOffset},text='${it.textLayout.layoutInput.text.text}',w=${it.rect.width},indent=${it.textLayout.layoutInput.style.textIndent}" })
        assertEquals(result.lines.map { it.firstOffset to it.endOffset },
            natural.lines.map { it.firstOffset to it.endOffset })
        assertEquals(result.lines.map { it.firstCfi to it.endCfi },
            natural.lines.map { it.firstCfi to it.endCfi })
        assertProseSpacingSource(result, prose)
        assertTrue(result.lines.dropLast(1).all { !it.spacing?.justifyGaps.isNullOrEmpty() })
        assertTrue(result.lines.last().spacing?.justifyGaps.orEmpty().isEmpty())
        assertEquals(13.6f, result.lines.first().textLayout.layoutInput.style.fontSize.value, .01f)
        for (index in 0..1) {
            assertEquals(12.82654f, result.lines[index].rect.width - natural.lines[index].rect.width, .1f)
        }
        assertEquals(0f, result.lines.last().rect.width - natural.lines.last().rect.width, .01f)
    }

    @Test
    fun 统一正字距只补齐非末行且显式词距和混合字距仍禁止() {
        val css = "body{font-size:16px}div{letter-spacing:1px}p{font-size:.8em;text-align:left;" +
            "text-indent:2em;text-spacing-trim:space-all}"
        fun sample(extra: String = "") = harness.fixture("<div><p><span>$prose</span></p></div>",
            css + extra, width = 344, reader = CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 1.6f))
        val filled = sample()
        val natural = sample("p{word-spacing:normal}")
        assertTrue(filled.lines.dropLast(1).any { !it.spacing?.justifyGaps.isNullOrEmpty() })
        assertTrue(filled.lines.last().spacing?.justifyGaps.isNullOrEmpty())
        assertEquals(natural.lines.map { it.firstCfi to it.endCfi }, filled.lines.map { it.firstCfi to it.endCfi })
        assertProseSpacingSource(filled, prose)
        for (result in listOf(natural, sample("span{letter-spacing:0}"), sample("p{text-justify:auto}"))) {
            assertTrue(result.lines.all { it.spacing?.justifyGaps.isNullOrEmpty() })
        }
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
