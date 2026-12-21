package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssRubyAlign
import dev.composeepub.demo.css.CssRubyPosition
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssWritingMode

/** 基文范围属于最终宿主 TLR；注音不占正文码元或宽度。 */
internal data class MeasuredRuby(
    val layout: TextLayoutResult,
    val origin: Offset,
    val baseStart: Int,
    val baseEnd: Int,
    val style: CssStyle?,
    val top: Float,
)

internal class HorizontalRubyLayout(
    private val measurer: TextMeasurer,
    private val metrics: TextLineMetrics,
    private val checkCancellation: () -> Unit = {},
) {
    fun apply(
        paragraph: InlineParagraph,
        original: List<MeasuredLine>,
        final: List<MeasuredLine>,
        writingMode: CssWritingMode,
        measuredMap: Utf16TextMap? = null,
    ): List<MeasuredLine> {
        if (paragraph.rubies.isEmpty() || writingMode != CssWritingMode.HorizontalTb) return final
        return final.mapIndexed { index, measured ->
            checkCancellation()
            val hostMeasured = original[index]
            val host = hostMeasured.line
            val rubies = paragraph.rubies.filter {
                checkCancellation()
                it.start >= hostMeasured.paragraphStart && it.start < hostMeasured.paragraphEnd
            }
                .mapNotNull { place(it, paragraph, host, measured.line,
                    hostMeasured.paragraphStart, hostMeasured.paragraphEnd, measuredMap) }
            if (rubies.isEmpty()) return@mapIndexed measured
            val previous = final.getOrNull(index - 1)
            val box = if (previous == null) measured.box else measured.clearPreviousLine(previous, rubies)
            measured.copy(rubies = rubies, box = box)
        }
    }

    /** 同一行只补足最高注音缺少的空间，基文和注音一起下移，不改变后续行的间距。 */
    private fun MeasuredLine.clearPreviousLine(previous: MeasuredLine, notes: List<MeasuredRuby>): LineBox {
        val bounds = previous.line.rect
        val top = notes.asSequence().filter {
            it.top < line.baseline && it.origin.x < bounds.right && it.origin.x + it.layout.multiParagraph.width > bounds.left
        }.minOfOrNull { it.top } ?: return box
        val previousBottom = previous.box.ascent + previous.box.contentDescent - previous.box.height
        val extra = previousBottom - (box.ascent + top - line.baseline)
        if (extra <= 0f) return box
        return box.copy(ascent = box.ascent + extra, height = box.height + extra)
    }

    private fun place(ruby: InlineRuby, paragraph: InlineParagraph, host: ReaderLine, final: ReaderLine,
        hostStart: Int, hostEnd: Int, measuredMap: Utf16TextMap?): MeasuredRuby? {
        checkCancellation()
        val end = minOf(ruby.end, hostEnd - if (host.hardBreak) 1 else 0)
        if (end <= ruby.start) return null
        // 行度量仍读计划坐标；只有已还原为原显示片段的最终宿主才在这里映射一次。
        val from = if (final.originalDisplayText != null) {
            (measuredMap?.sourceAt(ruby.start) ?: ruby.start) - final.originalDisplayStart
        } else final.layoutStart + ruby.start - hostStart
        val until = if (final.originalDisplayText != null) {
            (measuredMap?.sourceAt(end) ?: end) - final.originalDisplayStart
        } else final.layoutStart + end - hostStart
        if (until <= from) return null
        val extents = metrics.contentExtents(ruby.start, end, paragraph.styles) ?: return null
        checkCancellation()
        val bounds = final.textLayout.rangeHorizontalBounds(from, until, checkCancellation) ?: return null
        val base = Rect(bounds.first + final.layoutOrigin.x, final.baseline - extents.ascent,
            bounds.second + final.layoutOrigin.x, final.baseline + extents.descent)
        val layout = measure(ruby, final.textLayout.layoutInput)
        val natural = layout.naturalFontExtents()
        checkCancellation()
        val top = layout.firstBaseline - natural.ascent
        val bottom = layout.lastBaseline + natural.descent
        val slack = base.width - layout.multiParagraph.width
        val dx = if (ruby.style.align != CssRubyAlign.Start) slack / 2f
            else if (ruby.style.direction == CssDirection.Rtl) slack else 0f
        val y = if (ruby.style.position == CssRubyPosition.Under) base.bottom - top else base.top - bottom
        return MeasuredRuby(layout, Offset(base.left + dx, y), from, until, ruby.style.inline.spacingCss, y + top)
    }

    private fun measure(ruby: InlineRuby, input: TextLayoutInput): TextLayoutResult {
        val builder = AnnotatedString.Builder(ruby.text)
        ruby.style.inline.paint?.let { builder.addReaderPaint(it, 0, ruby.text.length) }
        checkCancellation()
        return withTextStyleCache { measurer.measure(
            // 注音的有效字号直接成为根 Sp，不再添加会被 Android 取整的冗余字号跨度。
            text = builder.toAnnotatedString(),
            style = input.style.merge(ruby.style.inline.span).copy(
                lineHeight = TextUnit.Unspecified, textIndent = TextIndent.None, textAlign = TextAlign.Left,
            ),
            overflow = TextOverflow.Visible, softWrap = false, layoutDirection = input.layoutDirection,
            density = input.density, fontFamilyResolver = input.fontFamilyResolver, skipCache = true,
        ) }.also { checkCancellation() }
    }
}

private fun TextLayoutResult.rangeHorizontalBounds(start: Int, end: Int, checkCancellation: () -> Unit): Pair<Float, Float>? {
    var left = Float.POSITIVE_INFINITY
    var right = Float.NEGATIVE_INFINITY
    for (offset in start until end) {
        checkCancellation()
        val bounds = getBoundingBox(offset)
        if (bounds.width <= 0f) continue
        left = minOf(left, bounds.left)
        right = maxOf(right, bounds.right)
    }
    return if (left.isFinite()) left to right else null
}
