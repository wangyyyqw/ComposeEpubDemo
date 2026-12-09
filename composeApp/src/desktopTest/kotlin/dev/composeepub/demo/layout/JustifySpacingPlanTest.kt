package dev.composeepub.demo.layout

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 同字节墨玉字体经正式 EPUB 分页，间隙计划与冻结 Flutter 对齐入口一致。 */
class JustifySpacingPlanTest {
    private val harness = ProseSpacingDefaultsHarness()
    private val text = "甲乙丙！丁戊己？庚辛壬。"

    @Test
    fun `trimAll自然恰好满行仍记录合法间隙且保留压缩计划`() {
        val result = harness.fixture("<p>$text</p>",
            "p{text-align:justify;text-spacing-trim:trim-all}", width = 72)
        assertEquals(listOf(4, 8, 12), result.lines.map { it.endOffset })
        for (line in result.lines.dropLast(1)) {
            val spacing = assertNotNull(line.spacing)
            assertEquals(listOf(0, 1), spacing.justifyGaps)
            assertEquals(setOf(2), spacing.lockedGaps)
            assertEquals(setOf(3), spacing.glyphs.keys)
            assertEquals(8f, spacing.glyphs.getValue(3).reduction, .01f)
            assertEquals(4f, spacing.endTrim, .01f)
        }
        for (line in result.lines) {
            assertEquals(72f, line.rect.width, .05f)
            assertEquals(72f, line.textLayout.spacingWidth(), .05f)
            assertEquals(32f, line.rect.height, .05f)
        }
        assertProseSpacingSource(result, text)
    }

    @Test
    fun `全宽与初始挤压值无标点计划时仍记录实际拉伸间隙和来源`() {
        for (mode in listOf("space-all", "initial")) {
            val result = harness.fixture("<p>$text</p>",
                "p{text-align:justify;text-spacing-trim:$mode}", width = 72)
            assertEquals(listOf(2, 5, 8, 10, 12), result.lines.map { it.endOffset }, mode)
            val expected = listOf(listOf(0), listOf(0, 1), listOf(0, 1), listOf(0))
            for ((line, gaps) in result.lines.dropLast(1).zip(expected)) {
                val spacing = assertNotNull(line.spacing, mode)
                assertEquals(gaps, spacing.justifyGaps, mode)
                assertTrue(spacing.glyphs.isEmpty(), mode)
                assertTrue(spacing.lockedGaps.isEmpty(), mode)
                assertEquals(72f, line.rect.width, .05f, mode)
                assertEquals(72f, line.textLayout.spacingWidth(), .05f, mode)
                assertTrue(line.textLayout.layoutInput.text.spanStyles.any {
                    it.item.letterSpacing.isSp && it.item.letterSpacing.value > 0f
                }, mode)
            }
            assertProseSpacingSource(result, text)
        }
    }

    @Test
    fun `普通justify末行不补间隙且保留自然宽度`() {
        val source = "甲乙丙丁戊"
        val result = harness.fixture("<p>$source</p>",
            "p{text-align:justify;text-spacing-trim:space-all}", width = 72)
        assertEquals(listOf(3, 5), result.lines.map { it.endOffset })
        assertEquals(listOf(0, 1), assertNotNull(result.lines.first().spacing).justifyGaps)
        val last = result.lines.last()
        assertTrue(last.spacing?.justifyGaps.orEmpty().isEmpty())
        assertEquals(40f, last.rect.width, .05f)
        // 未重测的末行仍共享整段 TLR，只读取末行自身的字形范围。
        val boxes = (last.layoutStart until last.layoutEnd).map(last.textLayout::getBoundingBox)
        assertEquals(40f, boxes.maxOf { it.right } - boxes.minOf { it.left }, .05f)
        assertTrue(last.textLayout.layoutInput.text.spanStyles.none {
            it.item.letterSpacing.isSp && it.item.letterSpacing.value > 0f
        })
        assertProseSpacingSource(result, source)
    }
}
