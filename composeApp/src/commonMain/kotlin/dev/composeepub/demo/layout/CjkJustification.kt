package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.CssWhiteSpace
import dev.composeepub.demo.css.CssWritingMode

/**
 * 在原生断点和自然行框确定之后补齐 CJK 间隙。最终单行排版同时用于绘制和位置查询。
 * 本段只接收正体 BMP 汉字、明确列出的全角标点、全角空格和可打印 ASCII；ASCII
 * 连续段内部不拆字距。跨度只放行颜色、装饰和字体族差异，其他排版差异、脚本、
 * 复杂字簇和图片保持原生结果；原跨度始终保留在最终测量输入中。
 */
internal class CjkJustification(
    private val measurer: TextMeasurer,
    private val checkCancellation: () -> Unit = {},
) {
    fun apply(lines: List<MeasuredLine>, css: CssStyle, width: Float, rubies: List<InlineRuby> = emptyList()): List<MeasuredLine> {
        checkCancellation()
        if (!css.canJustifyCjk()) return lines
        return lines.mapIndexed { index, measured ->
            checkCancellation()
            if (index == lines.lastIndex || measured.line.hardBreak || measured.images.isNotEmpty()) measured
            else justify(measured, width, rubies)
        }
    }

    private fun justify(measured: MeasuredLine, width: Float, rubies: List<InlineRuby>): MeasuredLine {
        val line = measured.line
        val input = line.textLayout.layoutInput
        val text = input.text.subSequence(line.layoutStart, line.layoutEnd)
        if (!text.canJustifyCjk(input.style.toSpanStyle(), checkCancellation)) return measured
        val natural = measureLine(text, input)
        val naturalWidth = natural.lineRect(0, 0f, checkCancellation).width
        // 冻结引擎锁住 ruby 内及两侧的 cluster 结束边界，不把基文拆散拉伸。
        val gaps = (0 until text.text.trimEnd().length - 1).filter { offset ->
            checkCancellation()
            !(text[offset].isAsciiWordPart() && text[offset + 1].isAsciiWordPart()) && rubies.none {
                checkCancellation()
                line.layoutStart + offset + 1 in it.start..it.end
            }
        }
        // 沿用实际首字位置，既不重复施加正缩进，也不钳掉合法负缩进。
        val targetWidth = width - line.rect.left
        val layout = when {
            gaps.isEmpty() -> natural
            targetWidth <= naturalWidth -> return measured
            else -> stretch(text, input, naturalWidth, targetWidth, gaps) ?: return measured
        }
        val bounds = layout.lineRect(0, 0f, checkCancellation)
        val origin = Offset(line.rect.left - bounds.left, 0f)
        return measured.copy(line = line.withLayout(layout, origin, checkCancellation))
    }

    private fun stretch(
        text: AnnotatedString,
        input: TextLayoutInput,
        naturalWidth: Float,
        targetWidth: Float,
        gaps: List<Int>,
    ): TextLayoutResult? {
        val extra = targetWidth - naturalWidth
        val spacing = extra / gaps.size
        val first = measureLine(text.withGapSpacing(spacing, gaps, checkCancellation), input)
        val growth = first.lineRect(0, 0f, checkCancellation).width - naturalWidth
        if (growth <= 0f) return null
        // 平台对字距跨度首尾的裁切不同，以真实 TLR 的增量换算，不补固定像素。
        return measureLine(text.withGapSpacing(spacing * extra / growth, gaps, checkCancellation), input)
    }

    internal fun measureLine(text: AnnotatedString, input: TextLayoutInput): TextLayoutResult {
        checkCancellation()
        return measurer.measure(
            // 原段的缩进和对齐已经由 line.rect.left 与最终 origin 持有。切片须从局部零点测量，
            // 否则 intrinsic 宽度不含缩进却再次扣缩进，可截断末字并触发原生 Justify 二次拉伸。
            text = text, style = input.style.copy(textAlign = TextAlign.Left, textIndent = TextIndent.None),
            overflow = TextOverflow.Visible, softWrap = false,
            maxLines = 1, layoutDirection = input.layoutDirection, density = input.density, skipCache = true,
        ).also { checkCancellation() }
    }
}

private fun CssStyle.canJustifyCjk(): Boolean =
    textAlign == CssTextAlign.Justify && direction == CssDirection.Ltr && !italic &&
        writingMode == CssWritingMode.HorizontalTb && letterSpacing == 0f && wordSpacing == 0f &&
        whiteSpace != CssWhiteSpace.Pre && whiteSpace != CssWhiteSpace.NoWrap

private fun AnnotatedString.canJustifyCjk(base: SpanStyle, checkCancellation: () -> Unit): Boolean {
    if (length < 2 || !text.all { checkCancellation(); it.isSimpleCjk() || it in ' '..'~' } ||
        text.none { checkCancellation(); it.isSimpleHan() }) return false
    val style = spanStyles.firstOrNull()?.item ?: return false
    val metrics = base.merge(style).justificationMetrics()
    return spanStyles.all {
        checkCancellation()
        val span = it.item
        span.baselineShift == null && span.textGeometricTransform == null && span.fontStyle != FontStyle.Italic &&
            (span.letterSpacing == 0.sp || span.letterSpacing == TextUnit.Unspecified) &&
            base.merge(span).justificationMetrics() == metrics
    }
}

private fun SpanStyle.justificationMetrics(): SpanStyle = copy(color = Color.Unspecified, textDecoration = null, fontFamily = null)

private fun Char.isSimpleCjk(): Boolean =
    isSimpleHan() || this == '\u3000' || this in "、。，．；：？！「」『』（）〔〕【】《》〈〉"

private fun Char.isSimpleHan(): Boolean = this in '\u3400'..'\u4dbf' || this in '\u4e00'..'\u9fff'

/** 冻结 auto 规则把 ASCII 标点也视作连续词的一部分，空格仍提供可拉伸边界。 */
private fun Char.isAsciiWordPart(): Boolean = this in '!'..'~'

private fun AnnotatedString.withGapSpacing(spacing: Float, gaps: List<Int>, checkCancellation: () -> Unit): AnnotatedString {
    val builder = AnnotatedString.Builder(this)
    // 当前快路径每个字符都是完整 BMP 字簇；仅在允许的边界左侧加字距，词内及末字之后不加。
    for (offset in gaps) {
        checkCancellation()
        builder.addStyle(SpanStyle(letterSpacing = spacing.sp), offset, offset + 1)
    }
    return builder.toAnnotatedString()
}

private fun ReaderLine.withLayout(layout: TextLayoutResult, origin: Offset, checkCancellation: () -> Unit): ReaderLine {
    val start = layoutStart
    return copy(
        rect = layout.lineRect(0, origin.x, checkCancellation), baseline = layout.firstBaseline,
        layoutStart = 0, layoutEnd = layoutEnd - start, textLayout = layout, layoutOrigin = origin,
        sourceRuns = sourceRuns.map { run ->
            checkCancellation()
            run.copy(
                layoutStart = run.layoutStart - start, layoutEnd = run.layoutEnd - start,
                aliases = run.aliases.map { checkCancellation(); it.copy(layoutOffset = it.layoutOffset - start) },
            )
        },
        sourceMarkers = sourceMarkers.map { checkCancellation(); it.copy(layoutOffset = it.layoutOffset - start) },
        emphasisRuns = emphasisRuns.mapNotNull { range ->
            val from = maxOf(range.start, start) - start
            val until = minOf(range.end, layoutEnd) - start
            if (from < until) AnnotatedString.Range(range.item, from, until) else null
        },
    )
}
