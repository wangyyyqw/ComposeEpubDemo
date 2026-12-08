package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssHyphens
import dev.composeepub.demo.css.CssOverflowWrap
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssWordBreak
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 预期取自冻结正式 Flutter 公共 EnUsHyphenator/planSoftBreaks 的独立输出。 */
class AutoHyphenPlanTest {
    private val automatic = CssStyle(hyphens = CssHyphens.Auto)

    @Test
    fun `完整Liang词表保持公开多词断点及simple小写和弯撇号`() {
        for ((word, expected) in listOf(
            "hyphenation" to listOf(2, 6), "demonstration" to listOf(5, 9),
            "extraordinarily" to listOf(2, 5, 7, 9, 12), "column" to listOf(3),
            "with" to emptyList(), "A1B2" to emptyList(), "中文word" to emptyList(),
            "apostrophe's" to listOf(4, 7), "apostrophe’s" to listOf(4, 7),
            "HYPHENATION" to listOf(2, 6), "İnformation" to listOf(2, 5, 7),
            "encyclopedia" to listOf(2, 4, 7, 9),
        )) assertEquals(expected, EnUsHyphenator.breakOffsets(word), word)
        var checks = 0
        assertFailsWith<IllegalStateException> {
            EnUsHyphenator.breakOffsets("demonstration") { if (++checks == 4) error("取消实际词表扫描") }
        }
        assertEquals(4, checks)
        assertEquals(listOf(5, 9), EnUsHyphenator.breakOffsets("demonstration"))
    }

    @Test
    fun `真实混合SHY逐边界与等长非恒等窗口不丢原码元跳跃`() {
        val source = "ab" + '\u00AD' + "cdefgh"
        val plan = plan(source)
        assertEquals("ab\u200Bcde\u200Bfgh", plan.text)
        assertEquals(setOf(2, 6), plan.points)
        val map = assertNotNull(plan.map)
        val frozen = listOf(0, 1, 2, 2, 4, 5, 6, 6, 7, 8, 9)
        assertEquals(frozen, (0..10).map { map.sourceAt(it) })
        assertEquals(frozen, (0..10).map { map.sourceAt(it, ceiling = true) })
        assertEquals(listOf(0, 1, 2, 4, 4, 5, 6, 8, 9, 10), (0..9).map(map::displayAt))
        val part = assertNotNull(map.window(2, 4))
        assertEquals(2, part.inputLength)
        assertEquals(2, part.outputLength)
        assertEquals(listOf(0, 0, 2), (0..2).map { part.sourceAt(it) })
        assertEquals(listOf(0, 2, 2), (0..2).map(part::displayAt))
        val manual = plan(source, automatic.copy(hyphens = CssHyphens.Manual))
        assertEquals(source.replace('\u00AD', '\u200B'), manual.text)
        assertEquals(setOf(2), manual.points)
        assertNull(manual.map, "冻结 manual 等长专分支继续保持无映射")
    }

    @Test
    fun `anywhere优先无尾而breakword超宽在auto保尾且空点整体直通`() {
        val anywhere = plan("hyphenation", automatic.copy(overflowWrap = CssOverflowWrap.Anywhere))
        assertEquals("h\u200By\u200Bp\u200Bh\u200Be\u200Bn\u200Ba\u200Bt\u200Bi\u200Bo\u200Bn", anywhere.text)
        assertTrue(anywhere.points.isEmpty())
        assertEquals(anywhere.text, plan("hyphenation", automatic.copy(wordBreak = CssWordBreak.BreakAll)).text)
        val emergency = plan("x hyphenation", automatic.copy(overflowWrap = CssOverflowWrap.BreakWord), width = 2f)
        assertTrue(emergency.text.startsWith("x \nh\u200By"))
        assertEquals(10, emergency.points.size)
        val short = plan("X abc", automatic.copy(overflowWrap = CssOverflowWrap.BreakWord), width = 2f)
        assertEquals("X abc", short.text)
        assertNull(short.map)
    }

    private fun plan(text: String, css: CssStyle = automatic, width: Float = Float.POSITIVE_INFINITY) =
        softHyphenPlan(text, css, width, { it.length.toFloat() }, {})
}
