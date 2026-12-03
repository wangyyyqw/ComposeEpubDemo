package dev.composeepub.demo.capture

import android.os.Build
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.layout.NaturalFontExtents
import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.layout.platformNaturalFontExtents
import dev.composeepub.demo.layout.uniformNaturalFontStyle
import kotlin.math.abs
import kotlin.math.roundToInt

private const val METRICS_EPSILON = 0.001f

/** 先走正式分页，再从该结果的同一输入求两组自然范围，不能用独立探针代替生产证据。 */
internal fun naturalMetricsProbe(measurer: TextMeasurer): CaptureJson =
    if (Build.VERSION.SDK_INT >= 31) NaturalMetricsProbe(measurer).verify() else mapOf(
        "status" to "unsupported", "minimumSdk" to 31,
        "reason" to "小数自然字体范围需要 API 31 TextShaper，低版本保留原生光标路径",
    )

private class NaturalMetricsProbe(private val measurer: TextMeasurer) {
    fun verify(): CaptureJson {
        val cases = metricFixtures().map(::verifyFixture)
        val distinguished = cases.count { it.distinguished }
        check(distinguished > 0) { "自然度量未产生可区分旧 cursor 的正式 baseline，不能证明生产已消费 raw" }
        return mapOf(
            "status" to "passed", "androidSdk" to Build.VERSION.SDK_INT,
            "via" to "styleChapter → paginateChapter → TextLineMetrics → platformNaturalFontExtents",
            "fontSource" to "正式默认 serif 与系统 fallback，不参与书籍 fontRequests",
            "toleranceCssPx" to METRICS_EPSILON, "distinguishedCases" to distinguished,
            "checks" to cases.map { it.record },
        )
    }

    private fun verifyFixture(fixture: MetricFixture): MetricCheck {
        val chapter = fixture.chapter()
        val pages = paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null),
            512, 85, measurer, trimTextEdges = false)
        verifyMetricSource(pages, fixture.content.joinToString("") { it.sourceText() })
        val lines = pages.flatMap { page -> page.lines.map { verifyLine(it, fixture) } }
        return MetricCheck(mapOf(
            "case" to fixture.name, "fontSizeCssPx" to fixture.size, "lineHeightCssPx" to fixture.height,
            "pageCount" to pages.size, "pages" to pages.map(::metricPageRecord),
            "lines" to lines.map { it.record },
        ), lines.any { it.distinguished })
    }

    private fun verifyLine(line: ReaderLine, fixture: MetricFixture): MetricCheck {
        val runs = measuredRuns(line, fixture.height)
        for ((index, run) in runs.withIndex()) {
            val fallback = index > 0 && run.sample.input.text.text == fixture.fallbackText
            check((run.sample.raw == null) == fallback) { "${fixture.name} 自然范围支持状态不符：${run.sample.input.text}" }
        }
        fixture.fallbackText?.let { text ->
            check(runs.drop(1).any { it.sample.input.text.text == text && it.sample.raw == null }) { "${fixture.name} 未命中回退 run" }
        }
        val used = runs.predictedExtents(useRaw = true)
        val cursor = runs.predictedExtents(useRaw = false)
        val predictedRaw = line.rect.top + used.ascent
        val predictedCursor = line.rect.top + cursor.ascent
        val predictedHeight = if (fixture.height == null) {
            (used.ascent.roundToInt() + used.descent.roundToInt()).toFloat()
        } else used.ascent + used.descent
        verifyMetricValue("${fixture.name} 生产 baseline", predictedRaw, line.baseline)
        verifyMetricValue("${fixture.name} 生产行高", predictedHeight, line.rect.height)
        val row = line.textLayout.getLineForOffset(line.layoutStart)
        val drawingBaseline = line.textLayout.getLineBaseline(row) + line.layoutOrigin.y
        verifyMetricValue("${fixture.name} 绘制 baseline", line.baseline, drawingBaseline)
        return MetricCheck(metricLineRecord(line, runs) + mapOf(
            "expectedRawBaseline" to predictedRaw, "expectedCursorBaseline" to predictedCursor,
            "expectedRawHeight" to predictedHeight, "drawingBaseline" to drawingBaseline,
        ), fixture.fallbackText == null && abs(predictedRaw - predictedCursor) > METRICS_EPSILON)
    }

    private fun measuredRuns(line: ReaderLine, height: Float?): List<MetricRun> {
        val input = line.textLayout.layoutInput
        val end = line.layoutEnd - if (line.hardBreak) 1 else 0
        val strut = MetricRun(measure(input, AnnotatedString("x")), height)
        val runs = input.text.spanStyles.mapNotNull { range ->
            val start = maxOf(line.layoutStart, range.start)
            val until = minOf(end, range.end)
            if (start >= until) null else MetricRun(
                measure(input, input.text.subSequence(start, until)),
                if (range.item.baselineShift != null) null else height,
            )
        }
        check(runs.isNotEmpty()) { "正式文字样例没有有效行内样式" }
        return listOf(strut) + runs
    }

    private fun measure(input: TextLayoutInput, text: AnnotatedString): MetricSample {
        val natural = measurer.measure(
            text, input.style.copy(lineHeight = TextUnit.Unspecified, textIndent = TextIndent.None, textAlign = TextAlign.Start),
            overflow = TextOverflow.Visible, softWrap = false, layoutDirection = input.layoutDirection, density = input.density,
        )
        val cursor = natural.getCursorRect(0)
        return MetricSample(natural.layoutInput, platformNaturalFontExtents(natural.layoutInput),
            NaturalFontExtents(natural.firstBaseline - cursor.top, cursor.bottom - natural.firstBaseline))
    }
}

