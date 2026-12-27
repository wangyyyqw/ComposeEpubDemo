package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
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
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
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
    fun 短段落正文能放下但加首行缩进后须换行() {
        val source = "甲".repeat(11) + "。"
        val chapter = chapter("text-indent:36px", EpubText(source))
        val page = pages(chapter).single()
        assertEquals(2, page.lines.size)
        assertEquals(76f, page.lines.first().rect.left, .01f)
        assertEquals(10, page.lines.first().endOffset)
        assertEquals(source, page.sourceText)
        for (line in page.lines) assertHit(page, line, chapter, line.layoutStart)
    }

    @Test
    fun 中文冒号后可在开引号前换行且测量断点不进入正文与命中() {
        val source = "甲".repeat(12) + "：“后文。”下一句"
        val chapter = chapter("width:235px", EpubText(source))
        val page = pages(chapter).single()
        assertEquals(source, page.sourceText)
        assertEquals(13, page.lines.first().endOffset)
        assertEquals(source, page.lines.joinToString("") {
            it.textLayout.layoutInput.text.text.substring(it.layoutStart, it.layoutEnd)
        })
        for (line in page.lines) assertHit(page, line, chapter, line.layoutStart)
    }

    @Test
    fun 引号断点尊重禁止换行与英文撇号且不生成连字符() {
        val css = dev.composeepub.demo.css.CssStyle()
        fun plan(text: String, style: dev.composeepub.demo.css.CssStyle = css) =
            softHyphenPlan(text, style, 100f, { error("中文引号无需测量英文单词") }, {})
        val source = "答：“甲😀乙。”次日"
        val measured = plan(source)
        assertEquals("答：\u200B“甲😀乙。”\u200B次日", measured.text)
        assertTrue(measured.points.isEmpty())
        val map = assertNotNull(measured.map)
        for (index in 0..source.length) assertEquals(index, map.sourceAt(map.displayAt(index)))
        assertEquals(source, plan(source, css.copy(whiteSpace = dev.composeepub.demo.css.CssWhiteSpace.NoWrap)).text)
        assertEquals(source, plan(source, css.copy(wordBreak = dev.composeepub.demo.css.CssWordBreak.KeepAll)).text)
        assertEquals("don’t", plan("don’t").text)
    }

    @Test
    fun 正文行框与逐字合并一致且复杂输入保留视觉边界() {
        val samples = listOf(prose, "甲乙丙丁“示例”123，测试。", "甲乙á👋🏽丙丁", "甲乙العربية丙丁",
            "〔第一章·01〕清早的风", "港口 Log 03 · North Pier。", "office AVATAR", "甲乙ffi", "甲乙\u202EABC\u202C丙丁")
        for (sample in samples) {
            for (spacing in listOf(0, 2, -2)) {
                val style = TextStyle(fontSize = 20.sp, letterSpacing = spacing.sp)
                val result = measurer.measure(AnnotatedString(sample), style, softWrap = false)
                val boxes = sample.indices.map(result::getBoundingBox).filter { it.width > 0f }
                val bounds = result.lineRect(0, 9f)
                assertEquals(9f + boxes.minOf { it.left }, bounds.left, .001f)
                assertEquals(9f + boxes.maxOf { it.right }, bounds.right, .001f)
            }
        }
    }

    @Test
    fun `ASCII词尾跨度使用真实TLR核对词内宽度`() {
        for (word in listOf("00", "01", "AV", "AVATAR!00,01", "office")) {
            val page = pages(chapter("text-align:left", EpubText("山${word}雾"))).single()
            val input = page.lines.single().textLayout.layoutInput
            val text = input.text
            val natural = CjkJustification(measurer).measureLine(text, input)
            val spaced = AnnotatedString.Builder(text).apply {
                addStyle(SpanStyle(letterSpacing = 2.sp), word.length, word.length + 1)
            }.toAnnotatedString()
            val layout = CjkJustification(measurer).measureLine(spaced, input)
            for (offset in 1..word.length) {
                assertEquals(natural.getBoundingBox(offset).left, layout.getBoundingBox(offset).left)
                val extra = if (offset == word.length) 2f else 0f
                assertEquals(natural.getBoundingBox(offset).width + extra, layout.getBoundingBox(offset).width, 0.001f)
            }
            assertEquals(natural.getBoundingBox(text.lastIndex).left + 2f, layout.getBoundingBox(text.lastIndex).left)
            val before = raster(natural)
            val after = raster(layout)
            for (y in 0 until before.height) {
                for (x in natural.getBoundingBox(1).left.toInt() until natural.getBoundingBox(word.length).right.toInt()) {
                    assertEquals(before.getRGB(x, y), after.getRGB(x, y), "ASCII段尾字距不得改变词内像素：$word@($x,$y)")
                }
            }
        }
    }

    @Test
    fun `数字和ASCII词标点连续段只在段外拉伸且保留缩进和命中`() {
        val text = ("尾段00甲AVATAR!00,01 雾office：" + prose).repeat(3)
        for (indent in listOf(36, -20)) {
            val css = "text-indent:${indent}px"
            val chapter = chapter(css, EpubText(text))
            val actual = pages(chapter, 96)
            val reference = pages(chapter("text-align:left;$css", EpubText(text)), 96)
            assertTrue(actual.size > 1)
            assertEquals(40f + indent, actual.first().lines.first().rect.left, 0.001f)
            val lines = actual.flatMap { it.lines }
            val oldLines = reference.flatMap { it.lines }
            lines.dropLast(1).zip(oldLines).forEach { (line, old) ->
                assertEquals(1, line.textLayout.lineCount)
                assertEquals(280.6f, line.rect.right, 0.001f)
                val natural = CjkJustification(measurer).measureLine(
                    old.textLayout.layoutInput.text.subSequence(old.layoutStart, old.layoutEnd), old.textLayout.layoutInput)
                assertAsciiRunSpacing(line, natural)
            }
            actual.forEach { page -> page.lines.forEach { line ->
                assertFinalLayout(page, line)
                (line.layoutStart until line.textLayout.getLineEnd(line.textLayout.getLineForOffset(line.layoutStart), true))
                    .forEach { assertHit(page, line, chapter, it) }
            } }
            assertEquals(oldLines.last().rect.width, lines.last().rect.width, 0.001f)
            assertUnchangedSource(reference, actual, text)
        }
    }

    @Test
    fun `ASCII混排硬换行和段末保持原生宽度且稳定页身份及来源不变`() {
        val text = ("尾段01山AV,00 海$prose".repeat(2) + "\n尾段00山01。").repeat(3)
        val chapter = chapter("white-space:pre-wrap", EpubText(text))
        val delivered = mutableListOf<ReaderPage>()
        val snapshots = mutableListOf<List<Pair<String, List<Rect>>>>()
        var completions = 0
        val actual = paginateChapterWithCancellation(chapter, styleChapter(chapter, baseLineHeight = null),
            320, 96, measurer, trimTextEdges = false, checkCancellation = {}, onStablePages = { added, complete ->
                delivered.addAll(added)
                snapshots += delivered.map { it.sourceText to it.lines.map(ReaderLine::rect) }
                if (complete) completions++
            })
        val reference = pages(chapter("white-space:pre-wrap;text-align:left", EpubText(text)), 96)
        assertEquals(1, completions)
        assertEquals(actual.size, delivered.size)
        actual.indices.forEach { assertSame(actual[it], delivered[it]) }
        snapshots.forEach { snapshot ->
            assertEquals(snapshot, actual.take(snapshot.size).map { it.sourceText to it.lines.map(ReaderLine::rect) })
        }
        val old = reference.flatMap { it.lines }
        actual.flatMap { it.lines }.forEachIndexed { index, line ->
            if (line.hardBreak || index == old.lastIndex) assertEquals(old[index].rect.width, line.rect.width, 0.001f)
        }
        assertUnchangedSource(reference, actual, text)
    }

    @Test
    fun `ASCII混排继续锁住ruby内部与两侧间隙`() {
        val ruby = EpubElement("ruby", emptyMap(), listOf(EpubText("川00寒"),
            EpubElement("rt", emptyMap(), listOf(EpubText("note")))))
        val chapter = chapter("", EpubText("山"), ruby, EpubText("雪01石階前後映晨光".repeat(3)))
        val actual = pages(chapter)
        val page = actual.first()
        val note = page.rubies.single()
        val host = page.lines[note.lineIndex]
        val spacing = host.textLayout.layoutInput.text.spanStyles.filter { it.item.letterSpacing.value > 0f }
        assertEquals(1, host.textLayout.lineCount)
        assertTrue(spacing.isNotEmpty())
        assertTrue(spacing.none { it.start in note.baseStart - 1 until note.baseEnd })
        val text = host.textLayout.layoutInput.text
        // 参考输入只移除本快路径新增的字距，保留实际 ruby 基文跨度。
        assertAsciiRunSpacing(host, CjkJustification(measurer).measureLine(
            AnnotatedString(text.text, text.spanStyles.filter { it.item.letterSpacing.value <= 0f }), host.textLayout.layoutInput))
        actual.forEach { result -> result.lines.forEach { line ->
            (line.layoutStart until line.textLayout.getLineEnd(line.textLayout.getLineForOffset(line.layoutStart), true))
                .forEach { assertHit(result, line, chapter, it) }
        } }
    }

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
    fun `代理对各脚本及复杂跨度使用最终单行排版并保留来源`() {
        val cases = listOf(
            listOf(EpubText("山😀$prose$prose")),
            listOf(EpubText("山䷀$prose$prose")),
            listOf(EpubText("山e\u0301$prose$prose")),
            listOf(EpubText("山é$prose$prose")),
            listOf(EpubText("AVATAR!00,01 office ".repeat(6).trimEnd())),
            listOf(EpubText("清晨"), EpubElement("em", emptyMap(), listOf(EpubText("的雾"))), EpubText(prose.repeat(2))),
        )
        for (content in cases) {
            val chapter = chapter("", *content.toTypedArray())
            val page = pages(chapter).single()
            val reference = pages(chapter("text-align:left", *content.toTypedArray())).single()
            val first = page.lines.first()
            val text = content.joinToString("") { if (it is EpubText) it.text else "的雾" }
            val old = reference.lines.first()
            assertEquals(old.textLayout.layoutInput.text.text.substring(old.layoutStart, old.layoutEnd), first.textLayout.layoutInput.text.text)
            assertEquals(1, first.textLayout.lineCount)
            assertFinalLayout(page, first)
            assertEquals(text, page.sourceText)
            assertNotNull(first.firstCfi)
            assertUnchangedSource(listOf(reference), listOf(page), text)
        }
        val emojiChapter = chapter("", EpubText("山😀$prose$prose"))
        val emojiPage = pages(emojiChapter).single()
        val emoji = emojiPage.boundsForRange(1, 3).single()
        assertEquals(listOf(emoji), emojiPage.boundsForRange(2, 3))
        assertEquals(1, assertNotNull(emojiPage.hitTest(emoji.center, ChapterCfiIndex(emojiChapter))).offset)
    }

    @Test
    fun `RTL作者字距及斜体由正式单行测量消费且保留原断点`() {
        for (css in listOf("direction: rtl", "letter-spacing: 1px", "font-style: italic")) {
            val page = pages(chapter(css, EpubText(prose.repeat(2)))).single()
            val layout = page.lines.first().textLayout
            assertEquals(1, layout.lineCount)
            val reference = pages(chapter("$css;text-align:left", EpubText(prose.repeat(2)))).single()
            assertUnchangedSource(listOf(reference), listOf(page), prose.repeat(2))
            page.lines.forEach { assertFinalLayout(page, it) }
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
            .intersect(Rect(0f, 0f, page.viewportWidth.toFloat(), page.viewportHeight.toFloat()))
        assertEquals(listOf(bounds), page.boundsForRange(source, source + 1))
        val hit = assertNotNull(page.hitTest(bounds.center, ChapterCfiIndex(chapter)))
        assertEquals(source, hit.offset)
        assertEquals(bounds, hit.rect)
        val point = assertNotNull(ChapterCfiIndex(chapter).resolve(assertNotNull(hit.cfi)))
        assertEquals(run.domPath, point.sourcePath)
        assertEquals(run.domStart + offset - run.layoutStart, point.offset)
    }

    private fun assertAsciiRunSpacing(line: ReaderLine, natural: TextLayoutResult) {
        val layout = line.textLayout
        val text = layout.layoutInput.text.text
        val spacing = layout.layoutInput.text.spanStyles.filter { it.item.letterSpacing.value > 0f }
        val end = text.trimEnd().length
        val expected = (0 until end - 1).filter { !(text[it] in '!'..'~' && text[it + 1] in '!'..'~') }
        if (line.sourceRuns.size == 1) assertEquals(expected, spacing.map { it.start })
        for (offset in 0 until text.length - 1) {
            if (text[offset] !in '!'..'~' || text[offset + 1] !in '!'..'~') continue
            assertTrue(spacing.none { it.start == offset }, "ASCII段内不得添加字距：$text@$offset")
            val before = natural.getBoundingBox(offset)
            val after = layout.getBoundingBox(offset)
            assertEquals(before.width, after.width, 0.001f, "ASCII段内字符宽：$text@$offset")
            assertEquals(natural.getBoundingBox(offset + 1).left - before.left,
                layout.getBoundingBox(offset + 1).left - after.left, 0.001f, "ASCII段内位置：$text@$offset")
        }
    }

    private fun raster(layout: TextLayoutResult): BufferedImage {
        val surface = Surface.makeRasterN32Premul(256, 64)
        CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(256f, 64f)) {
            drawRect(Color.White)
            drawText(layout)
        }
        val data = checkNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG))
        return ImageIO.read(ByteArrayInputStream(data.bytes)).also { surface.close() }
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
