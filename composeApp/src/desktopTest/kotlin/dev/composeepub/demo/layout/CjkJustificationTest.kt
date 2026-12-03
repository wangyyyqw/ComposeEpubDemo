package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 正式分页中的最终 TLR 必须同时解释行框、绘制切片、来源与命中。 */
class CjkJustificationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val prose = "清晨的雾还没有散，石阶从村口一直铺到半山，像一条被谁轻轻放下的灰带子。"
    private val diagnosticsRequested = System.getenv("COMPOSE_EPUB_CJK_DIAGNOSTICS") == "1"

    @Test
    fun `正负首行缩进和续行填满小数版心而段末不拉伸`() {
        for (indent in listOf(36, -20)) {
            val text = prose.repeat(2)
            val chapter = chapter("text-indent: ${indent}px", EpubText(text))
            val page = pages(chapter).single()
            val reference = pages(chapter("text-align: left; text-indent: ${indent}px", EpubText(text))).single()
            val lines = page.lines
            assertTrue(lines.size >= 3)
            assertEquals(40f + indent, lines.first().rect.left, 0.001f)
            assertEquals(40f, lines[1].rect.left, 0.001f)
            lines.dropLast(1).forEachIndexed { row, line ->
                val diagnostic = if (diagnosticsRequested) {
                    justificationDiagnostic(indent, row, line, reference.lines[row]).also(::println)
                } else null
                try {
                    assertEquals(280.6f, line.rect.right, 0.001f)
                    assertEquals(0, line.layoutStart)
                    assertEquals(1, line.textLayout.lineCount)
                    assertFinalLayout(page, line)
                    assertFastPathCharacters(page, line, chapter, text)
                } catch (failure: AssertionError) {
                    throw AssertionError("${failure.message}\n${diagnostic ?: justificationDiagnostic(indent, row, line, reference.lines[row])}", failure)
                }
            }
            assertTrue(lines.last().rect.right < 280.6f)
            assertEquals(reference.lines.last().rect.width, lines.last().rect.width, 0.001f)
            assertUnchangedSource(listOf(reference), listOf(page), text)
        }
    }

    @Test
    fun `全角标点间隙使用最终字距而末字之后没有新增跨度`() {
        val page = pages(chapter("", EpubText(prose.repeat(2)))).single()
        val line = page.lines.first { row ->
            row !== page.lines.last() && row.textLayout.layoutInput.text.text.contains('，')
        }
        val input = line.textLayout.layoutInput.text
        val spacing = input.spanStyles.filter { it.item.letterSpacing.value > 0f }
        assertEquals(input.length - 1, spacing.size)
        assertEquals((0 until input.length - 1).toList(), spacing.map { it.start })
        assertTrue(spacing.all { it.end == it.start + 1 })
        assertTrue(spacing.all { it.item.letterSpacing == spacing.first().item.letterSpacing })
        assertFinalLayout(page, line)
    }

    @Test
    fun `硬换行及段末保持原生宽度和原文换行`() {
        val text = "$prose\n山路。"
        val actual = pages(chapter("white-space: pre-wrap", EpubText(text))).single()
        val reference = pages(chapter("white-space: pre-wrap; text-align: left", EpubText(text))).single()
        val hard = actual.lines.single(ReaderLine::hardBreak)
        val oldHard = reference.lines.single(ReaderLine::hardBreak)
        assertEquals(oldHard.rect.width, hard.rect.width, 0.001f)
        assertEquals(reference.lines.last().rect.width, actual.lines.last().rect.width, 0.001f)
        assertEquals(text, hard.textLayout.layoutInput.text.text)
        assertUnchangedSource(listOf(reference), listOf(actual), text)
    }

    @Test
    fun `代理对混合脚本及复杂跨度保留原生排版`() {
        val cases = listOf(
            listOf(EpubText("山😀$prose$prose")),
            listOf(EpubText("山䷀$prose$prose")),
            listOf(EpubText("山ABC$prose$prose")),
            listOf(EpubText("清晨"), EpubElement("em", emptyMap(), listOf(EpubText("的雾"))), EpubText(prose.repeat(2))),
        )
        for (content in cases) {
            val chapter = chapter("", *content.toTypedArray())
            val page = pages(chapter).single()
            val first = page.lines.first()
            val text = content.joinToString("") { if (it is EpubText) it.text else "的雾" }
            assertEquals(text, first.textLayout.layoutInput.text.text)
            assertTrue(first.textLayout.lineCount > 1)
            assertFinalLayout(page, first)
            assertEquals(text, page.sourceText)
            assertNotNull(first.firstCfi)
        }
        val emojiChapter = chapter("", EpubText("山😀$prose$prose"))
        val emojiPage = pages(emojiChapter).single()
        val emoji = emojiPage.boundsForRange(1, 3).single()
        assertEquals(listOf(emoji), emojiPage.boundsForRange(2, 3))
        assertEquals(1, assertNotNull(emojiPage.hitTest(emoji.center, ChapterCfiIndex(emojiChapter))).offset)
    }

    @Test
    fun `RTL和作者字距不进入新增CJK快路径`() {
        for (css in listOf("direction: rtl", "letter-spacing: 1px", "font-style: italic")) {
            val page = pages(chapter(css, EpubText(prose.repeat(2)))).single()
            val layout = page.lines.first().textLayout
            assertTrue(layout.lineCount > 1)
            page.lines.forEach { assertSame(layout, it.textLayout) }
        }
    }

    @Test
    fun `跨页保留原LineBox自然基线原文区间与CFI`() {
        val text = prose.repeat(6)
        val chapter = chapter("text-indent: 36px; font-size: 18.4px; line-height: normal", EpubText(text))
        val reference = pages(chapter("text-align: left; text-indent: 36px; font-size: 18.4px; line-height: normal",
            EpubText(text)), 90)
        val actual = pages(chapter, 90)
        assertTrue(actual.size > 1)
        assertUnchangedSource(reference, actual, text)
        actual.forEach { page -> page.lines.forEach { assertFinalLayout(page, it) } }
    }

    /** 只在失败或显式采样时重放真实测量，不改变生产字距、行框或断言。 */
    private fun justificationDiagnostic(indent: Int, row: Int, line: ReaderLine, reference: ReaderLine): String {
        val input = line.textLayout.layoutInput
        val text = reference.textLayout.layoutInput.text.subSequence(reference.layoutStart, reference.layoutEnd)
        val natural = diagnosticMeasure(text, input)
        val naturalWidth = natural.lineRect(0, 0f).width
        // 这两个值来自本测试 chapter() 的 CSS 版心，参考行给出补齐前的局部首字位置。
        val targetWidth = 240.6f - (reference.rect.left - 40f)
        val extra = targetWidth - naturalWidth
        val s0 = extra / (text.length - 1)
        val first = diagnosticMeasure(text, input, s0)
        val w0 = first.lineRect(0, 0f).width
        val s1 = if (w0 > naturalWidth) s0 * extra / (w0 - naturalWidth) else null
        val second = s1?.let { diagnosticMeasure(text, input, it) }
        return buildString {
            appendLine("CJK 真实测量诊断：os=${System.getProperty("os.name")} ${System.getProperty("os.version")}, java=${System.getProperty("java.runtime.version")}")
            appendLine("indent=$indent, row=$row（零基）, source=[${line.firstOffset},${line.endOffset}), layout=[${line.layoutStart},${line.layoutEnd}), text=${input.text.text}")
            appendLine("sourceRuns=${line.sourceRuns}, firstCfi=${line.firstCfi}, endCfi=${line.endCfi}")
            appendLine("referenceSource=[${reference.firstOffset},${reference.endOffset}), referenceLayout=[${reference.layoutStart},${reference.layoutEnd}), sameText=${text.text == input.text.text}")
            appendLine("naturalWidth=$naturalWidth, targetWidth=$targetWidth, s0=$s0, w0=$w0, s1=$s1, w1=${second?.lineRect(0, 0f)?.width}, residual(w1-target)=${second?.lineRect(0, 0f)?.width?.minus(targetWidth)}")
            appendLine("finalBbox=${line.rect}, finalOrigin=${line.layoutOrigin}, localBbox=${line.textLayout.lineRect(0, 0f)}, rightResidual=${line.rect.right - 280.6f}")
            appendLine("replayMatchesFinal=${second?.layoutInput?.text == input.text}, replayWidthResidual=${second?.lineRect(0, 0f)?.width?.minus(line.rect.width)}")
            appendLine(layoutDiagnostic("原段参考", reference.textLayout, reference.layoutStart until reference.layoutEnd))
            appendLine(layoutDiagnostic("natural", natural))
            appendLine(layoutDiagnostic("s0", first))
            if (second != null) appendLine(layoutDiagnostic("s1", second))
            appendLine(layoutDiagnostic("final", line.textLayout))
            appendLine("finalPageBboxes=" + (line.layoutStart until line.layoutEnd).joinToString { offset ->
                "$offset:${line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin)}"
            })
            if (s1 != null) appendLine(spacingNeighborhood(text, input, s1, targetWidth))
        }
    }

    /** 调用生产的局部单行测量，诊断必须包含生产归一后的段落定位语义。 */
    private fun diagnosticMeasure(text: AnnotatedString, input: TextLayoutInput, spacing: Float? = null): TextLayoutResult {
        val spaced = if (spacing == null) text else AnnotatedString.Builder(text).apply {
            for (offset in 0 until text.length - 1) addStyle(SpanStyle(letterSpacing = spacing.sp), offset, offset + 1)
        }.toAnnotatedString()
        return CjkJustification(measurer).measureLine(spaced, input)
    }

    private fun layoutDiagnostic(
        name: String,
        layout: TextLayoutResult,
        offsets: IntRange = 0 until layout.layoutInput.text.length,
    ): String = buildString {
        val input = layout.layoutInput
        appendLine("$name constraints=${input.constraints}, size=${layout.size}, multiParagraphWidth=${layout.multiParagraph.width}, lineCount=${layout.lineCount}")
        appendLine("$name style=${input.style}, density=${input.density}, direction=${input.layoutDirection}, overflow=${input.overflow}, softWrap=${input.softWrap}, maxLines=${input.maxLines}")
        appendLine("$name spanStyles=${input.text.spanStyles}, paragraphStyles=${input.text.paragraphStyles}")
        appendLine("$name lines=" + offsets.map(layout::getLineForOffset).distinct().joinToString { row ->
            "$row:[${layout.getLineStart(row)},${layout.getLineEnd(row)}), left=${layout.getLineLeft(row)}, right=${layout.getLineRight(row)}"
        })
        append("$name charBboxes=" + offsets.joinToString { offset ->
            "$offset:${input.text.text[offset]}=${layout.getBoundingBox(offset)}"
        })
    }

    /** 有命中才证明采样可达；有限邻域未命中不能证明平台不存在可用字距。 */
    private fun spacingNeighborhood(text: AnnotatedString, input: TextLayoutInput, center: Float, target: Float): String {
        val deltas = listOf(-0.1f, -0.05f, -0.025f, -0.01f, -0.005f, -0.001f, 0f, 0.001f, 0.005f, 0.01f, 0.025f, 0.05f, 0.1f)
        val samples = deltas.map { delta ->
            val spacing = center + delta
            val layout = diagnosticMeasure(text, input, spacing)
            spacing to layout.lineRect(0, 0f).width
        }
        val nearest = samples.minBy { abs(it.second - target) }
        return buildString {
            appendLine("字距邻域（不改变实际布局）：target=$target, sampledToleranceHit=${samples.any { abs(it.second - target) <= 0.001f }}, nearest=$nearest")
            for ((spacing, width) in samples) appendLine("spacing=$spacing, width=$width, residual(width-target)=${width - target}")
            append("仅报告以上采样，未命中不证明目标不可达。")
        }
    }

    private fun assertFinalLayout(page: ReaderPage, line: ReaderLine) {
        val row = line.textLayout.getLineForOffset(line.layoutStart)
        if (line.textLayout.lineCount == 1) {
            val length = line.textLayout.layoutInput.text.length
            assertEquals(0, line.layoutStart)
            assertEquals(length, line.layoutEnd)
            assertEquals(length, line.textLayout.getLineEnd(0))
        }
        val end = line.textLayout.getLineEnd(row, visibleEnd = true)
        val boxes = (line.layoutStart until end).map { offset ->
            line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin)
        }.filter { it.width > 0f }
        assertEquals(boxes.minOf(Rect::left), line.rect.left, 0.001f)
        assertEquals(boxes.maxOf(Rect::right), line.rect.right, 0.001f)
        assertTrue(page.textSlices.any { it.layout === line.textLayout && it.origin == line.layoutOrigin })
        assertEquals(line.baseline, line.textLayout.getLineBaseline(row) + line.layoutOrigin.y, 0.001f)
    }

    private fun assertFastPathCharacters(page: ReaderPage, line: ReaderLine, chapter: EpubChapter, source: String) {
        val layout = line.textLayout
        val text = layout.layoutInput.text.text
        assertEquals(source.substring(line.firstOffset, line.endOffset), text)
        assertEquals(TextAlign.Left, layout.layoutInput.style.textAlign)
        assertEquals(TextIndent.None, layout.layoutInput.style.textIndent)
        assertEquals(0, layout.getLineStart(0))
        assertEquals(text.length, layout.getLineEnd(0))
        assertEquals(text.length, layout.getLineEnd(0, visibleEnd = true))
        assertEquals(text.length, line.layoutEnd)
        val boxes = text.indices.map { offset ->
            val run = line.sourceRuns.single { offset in it.layoutStart until it.layoutEnd }
            assertEquals(line.firstOffset + offset, run.firstOffset + offset - run.layoutStart)
            assertEquals(source[line.firstOffset + offset], text[offset])
            assertEquals(0, layout.getLineForOffset(offset))
            assertHit(page, line, chapter, offset)
            layout.getBoundingBox(offset)
        }
        boxes.zipWithNext().forEach { (left, right) ->
            assertTrue(left.width > 0f && right.width > 0f)
            assertTrue(left.center.x < right.center.x, "相邻字符必须有独立位置：$left, $right")
            assertTrue(left.right <= right.left + 0.001f, "相邻字符不得复用或重叠字符框：$left, $right")
        }
    }

    private fun assertHit(page: ReaderPage, line: ReaderLine, chapter: EpubChapter, offset: Int) {
        val run = line.sourceRuns.single { offset in it.layoutStart until it.layoutEnd }
        val source = run.firstOffset + offset - run.layoutStart
        val bounds = line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin).intersect(line.rect)
        assertEquals(listOf(bounds), page.boundsForRange(source, source + 1))
        val hit = assertNotNull(page.hitTest(bounds.center, ChapterCfiIndex(chapter)))
        assertEquals(source, hit.offset)
        assertEquals(bounds, hit.rect)
        assertNotNull(hit.cfi)
    }

    private fun assertUnchangedSource(expected: List<ReaderPage>, actual: List<ReaderPage>, text: String) {
        assertEquals(text, actual.joinToString("") { it.sourceText })
        assertEquals(expected.size, actual.size)
        expected.zip(actual).forEach { (old, page) ->
            assertEquals(old.firstOffset to old.endOffset, page.firstOffset to page.endOffset)
            assertEquals(old.firstCfi to old.endCfi, page.firstCfi to page.endCfi)
            assertEquals(old.lines.size, page.lines.size)
            old.lines.zip(page.lines).forEach { (before, after) ->
                assertEquals(
                    before.textLayout.layoutInput.text.text.substring(before.layoutStart, before.layoutEnd),
                    after.textLayout.layoutInput.text.text.substring(after.layoutStart, after.layoutEnd),
                )
                assertEquals(before.firstOffset to before.endOffset, after.firstOffset to after.endOffset)
                assertEquals(before.firstCfi to before.endCfi, after.firstCfi to after.endCfi)
                assertEquals(before.hardBreak, after.hardBreak)
                assertEquals(before.rect.height, after.rect.height, 0.001f)
                assertEquals(before.baseline, after.baseline, 0.001f)
            }
        }
        actual.zipWithNext().forEach { (first, next) -> assertEquals(first.endOffset, next.firstOffset) }
    }

    private fun pages(chapter: EpubChapter, height: Int = 400) = paginateChapter(
        chapter, styleChapter(chapter, baseLineHeight = null), 320, height, measurer, trimTextEdges = false,
    )

    private fun chapter(css: String, vararg content: EpubNode): EpubChapter {
        val path = "EPUB/chapter.xhtml"
        val paragraph = EpubElement("p", emptyMap(), content.toList())
        val body = EpubElement("body", emptyMap(), listOf(paragraph))
        return EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(body)), listOf(EpubStyleSheet(path,
            "html, body, p { margin: 0; padding: 0 } p { margin-left: 40px; width: 240.6px; font-family: serif; " +
                "font-size: 18px; line-height: 32px; text-align: justify; $css }")))
    }
}
