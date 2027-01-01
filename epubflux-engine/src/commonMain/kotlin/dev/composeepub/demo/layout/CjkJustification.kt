package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.CssTextJustify
import dev.composeepub.demo.css.CssWhiteSpace
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.hangEnd

internal const val CjkGapFontFeatureSettings = "liga 0, clig 0"

private typealias TextAnnotationRange = AnnotatedString.Range<out AnnotatedString.Annotation>

/** 原断点及垂直行盒确定后，最终单行 TLR 共同驱动绘制、盒位置与原文命中。 */
internal class CjkJustification(
    private val measurer: TextMeasurer,
    private val checkCancellation: () -> Unit = {},
) {
    private data class MeasureKey(
        val input: TextLayoutInput, val mode: CssTextJustify,
        val gaps: List<Int> = emptyList(), val extra: Float = 0f, val naturalWidth: Float = 0f,
    )
    private val layouts = linkedMapOf<MeasureKey, TextLayoutResult>()

    fun apply(lines: List<MeasuredLine>, css: CssStyle, width: Float, paragraph: InlineParagraph): List<MeasuredLine> {
        checkCancellation()
        if (css.writingMode != CssWritingMode.HorizontalTb) return lines
        val lastMayJustify = css.textJustify == CssTextJustify.JustifyAll || css.textAlignLast == CssTextAlign.Justify
        return lines.mapIndexed { index, measured ->
            checkCancellation()
            val final = index == lines.lastIndex || measured.line.hardBreak
            val align = if (final) css.textAlignLast ?: css.textAlign.takeUnless { it == CssTextAlign.Justify }
                ?: CssTextAlign.Start else css.textAlign
            val stretch = align == CssTextAlign.Justify || final && lastMayJustify
            if (!stretch && !(final && css.textAlignLast != null) && !(css.textAlign == CssTextAlign.Justify && !final)) measured
            else align(measured, css, width, paragraph, align, stretch && (!final || lastMayJustify))
        }
    }

    /** 正式正文的小余量后处理；保留段落断点、CSS 对齐与垂直行盒。 */
    fun fillProseLines(lines: List<MeasuredLine>, css: CssStyle, width: Float,
        paragraph: InlineParagraph): List<MeasuredLine> {
        checkCancellation()
        if (paragraph.proseLineFillOwner?.eligible != true || lines.size < 2 ||
            css.writingMode != CssWritingMode.HorizontalTb || css.direction != CssDirection.Ltr ||
            css.textAlign !in setOf(CssTextAlign.Left, CssTextAlign.Start) ||
            css.letterSpacing < 0f || css.wordSpacing != 0f || css.hasAuthoredProseSpacing ||
            css.initialLetterLines != null || paragraph.rubies.isNotEmpty() || paragraph.boxes.isNotEmpty() ||
            paragraph.styles.any { range -> checkCancellation(); range.item.preventsProseFill(css) }
        ) return lines
        return lines.map { measured ->
            checkCancellation()
            fillProseLine(measured, css, width)
        }
    }

    private fun InlineStyle.preventsProseFill(css: CssStyle): Boolean = hasAuthoredProseSpacing ||
        (computedFontSize ?: spacingCss?.fontSize ?: css.fontSize) != css.fontSize ||
        (span.baselineShift?.multiplier ?: 0f) != 0f || wordSpacing != 0f ||
        (spacingCss?.letterSpacing ?: span.letterSpacing.takeIf { it.isSp }?.value ?: 0f) != css.letterSpacing

    private fun fillProseLine(measured: MeasuredLine, css: CssStyle, width: Float): MeasuredLine {
        val line = measured.line
        if (measured.isParagraphLast || line.hardBreak || line.hyphenTail != null || measured.boxes.isNotEmpty() ||
            measured.images.isNotEmpty() || measured.offsetX != measured.indent ||
            line.spacing?.justifyGaps?.isNotEmpty() == true) return measured
        val slack = width - measured.offsetX - line.rect.width
        if (!slack.isFinite() || slack <= .01f) return measured
        val input = line.textLayout.layoutInput
        if (input.text.hasStringAnnotations(INLINE_INSET, line.layoutStart, line.layoutEnd)) return measured
        val text = line.originalDisplayText ?: input.text.subSequence(line.layoutStart, line.layoutEnd)
        if (text.text.indices.count { index -> checkCancellation(); text.text.justifyCodePointAt(index).isProseHan() } < 12) return measured
        val locked = line.spacing?.lockedGaps.orEmpty()
        val gaps = cjkJustifyGapOffsets(text.text, checkCancellation = checkCancellation).filter { offset ->
            val left = text.text.justifyCodePointAt(offset)
            val next = offset + if (left > 0xffff) 2 else 1
            offset !in locked && left.isProseHan() && text.text.justifyCodePointAt(next).isProseHan()
        }
        if (gaps.size < 8 || slack / gaps.size > css.fontSize * .1f) return measured
        val singleInput = input.copyForJustification(text, emptyList())
        val natural = measureLine(text, singleInput)
        val naturalWidth = natural.justifyBounds(checkCancellation).width
        val layout = stretch(singleInput, naturalWidth, slack, gaps, CssTextJustify.Auto)
        val bounds = layout.justifyBounds(checkCancellation)
        val origin = Offset(measured.offsetX - bounds.left, line.baseline - layout.firstBaseline)
        return measured.copy(line = line.withLayout(layout, origin, bounds, checkCancellation).copy(
            spacing = (line.spacing ?: LineSpacing.empty).withJustifyGaps(gaps),
        ))
    }

    private fun align(
        measured: MeasuredLine, css: CssStyle, width: Float, paragraph: InlineParagraph,
        align: CssTextAlign, stretch: Boolean,
    ): MeasuredLine {
        val line = measured.line
        val input = line.textLayout.layoutInput
        val singleInput = line.justificationInput(input)
        val text = singleInput.text
        val natural = if (singleInput === input && input.isNaturalJustificationInput() &&
            !line.textLayout.multiParagraph.intrinsics.hasStaleResolvedFonts
        ) line.textLayout else measureLine(text, singleInput, css.textJustify)
        val naturalWidth = natural.justifyBounds(checkCancellation).width
        val indent = if (measured.flowStart == 0 && css.whiteSpace != CssWhiteSpace.Pre && css.whiteSpace != CssWhiteSpace.NoWrap) {
            css.textIndentLength.resolve(width)
        } else 0f
        val tailWidth = line.hyphenTail?.advance ?: 0f
        val slack = width - indent - naturalWidth - tailWidth
        val locked = line.spacing?.lockedGaps.orEmpty()
        val gaps = if (stretch) cjkJustifyGapOffsets(text.text, css.textJustify, checkCancellation).filter { offset ->
            val start = if (line.originalDisplayText != null) line.originalDisplayStart else measured.paragraphStart
            val boundary = start + offset + if (text.text.justifyCodePointAt(offset) > 0xffff) 2 else 1
            offset !in locked && paragraph.rubies.none { checkCancellation(); boundary in it.start..it.end }
        } else emptyList()
        val extra = if (css.hangEnd && !measured.isParagraphLast && !line.hardBreak && tailWidth == 0f) {
            // 用挤压之后的句读实际占宽作为悬挂量，保留原断点和普通对齐的自然余量。
            val end = text.text.indexOfLast { !it.isWhitespace() }
            if (end >= 0 && text[end] in "，。、；：？！…") slack + natural.getBoundingBox(end).width else slack
        } else slack
        val layout = if (extra > 0f && gaps.isNotEmpty()) stretch(singleInput, naturalWidth, extra, gaps, css.textJustify)
            else natural
        val bounds = layout.justifyBounds(checkCancellation)
        // 冻结居中/靠右的起点由自然宽计算；justify-all 不会抹掉这个偏移。
        val fraction = when (align) {
            CssTextAlign.Center -> .5f
            CssTextAlign.Right -> 1f
            CssTextAlign.Start -> if (css.direction == CssDirection.Rtl) 1f else 0f
            CssTextAlign.End -> if (css.direction == CssDirection.Rtl) 0f else 1f
            else -> 0f
        }
        val origin = Offset(indent + slack * fraction - bounds.left, line.baseline - layout.firstBaseline)
        // 冻结显式 justify 拉正文，但尾字形仍画在自然 line.width 的末端。
        val final = line.withLayout(layout, origin, bounds, checkCancellation).copy(
            hyphenTail = line.hyphenTail?.copy(offsetX = naturalWidth),
            // 合法间隙独立于实际拉伸量；自然满行及无标点计划的行也保留同一决定。
            spacing = (line.spacing ?: LineSpacing.empty).withJustifyGaps(gaps),
        )
        val paragraphStart = line.originalDisplayStart.takeIf { line.originalDisplayText != null } ?: measured.paragraphStart
        val paragraphEnd = line.originalDisplayText?.let { paragraphStart + it.length } ?: measured.paragraphEnd
        val imageOffsets = paragraph.images.filter {
            it.layoutOffset in paragraphStart until paragraphEnd
        }.mapNotNull { image ->
            val offset = line.layoutStart + image.layoutOffset - paragraphStart
            offset.takeIf {
                val index = input.placeholders.indexOfFirst { slot -> slot.start == offset }
                index >= 0 && line.textLayout.placeholderRects[index] != null
            }
        }
        return measured.copy(line = final,
            images = measured.images.mapIndexed { index, image ->
                val dx = placeholderShift(input, layout, line, imageOffsets[index])
                image.withGeometry(rect = image.rect.translate(dx, 0f), drawRect = image.drawRect?.translate(dx, 0f))
            },
            boxes = measured.boxes.map { box ->
                val offset = line.layoutStart + box.box.layoutOffset - paragraphStart
                box.copy(rect = box.rect.translate(placeholderShift(input, layout, line, offset), 0f))
            })
    }

    private fun placeholderShift(input: TextLayoutInput, final: TextLayoutResult, line: ReaderLine, offset: Int): Float {
        val before = input.placeholders.indexOfFirst { it.start == offset }
        val after = final.layoutInput.placeholders.indexOfFirst { it.start == offset - line.layoutStart }
        return checkNotNull(final.placeholderRects[after]).left - checkNotNull(line.textLayout.placeholderRects[before]).left
    }

    private fun stretch(
        input: TextLayoutInput, naturalWidth: Float, extra: Float, gaps: List<Int>, mode: CssTextJustify,
    ): TextLayoutResult = cached(MeasureKey(input, mode, gaps, extra, naturalWidth)) {
        val text = input.text
        val styles = text.gapStyles(gaps, input.style.toSpanStyle())
        // 公共注解遍历保留全部类型和顺序。后续探针只追加逐间隙跨度，复用原文字串。
        val annotations = ArrayList<TextAnnotationRange>()
        text.mapAnnotations { range ->
            checkCancellation()
            annotations += range
            range
        }
        val zero = measure(text.withGapSpacing(0f, styles, annotations), input)
        val zeroWidth = zero.justifyBounds(checkCancellation).width
        val spacing = maxOf(extra / gaps.size, 1f)
        val sample = measure(text.withGapSpacing(spacing, styles, annotations), input)
        val growth = sample.justifyBounds(checkCancellation).width - zeroWidth
        if (growth <= 0f) return@cached zero
        val corrected = spacing * (naturalWidth + extra - zeroWidth) / growth
        when (corrected) {
            0f -> zero
            spacing -> sample
            else -> measure(text.withGapSpacing(corrected, styles, annotations), input)
        }
    }

    internal fun measureLine(
        text: AnnotatedString, input: TextLayoutInput, mode: CssTextJustify = CssTextJustify.Auto,
    ): TextLayoutResult {
        // 只保留实际塑形的单行，避免键持有整段文字及已失效的换行约束。
        val single = TextLayoutInput(text, input.style.copy(textAlign = TextAlign.Left, textIndent = TextIndent.None),
            input.placeholders, 1, false, TextOverflow.Visible, input.density, input.layoutDirection,
            input.fontFamilyResolver, Constraints())
        return cached(MeasureKey(single, mode)) { measure(text, single) }
    }

    /** 自然行与拉伸行共用章内上限。命中时移到末尾，避免高频重复行按首次插入顺序被淘汰。 */
    private inline fun cached(key: MeasureKey, compute: () -> TextLayoutResult): TextLayoutResult {
        checkCancellation()
        val layout = layouts.remove(key)?.takeIf {
            it.layoutInput.fontFamilyResolver === key.input.fontFamilyResolver &&
                !it.multiParagraph.intrinsics.hasStaleResolvedFonts
        } ?: compute()
        if (layouts.size >= 32) layouts.remove(layouts.keys.first())
        layouts[key] = layout
        return layout
    }

    private fun measure(text: AnnotatedString, input: TextLayoutInput): TextLayoutResult {
        val layout = withTextStyleCache { measurer.measure(
            text = text, style = input.style.copy(textAlign = TextAlign.Left, textIndent = TextIndent.None),
            placeholders = input.placeholders, overflow = TextOverflow.Visible, softWrap = false,
            maxLines = 1, layoutDirection = input.layoutDirection, density = input.density,
            fontFamilyResolver = input.fontFamilyResolver, skipCache = true,
        ) }
        checkCancellation()
        return layout
    }

    private class GapStyle(val start: Int, val end: Int, val spacing: Float, val features: String)

    // 间隙由字素边界升序生成；过滤锁定间隙不会改变顺序。只在越过作者跨度边界时重算有效样式。
    private fun AnnotatedString.gapStyles(gaps: List<Int>, base: SpanStyle): List<GapStyle> {
        var nextBoundary = 0
        var spacing = 0f
        var features = CjkGapFontFeatureSettings
        return gaps.map { offset ->
            checkCancellation()
            if (offset >= nextBoundary) {
                var style = base
                nextBoundary = length
                for (range in spanStyles) {
                    if (range.start > offset) {
                        nextBoundary = minOf(nextBoundary, range.start)
                    } else if (range.end > offset) {
                        style = style.merge(range.item)
                        nextBoundary = minOf(nextBoundary, range.end)
                    }
                }
                val fontSize = if (style.fontSize.isEm) style.fontSize.value * base.fontSize.value else style.fontSize.value
                spacing = when {
                    style.letterSpacing.isSp -> style.letterSpacing.value
                    style.letterSpacing.isEm -> style.letterSpacing.value * fontSize
                    else -> 0f
                }
                val authored = style.fontFeatureSettings
                features = if (authored.isNullOrEmpty()) CjkGapFontFeatureSettings else "$CjkGapFontFeatureSettings, $authored"
            }
            val end = offset + if (text.justifyCodePointAt(offset) > 0xffff) 2 else 1
            GapStyle(offset, end, spacing, features)
        }
    }

    private fun AnnotatedString.withGapSpacing(
        spacing: Float, styles: List<GapStyle>, original: List<TextAnnotationRange>,
    ): AnnotatedString {
        val annotations = ArrayList<TextAnnotationRange>(original.size + styles.size)
        for (range in original) annotations += range
        var previous: SpanStyle? = null
        for (gap in styles) {
            checkCancellation()
            val value = (gap.spacing + spacing).sp
            val style = previous?.takeIf { it.letterSpacing == value && it.fontFeatureSettings == gap.features }
                ?: SpanStyle(letterSpacing = value, fontFeatureSettings = gap.features)
            annotations += AnnotatedString.Range(style, gap.start, gap.end)
            previous = style
        }
        return AnnotatedString(text, annotations)
    }
}

