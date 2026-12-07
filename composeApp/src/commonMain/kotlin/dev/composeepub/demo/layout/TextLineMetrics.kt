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
import kotlin.math.roundToInt

internal data class LineBox(
    val ascent: Float,
    val height: Float,
    val trimTop: Float = 0f,
    val trimBottom: Float = 0f,
    val trimMargin: Boolean = false,
    val contentAscent: Float = 0f,
    val contentDescent: Float = 0f,
)

/** 只有已提升为整纸背景的真实 body 可以忽略背景；其他装饰条件不变。 */
internal fun CssStyle.allowsTextEdgeTrim(ignoreBackground: Boolean = false): Boolean =
    writingMode == CssWritingMode.HorizontalTb && height == null &&
        (ignoreBackground || (backgroundColor?.shr(24) ?: 0u) == 0u) &&
        padding.top.value == 0f && padding.bottom.value == 0f &&
        display != CssDisplay.ListItem && display != CssDisplay.Table && display != CssDisplay.Flex

internal class TextLineMetrics(
    private val measurer: TextMeasurer,
    layout: TextLayoutResult,
    private val css: CssStyle,
    private val trimTextEdges: Boolean,
    private val checkCancellation: () -> Unit = {},
) {
    private val input = layout.layoutInput
    private val text = input.text
    private val naturalStyle = input.style.copy(
        lineHeight = TextUnit.Unspecified, textIndent = TextIndent.None, textAlign = TextAlign.Start,
    )
    private val strut by lazy { natural(AnnotatedString("x")).withLeading(css.lineHeight) }

    /** 只取选中基文自身的自然框；不混入段落 strut、其他大字号或作者行高。 */
    fun contentExtents(start: Int, end: Int, runs: List<AnnotatedString.Range<InlineStyle>>): NaturalFontExtents? {
        var result: FontExtents? = null
        for (run in runs) {
            checkCancellation()
            val from = maxOf(start, run.start)
            val until = minOf(end, run.end)
            if (from >= until || run.item.isImage) continue
            val raw = natural(text.subSequence(from, until))
            result = result?.merge(raw) ?: raw
        }
        return result?.let { NaturalFontExtents(it.ascent, it.descent) }
    }

    fun box(
        line: ReaderLine,
        runs: List<AnnotatedString.Range<InlineStyle>>,
        images: List<MeasuredInlineImage>,
        hasRuby: Boolean,
        boxes: List<InlineBox> = emptyList(),
    ): LineBox {
        val start = line.layoutStart
        val end = line.layoutEnd - if (line.hardBreak) 1 else 0
        var used = strut
        var content = FontExtents(0f, 0f)
        var canTrim = trimTextEdges && !hasRuby && (start until end).any { text.text[it] != '\uFFFC' && !text.text[it].isWhitespace() }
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
        for (box in boxes) {
            if (box.alignment.align == CssVerticalAlign.Top || box.alignment.align == CssVerticalAlign.Bottom) {
                edgeAlignedHeight = maxOf(edgeAlignedHeight, box.outerHeight)
            } else {
                val extents = FontExtents(box.ascent, box.outerHeight - box.ascent)
                used = used.merge(extents)
                content = content.merge(extents)
            }
            canTrim = false
        }
        val height = maxOf(used.height(css.lineHeight), edgeAlignedHeight, 1f)
        return LineBox(
            used.ascent, height,
            if (canTrim) (used.ascent - content.ascent).coerceAtLeast(0f) else 0f,
            if (canTrim) (used.descent - content.descent).coerceAtLeast(0f) else 0f,
            canTrim,
            content.ascent,
            content.descent,
        )
    }

    private fun natural(text: AnnotatedString): FontExtents {
        checkCancellation()
        val layout = measurer.measure(
            text = text, style = naturalStyle, overflow = TextOverflow.Visible, softWrap = false,
            layoutDirection = input.layoutDirection, density = cssDensity,
        )
        checkCancellation()
        val raw = layout.naturalFontExtents()
        checkCancellation()
        return FontExtents(raw.ascent, raw.descent)
    }
}

internal fun TextLayoutResult.naturalFontExtents(): NaturalFontExtents {
    platformNaturalFontExtents(layoutInput)?.let { return it }
    // 不支持的平台或跨度继续使用同一排版结果；Android 光标高度本身为整数。
    val bounds = getCursorRect(0)
    return NaturalFontExtents(firstBaseline - bounds.top, bounds.bottom - firstBaseline)
}

private data class FontExtents(val ascent: Float, val descent: Float) {
    fun merge(other: FontExtents): FontExtents = FontExtents(maxOf(ascent, other.ascent), maxOf(descent, other.descent))

    // normal 与冻结引擎一致：两侧各自取整；自然 baseline 仍保留原始小数。
    fun height(lineHeight: Float?): Float = if (lineHeight == null) {
        (ascent.roundToInt() + descent.roundToInt()).toFloat()
    } else ascent + descent

    fun withLeading(lineHeight: Float?): FontExtents {
        if (lineHeight == null) return this
        val halfLeading = (lineHeight - ascent - descent) / 2f
        return FontExtents(ascent + halfLeading, descent + halfLeading)
    }
}
