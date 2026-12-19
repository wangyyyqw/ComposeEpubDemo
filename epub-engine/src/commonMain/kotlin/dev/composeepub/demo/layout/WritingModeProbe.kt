package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText

internal data class WritingModeProbe(val size: Size, val runs: List<WritingProbeRun>)

internal data class WritingProbeRun(
    val layout: TextLayoutResult,
    val rect: Rect,
    val rotationDegrees: Float,
    val domPath: List<Int>?,
    val domStart: Int,
    val domEnd: Int,
    val annotation: Boolean,
)

/** 小段 HTML 的竖排与注音探针。结果携带原 DOM 的 UTF-16 位置及可直接绘制的文字度量。 */
internal fun measureWritingModeProbe(
    block: StyledElement,
    inlineLimit: Float,
    measurer: TextMeasurer,
    fontFamilyFor: (List<String>) -> FontFamily? = { null },
): WritingModeProbe {
    val mode = block.style.writingMode
    val vertical = mode != CssWritingMode.HorizontalTb
    val cells = ProbeMarkup(vertical).read(block).map { cell ->
        val base = cell.base.map { it.measure(measurer, fontFamilyFor, vertical) }
        val ruby = cell.ruby?.measure(measurer, fontFamilyFor, vertical)
        MeasuredProbeCell(base, ruby)
    }
    val sizes = cells.map { ProbeCellSize(it.base.map(ProbeText::size), it.ruby?.size) }
    val placement = placeWritingProbe(sizes, mode, inlineLimit, block.style.lineHeight ?: block.style.fontSize)
    val runs = buildList {
        for ((cell, position) in cells.zip(placement.cells)) {
            for ((text, rect) in cell.base.zip(position.base)) add(text.at(rect, annotation = false))
            val ruby = cell.ruby ?: continue
            val rect = position.ruby ?: continue
            add(ruby.at(rect, annotation = true))
        }
    }
    return WritingModeProbe(placement.size, runs)
}

internal fun DrawScope.drawWritingModeProbe(probe: WritingModeProbe) {
    for (run in probe.runs) {
        if (run.rotationDegrees == 0f) {
            withTextStyleCache { drawText(run.layout, topLeft = run.rect.topLeft) }
        } else {
            withTransform({
                translate(run.rect.right, run.rect.top)
                rotate(run.rotationDegrees, pivot = Offset.Zero)
            }) { withTextStyleCache { drawText(run.layout) } }
        }
    }
}

private data class ProbeMarkupCell(val base: List<ProbeSource>, val ruby: ProbeSource? = null)

private data class MeasuredProbeCell(val base: List<ProbeText>, val ruby: ProbeText?)

private class ProbeMarkup(private val vertical: Boolean) {
    fun read(block: StyledElement): List<ProbeMarkupCell> = buildList {
        for (child in block.children) append(child, block.style)
    }

    private fun MutableList<ProbeMarkupCell>.append(node: StyledNode, style: CssStyle) {
        when (node) {
            is StyledText -> addAll(node.probeSources(style, vertical).map { ProbeMarkupCell(listOf(it)) })
            is StyledElement -> {
                if (node.style.display == CssDisplay.None || node.tag == "rp" || node.tag == "rt") return
                if (node.tag == "ruby") addAll(node.rubyCells())
                else for (child in node.children) append(child, node.style)
            }
        }
    }

    private fun StyledElement.rubyCells(): List<ProbeMarkupCell> = buildList {
        val base = mutableListOf<ProbeMarkupCell>()
        for (child in children) {
            if (child is StyledElement && child.tag == "rt") {
                val value = if (child.style.display == CssDisplay.None) "" else child.annotationText()
                if (base.isEmpty() || value.isEmpty()) continue
                val label = ProbeSource(value, child.style, child.sourcePath, 0, value.length, vertical)
                add(ProbeMarkupCell(base.flatMap(ProbeMarkupCell::base), label))
                base.clear()
            } else {
                base.append(child, style)
            }
        }
        addAll(base)
    }
}

private fun StyledElement.annotationText(): String = buildString {
    for (child in children) when (child) {
        is StyledText -> append(child.text)
        is StyledElement -> if (child.style.display != CssDisplay.None) append(child.annotationText())
    }
}

private fun StyledText.probeSources(style: CssStyle, vertical: Boolean): List<ProbeSource> = buildList {
    var start = 0
    while (start < text.length) {
        val rotate = vertical && text[start].isWesternProbeCharacter()
        var end = when {
            !vertical -> text.length
            text[start].isHighSurrogate() && text.getOrNull(start + 1)?.isLowSurrogate() == true -> start + 2
            else -> start + 1
        }
        if (rotate) while (end < text.length && text[end].isWesternProbeCharacter()) end++
        add(ProbeSource(text.substring(start, end), style, sourcePath, start, end, rotate))
        start = end
    }
}

private fun Char.isWesternProbeCharacter(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'

private data class ProbeSource(
    val text: String,
    val css: CssStyle,
    val domPath: List<Int>?,
    val start: Int,
    val end: Int,
    val rotate: Boolean,
) {
    fun measure(
        measurer: TextMeasurer,
        fontFamilyFor: (List<String>) -> FontFamily?,
        vertical: Boolean,
    ): ProbeText {
        val family = fontFamilyFor(css.fontFamilies) ?: css.fontFamilies.composeFamily()
        val span = css.toSpanStyle(css.backgroundColor, family)
        val result = withTextStyleCache { measurer.measure(
            text = text,
            style = TextStyle.Default.merge(span),
            softWrap = false,
            overflow = TextOverflow.Visible,
            density = cssDensity,
        ) }
        val raw = Size(result.multiParagraph.width, result.multiParagraph.height)
        val size = if (!vertical || rotate) raw else Size(raw.height, raw.width)
        return ProbeText(result, size, this)
    }
}

private data class ProbeText(val layout: TextLayoutResult, val size: Size, val source: ProbeSource) {
    fun at(rect: Rect, annotation: Boolean): WritingProbeRun = WritingProbeRun(
        layout, rect, if (source.rotate) 90f else 0f, source.domPath, source.start, source.end, annotation,
    )
}