private data class MetricCheck(val record: CaptureJson, val distinguished: Boolean)
private data class MetricSample(val input: TextLayoutInput, val raw: NaturalFontExtents?, val cursor: NaturalFontExtents)
private data class MetricRun(val sample: MetricSample, val height: Float?)

private data class MetricFixture(
    val name: String,
    val size: Float,
    val height: Float?,
    val content: List<EpubNode>,
    val fallbackText: String? = null,
) {
    fun chapter(): EpubChapter {
        val path = "EPUB/natural-metrics.xhtml"
        val paragraph = EpubElement("p", emptyMap(), content)
        val body = EpubElement("body", emptyMap(), listOf(paragraph))
        val css = "html, body, p { margin:0; padding:0 } " +
            "p { font-family:serif; font-size:${size}px; line-height:${height?.let { "${it}px" } ?: "normal"}; white-space:pre-wrap }"
        return EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(body)), listOf(EpubStyleSheet(path, css)), "/6/2")
    }
}

private fun metricFixtures(): List<MetricFixture> = buildList {
    for (size in listOf(17.25f, 18.4f, 21.75f)) {
        add(MetricFixture("explicit-$size", size, 40.75f, listOf(EpubText("Alpha\nAlpha\nAlpha"))))
        add(MetricFixture("normal-$size", size, null, listOf(EpubText("Alpha\nAlpha"))))
    }
    add(MetricFixture("fallback-bold-italic", 18.4f, null, listOf(EpubElement("span",
        mapOf("style" to "font-weight:700; font-style:italic"), listOf(EpubText("A 漢字 אבג العربية Z"))))))
    add(MetricFixture("baseline-shift-fallback", 18.4f, 40.75f, listOf(
        EpubText("A"), EpubElement("span", mapOf("style" to "font-size:12.75px; vertical-align:super; line-height:normal"),
            listOf(EpubText("2"))), EpubText("Z"),
    ), "2"))
    add(MetricFixture("emoji-fallback", 18.4f, 40.75f, listOf(EpubText("A📖Z")), "A📖Z"))
}