private fun Int.isProseHan(): Boolean = this in 0x3400..0x4dbf || this in 0x4e00..0x9fff ||
    this in 0xf900..0xfaff || this in 0x20000..0x2fa1f

private fun TextLayoutInput.copyForJustification(text: AnnotatedString, placeholders: List<AnnotatedString.Range<androidx.compose.ui.text.Placeholder>>) =
    TextLayoutInput(text, style, placeholders, maxLines, softWrap, overflow, density, layoutDirection, fontFamilyResolver, constraints)

// 冻结对齐与行绘制消费原显示串；SHY 与测量副本 ZWSP 的 gap 合同不同。
private fun ReaderLine.justificationInput(input: TextLayoutInput): TextLayoutInput {
    if (layoutStart == 0 && layoutEnd == input.text.length &&
        (originalDisplayText == null || originalDisplayText == input.text)
    ) return input
    val text = originalDisplayText ?: input.text.subSequence(layoutStart, layoutEnd)
    val placeholders = input.placeholders.filter { it.start >= layoutStart && it.end <= layoutEnd }
        .map { AnnotatedString.Range(it.item, it.start - layoutStart, it.end - layoutStart) }
    return input.copyForJustification(text, placeholders)
}

// 上游单行已用同一自然测量输入塑形时，保留现有字形和占位几何。
private fun TextLayoutInput.isNaturalJustificationInput(): Boolean =
    !softWrap && maxLines == 1 && overflow == TextOverflow.Visible && constraints == Constraints() &&
        style.textAlign == TextAlign.Left && style.textIndent == TextIndent.None

