package dev.composeepub.demo.layout

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssVerticalAlign
import dev.composeepub.demo.css.CssWritingMode

internal data class LineBox(
    val ascent: Float,
    val height: Float,
    val trimTop: Float = 0f,
    val trimBottom: Float = 0f,
    val trimMargin: Boolean = false,
)

internal fun CssStyle.allowsTextEdgeTrim(): Boolean =
    writingMode == CssWritingMode.HorizontalTb && height == null &&
        (backgroundColor?.shr(24) ?: 0u) == 0u && padding.top.value == 0f && padding.bottom.value == 0f &&
        display != CssDisplay.ListItem && display != CssDisplay.Table && display != CssDisplay.Flex

internal class TextLineMetrics(
    private val measurer: TextMeasurer,
    layout: TextLayoutResult,
    private val css: CssStyle,
    private val trimTextEdges: Boolean,
) {
    private val input = layout.layoutInput
    private val text = input.text
    private val naturalStyle = input.style.copy(
        lineHeight = TextUnit.Unspecified, textIndent = TextIndent.None, textAlign = TextAlign.Start,
    )
    private val strut by lazy { natural(AnnotatedString("x")).withLeading(css.lineHeight) }

    fun box(
        line: ReaderLine,
        runs: List<AnnotatedString.Range<InlineStyle>>,
        images: List<MeasuredInlineImage>,
    ): LineBox {
        val start = line.layoutStart
        val end = line.layoutEnd - if (line.hardBreak) 1 else 0
        var used = strut
        var content = FontExtents(0f, 0f)
        var canTrim = trimTextEdges && (start until end).any { text.text[it] != '\uFFFC' && !text.text[it].isWhitespace() }
        for (run in runs) {
            val from = maxOf(start, run.start)
            val until = minOf(end, run.end)
            if (from >= until || run.item.isImage) continue
            val raw = natural(text.subSequence(from, until))
            content = content.merge(raw)
            used = used.merge(raw.withLeading(run.item.lineHeight))
            canTrim = canTrim && run.item.trimTextEdges
        }
        var edgeAlignedHeight = 0f
        for (image in images) {
            val alignment = image.item.alignment
            if (alignment.align == CssVerticalAlign.Top || alignment.align == CssVerticalAlign.Bottom) {
                edgeAlignedHeight = maxOf(edgeAlignedHeight, image.height)
                canTrim = false
            } else {
                val ascent = alignment.ascent(image.height)
                val imageExtents = FontExtents(ascent, image.height - ascent)
                used = used.merge(imageExtents)
                content = content.merge(imageExtents)
            }
        }
        val height = maxOf(used.ascent + used.descent, edgeAlignedHeight, 1f)
        return LineBox(
            used.ascent, height,
            if (canTrim) (used.ascent - content.ascent).coerceAtLeast(0f) else 0f,
            if (canTrim) (used.descent - content.descent).coerceAtLeast(0f) else 0f,
            canTrim,
        )
    }

    private fun natural(text: AnnotatedString): FontExtents {
        val layout = measurer.measure(
            text = text, style = naturalStyle, overflow = TextOverflow.Visible, softWrap = false,
            layoutDirection = input.layoutDirection, density = cssDensity,
        )
        // 光标上下沿使用排版引擎的原生行度量。
        val bounds = layout.getCursorRect(0)
        return FontExtents(layout.firstBaseline - bounds.top, bounds.bottom - layout.firstBaseline)
    }
}

private data class FontExtents(val ascent: Float, val descent: Float) {
    fun merge(other: FontExtents): FontExtents = FontExtents(maxOf(ascent, other.ascent), maxOf(descent, other.descent))

    fun withLeading(lineHeight: Float?): FontExtents {
        if (lineHeight == null) return this
        val halfLeading = (lineHeight - ascent - descent) / 2f
        return FontExtents(ascent + halfLeading, descent + halfLeading)
    }
}