private fun List<MetricRun>.predictedExtents(useRaw: Boolean): NaturalFontExtents = fold(NaturalFontExtents(0f, 0f)) { used, run ->
    val metrics = (if (useRaw) run.sample.raw else null) ?: run.sample.cursor
    val halfLeading = run.height?.let { (it - metrics.ascent - metrics.descent) / 2f } ?: 0f
    NaturalFontExtents(maxOf(used.ascent, metrics.ascent + halfLeading), maxOf(used.descent, metrics.descent + halfLeading))
}

private fun metricLineRecord(line: ReaderLine, runs: List<MetricRun>): CaptureJson = mapOf(
    "displayText" to line.textLayout.layoutInput.text.text.substring(line.layoutStart, line.layoutEnd),
    "sourceRange" to listOf(line.firstOffset, line.endOffset), "startCfi" to line.firstCfi, "endCfi" to line.endCfi,
    "hardBreak" to line.hardBreak, "actualBaseline" to line.baseline, "actualHeight" to line.rect.height,
    "rect" to listOf(line.rect.left, line.rect.top, line.rect.width, line.rect.height),
    "layoutBaseline" to line.textLayout.getLineBaseline(line.textLayout.getLineForOffset(line.layoutStart)),
    "layoutOrigin" to listOf(line.layoutOrigin.x, line.layoutOrigin.y),
    "runs" to runs.mapIndexed { index, run -> run.sample.record() + mapOf("strut" to (index == 0), "lineHeightCssPx" to run.height) },
)

private fun MetricSample.record(): CaptureJson = mapOf(
    "text" to input.text.text, "rootFontSizeSp" to input.style.fontSize.value,
    "effectiveSpPx" to input.uniformNaturalFontStyle()?.fontSizePx,
    "effectiveWeight" to input.uniformNaturalFontStyle()?.style?.fontWeight?.weight,
    "effectiveStyle" to input.uniformNaturalFontStyle()?.style?.fontStyle?.toString(),
    "rawSupported" to (raw != null), "rawAscent" to raw?.ascent, "rawDescent" to raw?.descent,
    "cursorAscent" to cursor.ascent, "cursorDescent" to cursor.descent,
    "spanFontSizesSp" to input.text.spanStyles.map { it.item.fontSize.value },
)

private fun metricPageRecord(page: ReaderPage): CaptureJson = mapOf(
    "sourceText" to page.sourceText, "sourceRange" to listOf(page.firstOffset, page.endOffset),
    "startCfi" to page.firstCfi, "endCfi" to page.endCfi, "lineCount" to page.lines.size,
)

private fun verifyMetricSource(pages: List<ReaderPage>, source: String) {
    check(pages.isNotEmpty() && pages.joinToString("") { it.sourceText } == source) { "自然度量样例改变正式原文" }
    check(pages.first().firstOffset == 0 && pages.last().endOffset == source.length) { "自然度量样例改变 UTF-16 边界" }
    pages.zipWithNext().forEach { (first, next) -> check(first.endOffset == next.firstOffset) { "自然度量样例分页不连续" } }
    for (page in pages) {
        check(page.firstCfi != null && page.endCfi != null && page.lines.isNotEmpty()) { "自然度量样例缺少页 CFI" }
        check(page.firstCfi == page.lines.first().firstCfi && page.endCfi == page.lines.last().endCfi) { "自然度量样例页行 CFI 不一致" }
        check(page.lines.all { it.firstCfi != null && it.endCfi != null }) { "自然度量样例缺少行 CFI" }
    }
}

private fun verifyMetricValue(label: String, expected: Float, actual: Float) {
    check(abs(expected - actual) <= METRICS_EPSILON) { "$label 不符：expected=$expected actual=$actual" }
}

private fun EpubNode.sourceText(): String = when (this) {
    is EpubText -> text
    is EpubElement -> children.joinToString("") { it.sourceText() }
}