private fun TextLayoutResult.justifyBounds(checkCancellation: () -> Unit) =
    lineRect(0, 0f, checkCancellation, trimWhitespace = false, usePlaceholders = true)

internal fun ReaderLine.withLayout(
    layout: TextLayoutResult, origin: Offset, bounds: Rect, checkCancellation: () -> Unit,
): ReaderLine {
    val start = layoutStart
    return copy(
        rect = rect.copy(left = bounds.left + origin.x,
            right = bounds.right + origin.x + (hyphenTail?.advance ?: 0f)),
        layoutStart = 0, layoutEnd = layoutEnd - start, textLayout = layout, layoutOrigin = origin,
        sourceRuns = sourceRuns.map { run ->
            checkCancellation()
            run.copy(layoutStart = run.layoutStart - start, layoutEnd = run.layoutEnd - start,
                aliases = run.aliases.map { checkCancellation(); it.copy(layoutOffset = it.layoutOffset - start) })
        },
        sourceMarkers = sourceMarkers.map { checkCancellation(); it.copy(layoutOffset = it.layoutOffset - start) },
        emphasisRuns = emphasisRuns.mapNotNull { range ->
            val from = maxOf(range.start, start) - start
            val until = minOf(range.end, layoutEnd) - start
            if (from < until) AnnotatedString.Range(range.item, from, until) else null
        },
    )
}
