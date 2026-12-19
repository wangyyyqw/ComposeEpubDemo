package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssFontFeatureSetting
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextSpacingTrim
import dev.composeepub.demo.css.CssWritingMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PunctuationSpacingTest {
    @Test
    fun 字距指纹按位置排序且不受插入顺序影响() {
        val left = GlyphSpacing(1, letterSpacing = 2f)
        val right = GlyphSpacing(3, halfWidth = true)
        val forward = LineSpacing(mapOf(1 to left, 3 to right))
        val reverse = LineSpacing(mapOf(3 to right, 1 to left))
        assertEquals(forward.fingerprint, reverse.fingerprint)
        assertTrue(reverse.fingerprint.startsWith("1:1:2.0:false:0.0;3:1:0.0:true:0.0;"))
    }

    @Test
    fun `六种模式分别保留相邻规则起始边末边与首行例外`() {
        val text = "「中，文」"
        val expected = mapOf(
            CssTextSpacingTrim.Normal to Triple(emptySet<Int>(), 0f, 0f),
            CssTextSpacingTrim.TrimAdjacent to Triple(emptySet<Int>(), 0f, 0f),
            CssTextSpacingTrim.TrimStart to Triple(setOf(0), 10f, 0f),
            CssTextSpacingTrim.TrimBoth to Triple(setOf(0, 4), 10f, 10f),
            CssTextSpacingTrim.SpaceFirst to Triple(setOf(0), 10f, 0f),
            CssTextSpacingTrim.TrimAll to Triple(setOf(0, 2, 4), 4f, 4f),
        )
        for ((mode, result) in expected) {
            val line = spacing(text, CssStyle(textSpacingTrim = mode))
                .range(0, text.length, SpacingEdges(firstLine = false, trimEnd = true))
            assertEquals(result.first, line.glyphs.keys, mode.toString())
            assertEquals(result.second, line.startTrim, mode.toString())
            assertEquals(result.third, line.endTrim, mode.toString())
        }
        val first = spacing(text, CssStyle(textSpacingTrim = CssTextSpacingTrim.SpaceFirst))
            .range(0, text.length, SpacingEdges(firstLine = true, trimEnd = true))
        assertTrue(first.glyphs.isEmpty())
    }

    @Test
    fun `trimAll行内收二成相邻收四成且切行后不借用上一行邻字`() {
        val plan = spacing("中，。文", CssStyle(textSpacingTrim = CssTextSpacingTrim.TrimAll))
        val whole = plan.range(0, 4)
        assertEquals(mapOf(1 to 8f, 2 to 8f), whole.glyphs.mapValues { it.value.reduction })
        assertEquals(setOf(0, 1, 2), whole.lockedGaps)
        val firstLine = plan.range(0, 2, SpacingEdges(firstLine = true, trimEnd = true))
        assertEquals(8f, firstLine.glyphs.getValue(1).reduction)
        assertEquals(4f, firstLine.endTrim)
        val nextLine = plan.range(2, 4, SpacingEdges(firstLine = false, trimEnd = true))
        assertEquals(8f, nextLine.glyphs.getValue(0).reduction)
        assertEquals(4f, nextLine.startTrim)
        assertEquals(4f, plan.maxEndReduction)
        assertTrue(plan.canTrimEnd(1))
    }

    @Test
    fun `行边和已相邻压缩取最大值而不叠加`() {
        val plan = spacing("，。", CssStyle(textSpacingTrim = CssTextSpacingTrim.TrimAll))
        val line = plan.range(0, 2, SpacingEdges(firstLine = false, trimEnd = true))
        assertEquals(0f, line.startTrim)
        assertEquals(0f, line.endTrim)
        assertEquals(listOf(8f, 8f), line.glyphs.values.map { it.reduction })
        assertTrue(plan.hasAdjustments)
        assertTrue(plan.hasEdgeAdjustments)
    }

    @Test
    fun `halt占宽补偿和轮廓负字距表达同样收缩且不超过真实空白`() {
        val css = CssStyle(textSpacingTrim = CssTextSpacingTrim.TrimAll)
        val half = spacing("中，文", css).range(0, 3).glyphs.getValue(1)
        val outline = spacing("中，文", css, glyphMetrics = { _, _ -> PunctuationMetrics(20f, 10f, false) })
            .range(0, 3).glyphs.getValue(1)
        assertEquals(4f, half.reduction)
        assertEquals(6f, half.letterSpacing)
        assertTrue(half.halfWidth)
        assertEquals(half.reduction, outline.reduction)
        assertEquals(-4f, outline.letterSpacing)
        assertFalse(outline.halfWidth)
        val limited = spacing("，", css, glyphMetrics = { _, _ -> PunctuationMetrics(20f, 3f, false) })
        val edge = limited.range(0, 1, SpacingEdges(firstLine = false, trimEnd = true))
        assertEquals(3f, edge.glyphs.getValue(0).reduction)
        assertEquals(0f, edge.startTrim)
        assertEquals(0f, edge.endTrim)
        assertEquals(0f, limited.maxEndReduction)
    }

    @Test
    fun `相邻旧规则只压闭标点而进阶规则按开标点与两侧字号选目标`() {
        val adjacent = CssStyle(textSpacingTrim = CssTextSpacingTrim.TrimAdjacent)
        val advanced = adjacent.copy(textSpacingTrim = CssTextSpacingTrim.TrimBoth)
        assertEquals(setOf(0), spacing("。「", adjacent).range(0, 2).glyphs.keys)
        assertTrue(spacing("「「", adjacent).range(0, 2).glyphs.isEmpty())
        assertEquals(setOf(1), spacing("。「", advanced).range(0, 2).glyphs.keys)
        assertEquals(setOf(1), spacing("「「", advanced).range(0, 2).glyphs.keys)
        val smallLeft = spacing("。「", advanced, mapOf(0 to style(advanced, size = 10f)))
        assertEquals(setOf(0), smallLeft.range(0, 2).glyphs.keys)
    }

    @Test
    fun `进阶主目标缺空白可回退闭标点而开开组合不猜半格`() {
        val css = CssStyle(textSpacingTrim = CssTextSpacingTrim.TrimBoth)
        val noSpace: (String, SpacingStyle) -> PunctuationMetrics = { _, _ -> PunctuationMetrics(20f, 0f, false) }
        val fallback = spacing("。「", css, glyphMetrics = noSpace).range(0, 2)
        assertEquals(setOf(0), fallback.glyphs.keys)
        assertEquals(10f, fallback.glyphs.getValue(0).reduction)
        assertEquals(-10f, fallback.glyphs.getValue(0).letterSpacing)
        assertTrue(spacing("「「", css, glyphMetrics = noSpace).range(0, 2).glyphs.isEmpty())
        val narrow: (String, SpacingStyle) -> PunctuationMetrics = { _, _ -> PunctuationMetrics(17f, 0f, false) }
        assertTrue(spacing("。。", css, glyphMetrics = narrow).range(0, 2).glyphs.isEmpty())
    }

    @Test
    fun `显式halt无论值零或一均阻止该目标且不转而猜另一侧`() {
        val css = CssStyle(textSpacingTrim = CssTextSpacingTrim.TrimBoth)
        for (value in listOf(0L, 1L)) {
            val authored = css.copy(fontFeatureSettings = listOf(CssFontFeatureSetting("halt", value)))
            assertTrue(spacing("。「", css, mapOf(1 to style(authored))).range(0, 2).glyphs.isEmpty())
            assertEquals(setOf(1), spacing("。「", css, mapOf(0 to style(authored))).range(0, 2).glyphs.keys)
            val all = authored.copy(textSpacingTrim = CssTextSpacingTrim.TrimAll)
            assertTrue(spacing("，。", all).range(0, 2).glyphs.isEmpty())
        }
    }

    @Test
    fun `RTL竖排关闭模式和不同基线不能跨run相邻挤压`() {
        val css = CssStyle(textSpacingTrim = CssTextSpacingTrim.TrimBoth)
        val incompatible = listOf(
            style(css.copy(direction = CssDirection.Rtl)),
            style(css.copy(writingMode = CssWritingMode.VerticalRl)),
            style(css.copy(writingMode = CssWritingMode.VerticalLr)),
            style(css.copy(textSpacingTrim = CssTextSpacingTrim.Normal)),
            style(css, baseline = 1f),
        )
        for (run in incompatible) {
            assertTrue(spacing("。「", css, mapOf(1 to run)).range(0, 2).glyphs.isEmpty(), run.toString())
        }
        for (mode in listOf(CssWritingMode.VerticalRl, CssWritingMode.VerticalLr)) {
            val vertical = css.copy(textSpacingTrim = CssTextSpacingTrim.TrimAll, writingMode = mode)
            assertTrue(spacing("，。", vertical).range(0, 2).glyphs.isEmpty())
        }
        val rtl = css.copy(textSpacingTrim = CssTextSpacingTrim.TrimAll, direction = CssDirection.Rtl)
        assertTrue(spacing("，。", rtl).range(0, 2).glyphs.isEmpty())
    }

    @Test
    fun `Ruby或原子边界阻止相邻压缩并保留对应对齐锁`() {
        val css = CssStyle(textSpacingTrim = CssTextSpacingTrim.TrimBoth)
        val pair = spacing("。「", css, barriers = setOf(1)).range(0, 2)
        assertTrue(pair.glyphs.isEmpty())
        assertEquals(setOf(0), pair.lockedGaps)
        for (boundary in listOf(0, 1)) {
            val all = css.copy(textSpacingTrim = CssTextSpacingTrim.TrimAll)
            assertTrue(spacing("，", all, barriers = setOf(boundary)).range(0, 1).glyphs.isEmpty())
        }
        val edge = spacing("「中。", css, barriers = setOf(0, 3))
            .range(0, 3, SpacingEdges(firstLine = false, trimEnd = true))
        assertTrue(edge.glyphs.isEmpty())
        assertEquals(0f, edge.startTrim)
        assertEquals(0f, edge.endTrim)
    }

    @Test
    fun `组合字簇内标点不挤压而后续单字簇正常生效`() {
        val css = CssStyle(textSpacingTrim = CssTextSpacingTrim.TrimAll)
        val plan = PunctuationSpacing("，\u0301。", { style(css) }, metricsOf = { _, _ -> PunctuationMetrics(20f, 10f, true) },
            clusterEndsProvider = { listOf(2, 3) })
        assertEquals(setOf(2), plan.range(0, 3).glyphs.keys)
        assertEquals(4f, plan.range(0, 3).glyphs.getValue(2).reduction)
    }

    @Test
    fun `默认平台字簇边界同样把组合标点视为完整字簇`() {
        val css = CssStyle(textSpacingTrim = CssTextSpacingTrim.TrimAll)
        val plan = PunctuationSpacing("，\u0301。", { style(css) }, metricsOf = { _, _ -> PunctuationMetrics(20f, 10f, true) })
        assertEquals(setOf(2), plan.range(0, 3).glyphs.keys)
        assertEquals(4f, plan.range(0, 3).glyphs.getValue(2).reduction)
    }

    @Test
    fun `尾空格和制表符不参与末边标点定位且可单独保留尾空白`() {
        val css = CssStyle(textSpacingTrim = CssTextSpacingTrim.TrimBoth)
        val plan = spacing("中。 \t", css)
        val line = plan.range(0, 4, SpacingEdges(firstLine = false, trimEnd = true))
        assertEquals(2, line.trailingSpaceStart)
        assertEquals(10f, line.endTrim)
        assertEquals(setOf(1), line.glyphs.keys)
        assertNull(plan.range(0, 4, SpacingEdges(firstLine = false, trimEnd = true), trimTrailing = false).trailingSpaceStart)
        for (suffix in listOf("\n", "\u00a0")) {
            val retained = spacing("中。$suffix", css).range(0, 3, SpacingEdges(firstLine = false, trimEnd = true))
            assertNull(retained.trailingSpaceStart)
            assertEquals(0f, retained.endTrim)
        }
    }

    @Test
    fun `局部行偏移只保留行内完整pair且重映射保留字簇长度和锁`() {
        val css = CssStyle(textSpacingTrim = CssTextSpacingTrim.TrimBoth)
        val plan = spacing("中文。「 \t", css)
        val local = plan.range(2, 6).withJustifyGaps(listOf(0, 1))
        assertEquals(setOf(1), local.glyphs.keys)
        assertEquals(setOf(0), local.lockedGaps)
        assertEquals(2, local.trailingSpaceStart)
        assertTrue(plan.range(3, 4).glyphs.isEmpty())
        val boundaries = listOf(0, 2, 4, 5, 6)
        val remapped = local.remap { boundaries[it] }
        assertEquals(1, remapped.glyphs.getValue(2).length)
        assertEquals(10f, remapped.glyphs.getValue(2).reduction)
        assertEquals(setOf(0), remapped.lockedGaps)
        assertEquals(listOf(0, 2), remapped.justifyGaps)
        assertEquals(4, remapped.trailingSpaceStart)
        assertNotEquals(local.fingerprint, remapped.fingerprint)
        assertEquals(local.fingerprint, local.remap { it }.fingerprint)
    }

    @Test
    fun `最终span保留源文及作者字距并把halt只施加于对应字形`() {
        val source = AnnotatedString("中，文")
        val css = CssStyle(textSpacingTrim = CssTextSpacingTrim.TrimAll)
        val spacing = spacing(source.text, css).range(0, source.length)
        val result = applyTextSpacing(source, SpanStyle(fontSize = 20.sp, letterSpacing = 1.sp,
            fontFeatureSettings = "liga 1"), spacing)
        assertEquals(source.text, result.text)
        val adjusted = assertNotNull(result.spanStyles.singleOrNull { it.start == 1 && it.end == 2 })
        assertEquals(7.sp, adjusted.item.letterSpacing)
        assertEquals("liga 1, halt", adjusted.item.fontFeatureSettings)
        val trailing = applyTextSpacing(AnnotatedString("中。 \t"), SpanStyle(fontSize = 20.sp),
            this.spacing("中。 \t", css).range(0, 4))
        assertEquals("中。 \t", trailing.text)
        for (offset in 2..3) {
            val span = trailing.spanStyles.single { it.start == offset && it.end == offset + 1 }.item
            assertEquals(0.sp, span.fontSize)
            assertEquals(0.sp, span.letterSpacing)
            assertEquals(Color.Transparent, span.color)
        }
    }

    @Test
    fun `最终有效halt覆盖CSS元数据且字距调整保留完整字簇`() {
        val css = CssStyle(textSpacingTrim = CssTextSpacingTrim.TrimAll)
        val effective = style(css).copy(text = SpanStyle(fontSize = 20.sp, fontFeatureSettings = "halt 0"))
        val plan = PunctuationSpacing("，。", { effective }, metricsOf = { _, _ -> PunctuationMetrics(20f, 10f, true) })
        assertFalse(plan.hasAdjustments)
        val text = AnnotatedString("😀甲e\u0301乙")
        val spaced = applyTextSpacing(text, SpanStyle(fontSize = 20.sp),
            LineSpacing(justifyGaps = listOf(0, 3)), justifyExtra = 4f)
        assertEquals(text.text, spaced.text)
        assertEquals(listOf(0 to 2, 3 to 5), spaced.spanStyles.map { it.start to it.end })
        assertTrue(spaced.spanStyles.all { it.item.letterSpacing == 2.sp })
        val inside = applyTextSpacing(text, SpanStyle(fontSize = 20.sp),
            LineSpacing(glyphs = mapOf(1 to GlyphSpacing(1, letterSpacing = -2f))))
        assertEquals(text, inside)
    }

    private fun spacing(
        text: String,
        css: CssStyle = CssStyle(),
        overrides: Map<Int, SpacingStyle> = emptyMap(),
        barriers: Set<Int> = emptySet(),
        glyphMetrics: (String, SpacingStyle) -> PunctuationMetrics = { _, _ -> PunctuationMetrics(20f, 10f, true) },
    ): PunctuationSpacing = PunctuationSpacing(text, { overrides[it] ?: style(css) }, barriers, glyphMetrics)

    private fun style(css: CssStyle, size: Float = 20f, baseline: Float = 0f): SpacingStyle =
        SpacingStyle(css, SpanStyle(fontSize = size.sp, fontFeatureSettings = css.fontFeatureSettings()), baseline)
}
