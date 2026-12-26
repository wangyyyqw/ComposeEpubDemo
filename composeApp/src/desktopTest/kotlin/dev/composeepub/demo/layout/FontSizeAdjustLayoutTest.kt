package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.math.floor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FontSizeAdjustLayoutTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `调整字号进入行内和正文测量且保留显式行高`() {
        val inline = EpubElement("span", mapOf("id" to "small"), listOf(EpubText("smaller run")))
        val paragraph = EpubElement("p", emptyMap(), listOf(EpubText("MMMMMMMM "), inline, EpubText(" MMMMMMMM")))
        val body = EpubElement("body", emptyMap(), listOf(paragraph))
        val chapter = EpubChapter(0, "OPS/text.xhtml", EpubElement("html", emptyMap(), listOf(body)), listOf(
            EpubStyleSheet("OPS/text.xhtml", "html,body,p{margin:0;padding:0} body{font:18px/30px serif;font-size-adjust:.75} #small{font-size:12px;font-size-adjust:.4}"),
        ))

        val page = paginateChapter(chapter, styleChapter(chapter), 110, 300, measurer, trimTextEdges = false).single()
        assertTrue(page.lines.size > 1, "调整后的字号应参与断行")
        for (line in page.lines) {
            val input = line.textLayout.layoutInput
            assertEquals(27.sp, input.style.fontSize)
            assertEquals(30.sp, input.style.lineHeight)
            val local = input.text.spanStyles.firstOrNull { it.item.fontSize.isEm }
            if (local != null) assertEquals(9.6f / 27f, local.item.fontSize.value, .0001f)
            val repeated = measurer.measure(
                text = input.text, style = input.style, constraints = input.constraints,
                overflow = input.overflow, softWrap = input.softWrap, maxLines = input.maxLines,
                density = input.density, layoutDirection = input.layoutDirection,
            )
            assertEquals(line.textLayout.getLineEnd(0), repeated.getLineEnd(0))
            for (offset in input.text.indices) assertEquals(line.textLayout.getBoundingBox(offset), repeated.getBoundingBox(offset))
        }
    }

    @Test
    fun `调整后字形放大而自动字距保留原CSS字号基准`() {
        val text = "中A中A中A中A"
        val paragraph = EpubElement("p", emptyMap(), listOf(EpubText(text)))
        val body = EpubElement("body", emptyMap(), listOf(paragraph))
        val chapter = EpubChapter(0, "OPS/autospace.xhtml", EpubElement("html", emptyMap(), listOf(body)), listOf(
            EpubStyleSheet("OPS/autospace.xhtml", "html,body,p{margin:0;padding:0} p{font:18px/30px serif;font-size-adjust:.75;text-autospace:normal}"),
        ))

        val page = paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), 240, 300, measurer,
            trimTextEdges = false).single()
        val input = page.lines.first().textLayout.layoutInput
        assertEquals(27.sp, input.style.fontSize)
        assertTrue(input.text.spanStyles.any { it.item.letterSpacing.isSp && it.item.letterSpacing.value == 18f * .125f })
        assertEquals(text, page.sourceText)
    }

    @Test
    fun `单位行高保持原CSS字号计算而normal保留自然度量`() {
        for ((lineHeight, expected) in listOf("1.5" to 27.sp, "normal" to TextUnit.Unspecified)) {
            val paragraph = EpubElement("p", emptyMap(), listOf(EpubText("MMMM")))
            val body = EpubElement("body", emptyMap(), listOf(paragraph))
            val chapter = EpubChapter(0, "OPS/height.xhtml", EpubElement("html", emptyMap(), listOf(body)), listOf(
                EpubStyleSheet("OPS/height.xhtml", "html,body,p{margin:0;padding:0} p{font:18px/$lineHeight serif;font-size-adjust:.75}"),
            ))
            val page = paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), 240, 300, measurer,
                trimTextEdges = false).single()
            val input = page.lines.single().textLayout.layoutInput
            assertEquals(27.sp, input.style.fontSize)
            assertEquals(expected, input.style.lineHeight)
        }
    }

    @Test
    fun `着重号沿用调整后半字号而under尾留白保持原CSS字号`() {
        fun page(position: String? = null): ReaderPage {
            val body = EpubElement("body", emptyMap(), listOf(
                EpubElement("p", emptyMap(), listOf(EpubText("甲乙"))),
                EpubElement("p", emptyMap(), listOf(EpubText("丙"))),
            ))
            val emphasis = position?.let { "text-emphasis:filled circle;text-emphasis-position:$it" }.orEmpty()
            val chapter = EpubChapter(0, "OPS/emphasis.xhtml", EpubElement("html", emptyMap(), listOf(body)), listOf(
                EpubStyleSheet("OPS/emphasis.xhtml", "html,body,p{margin:0;padding:0} " +
                    "p{font:18px/30px serif;font-size-adjust:.75;$emphasis}"),
            ))
            return paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), 240, 300, measurer,
                trimTextEdges = false).single()
        }

        val plain = page()
        val over = page("over")
        val under = page("under")
        val mark = assertNotNull(under.lines.first().emphasisRuns.single().item.mark)
        assertEquals(13.5.sp, mark.layout.layoutInput.style.fontSize)
        assertEquals(27f, mark.baseFontSize)
        fun rowDistance(page: ReaderPage): Float = page.lines[1].rect.top - page.lines[0].rect.top
        assertEquals(rowDistance(plain), rowDistance(over), .001f)
        assertEquals(18f * .12f, rowDistance(under) - rowDistance(over), .001f)
        assertEquals(plain.lines[0].rect.top, under.lines[0].rect.top, .001f)
        assertEquals(plain.lines[0].baseline, under.lines[0].baseline, .001f)

        // 以无标记正文的基线推算上方标记原先越过页首的距离。
        val overMark = assertNotNull(over.lines.first().emphasisRuns.single().item.mark)
        val emAscent = (overMark.baseAscent - overMark.baseDescent + overMark.baseFontSize) / 2f
        val markBaseline = overMark.layout.firstBaseline
        val unprotectedTop = plain.lines[0].baseline +
            floor(-emAscent - (overMark.layout.size.height - markBaseline)) - markBaseline
        assertTrue(unprotectedTop < 0f, "此样例的上方着重号应能重现页首越界")
        assertEquals(-unprotectedTop, over.lines[0].rect.top - plain.lines[0].rect.top, .001f)
        assertEquals(-unprotectedTop, over.lines[0].baseline - plain.lines[0].baseline, .001f)
    }

    @Test
    fun `默认首字先解算CSS字号再调整且正文间隙保持原字号`() {
        val text = "首字下沉的正文沿用调整后的字号并在首字右侧绕排。"
        val paragraph = EpubElement("p", emptyMap(), listOf(EpubText(text)))
        val body = EpubElement("body", emptyMap(), listOf(paragraph))
        val chapter = EpubChapter(0, "OPS/drop-cap.xhtml", EpubElement("html", emptyMap(), listOf(body)), listOf(
            EpubStyleSheet("OPS/drop-cap.xhtml", "html,body,p{margin:0;padding:0} " +
                "body{font:18px/30px serif;font-size-adjust:.75} p{initial-letter:2}"),
        ))

        val page = paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), 320, 300, measurer,
            trimTextEdges = false).single()
        val cap = page.lines.first()
        val firstBody = page.lines[1]
        assertEquals(text, page.sourceText)
        assertEquals("首", cap.textLayout.layoutInput.text.text)
        assertEquals(76.5f, cap.textLayout.layoutInput.text.spanStyles.first().item.fontSize.value, .001f)
        assertEquals(18f * .25f, firstBody.layoutOrigin.x - cap.rect.right, .001f)
    }
}
