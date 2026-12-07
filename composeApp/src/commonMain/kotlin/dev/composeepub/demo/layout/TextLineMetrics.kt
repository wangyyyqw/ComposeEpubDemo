package dev.composeepub.demo.layout

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssVerticalAlign
import dev.composeepub.demo.css.CssWritingMode
import kotlin.math.roundToInt
import kotlin.math.abs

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
    private val strut by lazy { leading(AnnotatedString("x"), css.lineHeight) }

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
            used = used.merge(leading(text.subSequence(from, until), run.item.lineHeight, raw))
            canTrim = canTrim && run.item.trimTextEdges
        }
        val textHeight = used.height(css.lineHeight)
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
        // 图片和原子盒继续保留实际小数尺寸；原生文字行高取整不作用于外部盒。
        val measuredHeight = if (css.lineHeight != null && (images.isNotEmpty() || boxes.isNotEmpty())) {
            maxOf(textHeight, used.ascent + used.descent)
        } else used.height(css.lineHeight)
        val height = maxOf(measuredHeight, edgeAlignedHeight, 1f)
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

    private fun leading(
        text: AnnotatedString,
        lineHeight: Float?,
        raw: FontExtents = natural(text),
    ): FontExtents {
        if (lineHeight == null) return raw
        checkCancellation()
        val layout = measurer.measure(
            text = text, style = naturalStyle.copy(lineHeight = lineHeight.sp),
            overflow = TextOverflow.Visible, softWrap = false,
            layoutDirection = input.layoutDirection, density = cssDensity,
        )
        checkCancellation()
        // Android 的公开塑形扩展只返回自然范围，沿用其既有 leading 规则。
        if (platformNaturalFontExtents(layout.layoutInput) != null) return raw.withLeading(lineHeight)
        // 同一完整 run 的公开光标保留原生逐字体 leading 合并，不能先合并自然上下沿。
        val bounds = layout.getCursorRect(0)
        checkCancellation()
        return FontExtents(layout.firstBaseline - bounds.top, bounds.bottom - layout.firstBaseline)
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
    } else {
        val measured = (ascent + descent).roundToInt().toFloat()
        // 与冻结产品相同：只把接近作者行高的原生取整还原为小数；fallback 扩展仍保留。
        if (abs(measured - lineHeight) <= .6f) lineHeight else measured
    }

    fun withLeading(lineHeight: Float?): FontExtents {
        if (lineHeight == null) return this
        val halfLeading = (lineHeight - ascent - descent) / 2f
        return FontExtents(ascent + halfLeading, descent + halfLeading)
    }
}
