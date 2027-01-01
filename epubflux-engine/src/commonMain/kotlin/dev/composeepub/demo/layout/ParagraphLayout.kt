package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.glyphColor
import dev.composeepub.demo.css.glyphFill
import dev.composeepub.demo.css.CSS_SPACE
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextDecorationLine
import dev.composeepub.demo.css.CssTextDecorationStyle
import dev.composeepub.demo.css.firstLine
import dev.composeepub.demo.css.ellipsis
import dev.composeepub.demo.css.overflow
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.CssTextAutospace
import dev.composeepub.demo.css.CssTextSpacingTrim
import dev.composeepub.demo.css.CssVerticalAlign
import dev.composeepub.demo.css.CssWhiteSpace
import dev.composeepub.demo.css.CssLinearGradient
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.CssFontKerning
import dev.composeepub.demo.css.CssFontVariantCaps
import dev.composeepub.demo.css.CssFontVariantLigatures
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.position.ChapterCfiIndex
import kotlin.math.ceil

internal val cssDensity = Density(1f, 1f)

internal class ParagraphLayout(
    private val measurer: TextMeasurer,
    cfi: ChapterCfiIndex,
    private val fontFamilyFor: (List<String>) -> FontFamily?,
    private val checkCancellation: () -> Unit = {},
    private val projectRuns: Boolean = false,
    private val layoutCache: ParagraphLayoutCache? = null,
    private val cacheFontKey: String = "",
    devicePixelRatio: Float = 1f,
    private val documentRoot: EpubElement? = null,
) {
    private val textCursor = cfi.TextCursor()
    private val fontResolver = fontFamilyFor as? FontRunResolver
    private val subsets = fontResolver as? FontSubsetResolver
    private val runFonts = fontResolver?.takeIf { projectRuns && it.supportsFontRuns }

    private val fontFamilies = mutableMapOf<Pair<List<String>, Float>, FontFamily>()
    private val emphasisMarks = mutableMapOf<EmphasisMarkKey, ReaderEmphasisMark>()
    private val metricSamples = mutableMapOf<MetricFontKey, String>()
    private val metricsCache = ChapterTextMetrics(devicePixelRatio, projectRuns)
    private val punctuationWidths = linkedMapOf<Pair<String, TextStyle>, Float>()
    private var lineMeasurer: TextMeasurer? = null
    private val justification = CjkJustification(measurer, checkCancellation)

    fun backgroundFont(css: CssStyle) = SpanStyle(
        fontSize = usedFontSize(css).sp, fontFamily = family(css), fontWeight = css.displayWeight(family(css)),
        fontStyle = if (css.italic) FontStyle.Italic else FontStyle.Normal,
    )

    fun decorations(css: CssStyle, parent: InlineDecoration? = null, offset: Float = 0f): InlineDecoration? {
        // 同一元素从行内遍历提升为块时已经登记过，不再叠画一次。
        if (parent?.style === css) return parent
        val outer = parent.takeUnless { css.display == CssDisplay.InlineBlock || css.outOfFlowPosition ||
            css.float != CssFloat.None }
        if (css.textDecorationLines.isEmpty()) return outer
        val needsMetrics = css.textDecorationStyle == CssTextDecorationStyle.Wavy ||
            css.textDecorationLines.any { it != CssTextDecorationLine.Underline }
        val metrics = if (needsMetrics && css.writingMode == CssWritingMode.HorizontalTb)
            backgroundFont(css).fontExtents() else null
        return InlineDecoration(css, outer, metrics, offset)
    }

    fun span(
        css: CssStyle, background: UInt?, blockBackground: UInt? = null, pageBackground: Boolean = false,
        decorations: InlineDecoration? = decorations(css),
    ): InlineStyle {
        val usedSize = usedFontSize(css)
        val paint = ReaderPaintStyle(
            if (css.visibility == dev.composeepub.demo.css.CssVisibility.Visible) css.glyphColor ?: 0xFF24211Eu else 0u,
            readerPaintBackground(blockBackground, background), css.hasExplicitTextColor,
        )
        // Flutter Spectacular 仅在水平、LTR 段落的正式测量路径启用自动字距；
        // 竖排与 RTL 保持原有字形和断行，避免把水平间距投影到独立列布局。
        val autospaceEnabled = css.textAutospace == CssTextAutospace.Normal &&
            css.writingMode == CssWritingMode.HorizontalTb && css.direction == CssDirection.Ltr
        val offset = css.verticalAlignShift(css.fontSize, css.lineHeight ?: css.fontSize)
        val span = css.toSpanStyle(background, family(css), usedSize, decorations?.lines ?: css.textDecorationLines)
        return InlineStyle(
            if (offset == 0f) span else span.withBaselineOffset(offset), css.lineHeight,
            css.allowsTextEdgeTrim(ignoreBackground = pageBackground) && (background?.shr(24) ?: 0u) == 0u &&
                css.verticalAlign == CssVerticalAlign.Baseline && css.verticalAlignOffset == null,
            paint = paint,
            textOrientation = css.textOrientation,
            textCombineUpright = css.textCombineUpright,
            emphasis = emphasis(css, paint, family(css), usedSize),
            wordSpacing = css.wordSpacing,
            autospace = autospaceEnabled,
            // 冻结自动字距按原始 CSS 字号取 0.125em，字形放大不改变这段留白。
            autospaceSpacing = if (autospaceEnabled) css.fontSize * .125f else 0f,
            hasAuthoredProseSpacing = css.hasAuthoredProseSpacing,
            computedFontSize = css.fontSize,
            spacingCss = css,
            decorations = decorations,
            baselineOffset = offset,
        )
    }

    /** Compose 的倍率相对字体 ascent，CSS 偏移则以像素计，不能用字号代替 ascent。 */
    private fun SpanStyle.withBaselineOffset(offset: Float): SpanStyle {
        val ascent = fontExtents().ascent
        return copy(baselineShift = if (ascent > 0f) BaselineShift(-offset / ascent) else null)
    }

    private fun SpanStyle.fontExtents(): NaturalFontExtents {
        val style = TextStyle(fontSize = fontSize, fontWeight = fontWeight, fontStyle = fontStyle,
            fontFamily = fontFamily, fontFeatureSettings = fontFeatureSettings)
        val text = AnnotatedString(metricSample(this))
        return metricsCache.natural(text, style, LayoutDirection.Ltr) {
            withTextStyleCache { measurer.measure(text, style, softWrap = false,
                layoutDirection = LayoutDirection.Ltr, density = cssDensity) }.naturalFontExtents()
        }
    }

    private data class MetricFontKey(val family: FontFamily, val weight: FontWeight, val style: FontStyle)

    /** 取首选 face 真正覆盖的字形作为字体度量探针，避免无 x 字体把行盒交给回退字体。 */
    internal fun metricSample(font: SpanStyle, actual: CharSequence? = null): String {
        val family = font.fontFamily ?: return "x"
        val weight = font.fontWeight ?: FontWeight.Normal
        val style = font.fontStyle ?: FontStyle.Normal
        val key = MetricFontKey(family, weight, style)
        metricSamples[key]?.let { return it }
        val faces = fontResolver?.facesFor(family, weight, style).orEmpty()
        for (face in faces) {
            val sample = metricSample(face, actual) ?: continue
            metricSamples[key] = sample
            return sample
        }
        return "x"
    }

    private fun metricSample(face: FontRunFace, actual: CharSequence?): String? {
        if (face.covers('x'.code)) return "x"
        for (char in metricProbeText) {
            if (face.covers(char.code)) return char.toString()
        }
        if (actual != null) {
            var offset = 0
            var inspected = 0
            while (offset < actual.length && inspected < 256) {
                val first = actual[offset]
                val paired = first.isHighSurrogate() && offset + 1 < actual.length && actual[offset + 1].isLowSurrogate()
                val code = if (paired) 0x10000 + ((first.code - 0xD800) shl 10) +
                    (actual[offset + 1].code - 0xDC00) else first.code
                offset += if (paired) 2 else 1
                if (!isMetricProbePoint(code)) continue
                inspected++
                if (face.covers(code)) return code.metricProbeText()
            }
        }
        return null
    }

    private fun isMetricProbePoint(code: Int): Boolean =
        code >= 0x21 && code != 0x7F && code != 0xFFFC &&
            code !in 0x80..0x9F && code !in 0x300..0x36F &&
            code !in 0x200B..0x200F && code !in 0x202A..0x202E && code !in 0x2060..0x206F &&
            code !in 0xFE00..0xFE0F && code != 0xFEFF

    private fun Int.metricProbeText(): String = if (this <= 0xFFFF) toChar().toString() else {
        val value = this - 0x10000
        charArrayOf((0xD800 + (value shr 10)).toChar(), (0xDC00 + (value and 0x3FF)).toChar()).concatToString()
    }

    private companion object {
        const val metricProbeText = "国中文字一…，。！？：；（）【】《》、0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
    }

    /** 将作者 ::first-letter 计算值投影到段首首个 grapheme；原文与 CFI 保持不变。 */
    fun withFirstLetter(paragraph: InlineParagraph, owner: StyledElement, box: FlowBox): InlineParagraph {
        val input = owner.style.firstLine?.let { paragraph.copy(firstLineStyle = it.style) } ?: paragraph
        val css = owner.firstLetterStyle ?: return input
        if (input.text.isEmpty()) return input
        val boundaries = justifyGraphemeBoundaries(input.text.text, checkCancellation)
        val start = boundaries.zipWithNext().firstOrNull { (from, until) ->
            input.text.text.substring(from, until).any { !it.isWhitespace() }
        }?.first ?: return input
        val end = boundaries.zipWithNext().firstOrNull { it.first == start }?.second
            ?: return input
        if (input.images.any { it.layoutOffset < end } || input.boxes.any { it.layoutOffset < end }) {
            return input
        }
        // 首字必须映射到原文；生成前缀没有 sourceRun，前导原文空白则仍允许跳过后命中。
        var mappedEnd = start
        for (run in input.sourceRuns.sortedBy { it.layoutStart }) {
            if (run.layoutEnd <= mappedEnd) continue
            if (run.layoutStart > mappedEnd) break
            mappedEnd = run.layoutEnd
            if (mappedEnd >= end) break
        }
        if (mappedEnd < end) return input
        val base = input.styles.lastOrNull { it.start <= start && start < it.end } ?: return input
        // 冻结实现先放作者 run，再追加首字 run；仅保留基字符已有的作者前缀，组合标记仍由首字覆盖。
        val pseudoStart = if (base.item.isAuthoredRun) minOf(end, base.end) else start
        if (pseudoStart >= end) return input
        val pseudoBase = input.styles.lastOrNull { it.start <= pseudoStart && pseudoStart < it.end }?.item ?: base.item
        val overlay = span(css, null, box.paintBackground)
        val merged = overlay.copy(
            paint = overlay.paint ?: pseudoBase.paint,
            autospace = pseudoBase.autospace,
            autospaceSpacing = pseudoBase.autospaceSpacing,
        )
        val ranges = buildList {
            for (range in input.styles) {
                if (range.end <= pseudoStart || range.start >= end) {
                    add(range)
                    continue
                }
                if (range.start < pseudoStart) add(AnnotatedString.Range(range.item, range.start, pseudoStart))
                if (range.end > end) add(AnnotatedString.Range(range.item, end, range.end))
            }
        }.toMutableList()
        ranges += AnnotatedString.Range(merged, pseudoStart, end)
        val builder = AnnotatedString.Builder(input.text)
        builder.addStyle(merged.span, pseudoStart, end)
        merged.paint?.let { builder.addReaderPaint(it, pseudoStart, end) }
        builder.addTextShadowLayers(merged.spacingCss, pseudoStart, end)
        return input.copy(text = builder.toAnnotatedString(), styles = ranges.sortedBy { it.start })
    }

    private fun emphasis(css: CssStyle, paint: ReaderPaintStyle, family: FontFamily, usedSize: Float): ReaderTextEmphasis? {
        val source = css.readerTextEmphasis() ?: return null
        val glyph = source.glyphText() ?: return null
        val markPaint = if (source.color != null) ReaderPaintStyle(source.color, paint.background, true) else paint
        val features = css.fontFeatureSettings()
        val key = EmphasisMarkKey(usedSize, css.fontWeight, css.italic, css.fontFamilies, css.fontStretch,
            css.lineHeight, features, glyph, markPaint)
        val mark = emphasisMarks.getOrPut(key) {
            val baseStyle = TextStyle(
                fontSize = usedSize.sp,
                fontWeight = css.displayWeight(family),
                fontStyle = if (css.italic) FontStyle.Italic else FontStyle.Normal,
                fontFamily = family,
                fontFeatureSettings = features,
                color = Color(markPaint.color.toInt()),
            )
            val probeText = AnnotatedString(metricSample(SpanStyle(
                fontFamily = family, fontWeight = css.displayWeight(family),
                fontStyle = if (css.italic) FontStyle.Italic else FontStyle.Normal,
            )))
            val probe = withTextStyleCache { measurer.measure(
                text = probeText,
                style = baseStyle.copy(
                    lineHeight = css.lineHeight?.sp ?: TextUnit.Unspecified,
                    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
                ),
                overflow = TextOverflow.Visible,
                softWrap = false, layoutDirection = LayoutDirection.Ltr, density = cssDensity,
            ) }
            val baseBaseline = probe.getLineBaseline(0)
            val natural = withTextStyleCache { measurer.measure(
                text = probeText, style = baseStyle, overflow = TextOverflow.Visible,
                softWrap = false, layoutDirection = LayoutDirection.Ltr, density = cssDensity,
            ) }
            val extents = natural.naturalFontExtents()
            val half = usedSize / 2f
            val builder = AnnotatedString.Builder(glyph)
            builder.addReaderPaint(markPaint, 0, glyph.length)
            val layout = withTextStyleCache { measurer.measure(
                text = builder.toAnnotatedString(),
                style = baseStyle.copy(
                    fontSize = half.sp, lineHeight = half.sp,
                    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
                    fontFeatureSettings = css.fontFeatureSettings(forEmphasis = true),
                ),
                overflow = TextOverflow.Visible, softWrap = false,
                layoutDirection = LayoutDirection.Ltr, density = cssDensity,
            ) }
            ReaderEmphasisMark(layout, extents.ascent, extents.descent, usedSize, baseBaseline)
        }
        return source.copy(mark = mark)
    }

    private data class EmphasisMarkKey(
        val fontSize: Float,
        val fontWeight: Int,
        val italic: Boolean,
        val families: List<String>,
        val stretch: Float,
        val lineHeight: Float?,
        val features: String,
        val glyph: String,
        val paint: ReaderPaintStyle,
    )

    private fun family(css: CssStyle): FontFamily = fontFamilies.getOrPut(css.fontFamilies to css.fontStretch) {
        val resolved = if (fontResolver != null) fontResolver.resolve(css.fontFamilies, css.fontStretch)
            else fontFamilyFor(css.fontFamilies)
        resolved ?: css.fontFamilies.composeFamily()
    }

    private fun usedFontSize(css: CssStyle): Float {
        if (css.fontSizeAdjust == null) return css.fontSize
        return css.usedFontSize(fontResolver?.xHeightRatio(css.fontFamilies, FontWeight(css.fontWeight),
            if (css.italic) FontStyle.Italic else FontStyle.Normal))
    }

    private fun projectedText(
        text: AnnotatedString, css: CssStyle, styles: List<AnnotatedString.Range<InlineStyle>> = emptyList(),
    ): AnnotatedString {
        val projected = projectFonts(text, css, styles)
        if (!projectRuns || css.float == CssFloat.None || css.writingMode != CssWritingMode.HorizontalTb) return projected
        val style = css.toTextStyle(1f, family(css), usedFontSize(css)).copy(textIndent = TextIndent.None)
        return projected.withFloatEmojiSpacing(style, measurer, checkCancellation)
    }

    /** 按每个行内 owner 的完整族表选覆盖，只在最终文本上投影单族。 */
    private fun projectFonts(
        text: AnnotatedString, css: CssStyle, styles: List<AnnotatedString.Range<InlineStyle>>,
    ): AnnotatedString {
        if (runFonts == null && subsets == null) return text
        val builder = AnnotatedString.Builder(text)
        val cuts = (listOf(0, text.length) + text.spanStyles.flatMap { listOf(it.start, it.end) }).distinct().sorted()
        for ((start, end) in cuts.zipWithNext()) {
            checkCancellation()
            val split = subsets?.let { resolver ->
                resolver.faces(styles.lastOrNull { start in it.start until it.end }?.item?.spacingCss ?: css)
            }
            val faces = split ?: runFonts?.let { resolver ->
                val owner = text.spanStyles.lastOrNull { it.start <= start && it.end >= end }?.item
                resolver.facesFor(owner?.fontFamily ?: family(css), owner?.fontWeight ?: FontWeight(css.fontWeight),
                    owner?.fontStyle ?: if (css.italic) FontStyle.Italic else FontStyle.Normal)
            }
            if (!faces.isNullOrEmpty()) builder.projectFontRange(
                text.text.substring(start, end), start, faces, runFonts, checkCancellation,
            )
        }
        return builder.toAnnotatedString()
    }

    private fun punctuationPlan(
        paragraph: InlineParagraph, css: CssStyle, text: AnnotatedString,
    ): PunctuationSpacing? {
        if (css.writingMode != CssWritingMode.HorizontalTb || css.direction != CssDirection.Ltr ||
            css.whiteSpace != CssWhiteSpace.Normal && css.whiteSpace != CssWhiteSpace.NoWrap) return null
        val barriers = buildSet {
            paragraph.rubies.forEach { ruby -> addAll(ruby.start..ruby.end) }
            paragraph.images.forEach { image -> add(image.layoutOffset); add(image.layoutOffset + 1) }
            paragraph.boxes.forEach { box -> add(box.layoutOffset); add(box.layoutOffset + 1) }
        }
        val base = css.toSpanStyle(null, family(css), usedFontSize(css))
        fun owner(offset: Int): CssStyle = paragraph.styles.lastOrNull { offset in it.start until it.end }
            ?.item?.spacingCss ?: css
        fun spanAt(offset: Int): SpanStyle {
            val resolved = text.spanStyles.asSequence().filter { offset in it.start until it.end }
                .fold(base) { current, range -> current.merge(range.item) }
            return if (resolved.fontSize.isEm) resolved.copy(fontSize = (resolved.fontSize.value * usedFontSize(css)).sp)
                else resolved
        }
        return PunctuationSpacing(
            text = text.text,
            styleAt = { offset ->
                val current = spanAt(offset)
                val run = owner(offset)
                SpacingStyle(run, current, run.verticalAlignShift(run.fontSize, run.lineHeight ?: run.fontSize))
            },
            barriers = barriers,
            metricsOf = { char, spacingStyle ->
                val currentCss = spacingStyle.css
                val currentSpan = spacingStyle.text
                val face = subsets?.punctuation(currentSpan.fontFamily) ?: fontResolver?.primaryFace(
                    currentCss.fontFamilies,
                    currentSpan.fontWeight ?: FontWeight(currentCss.fontWeight),
                    currentSpan.fontStyle ?: if (currentCss.italic) FontStyle.Italic else FontStyle.Normal,
                )
                PunctuationFontMetrics.measure(char, spacingStyle, advanceOf = { candidate ->
                    checkCancellation()
                    val size = when {
                        candidate.fontSize.isSp -> candidate.fontSize.value
                        candidate.fontSize.isEm -> candidate.fontSize.value * usedFontSize(css)
                        else -> usedFontSize(currentCss)
                    }
                    // 冻结 probe 仅保留实际字体/特性和 used 字号；作者字距、基线、行高与缩进不参与 advance。
                    val probeStyle = TextStyle(
                        fontSize = size.sp,
                        fontWeight = candidate.fontWeight ?: FontWeight(currentCss.fontWeight),
                        fontStyle = candidate.fontStyle ?: if (currentCss.italic) FontStyle.Italic else FontStyle.Normal,
                        fontFamily = candidate.fontFamily ?: family(currentCss),
                        fontFeatureSettings = candidate.fontFeatureSettings ?: currentCss.fontFeatureSettings(),
                        letterSpacing = TextUnit.Unspecified,
                        lineHeight = TextUnit.Unspecified,
                        textIndent = TextIndent.None,
                        textAlign = TextAlign.Left,
                        textDirection = TextDirection.Ltr,
                        textMotion = TextMotion.Animated,
                    )
                    punctuationWidth(char, probeStyle)
                }, face = face)
            },
            clusterEndsProvider = { value -> fontResolver?.clusterEnds(value) ?: graphemeClusterEnds(value, checkCancellation) },
            mayTrimIsolated = css.canTrimIsolatedPunctuation() || paragraph.styles.any {
                it.item.spacingCss?.canTrimIsolatedPunctuation() == true
            },
        )
    }

    private fun CssStyle.canTrimIsolatedPunctuation(): Boolean =
        textSpacingTrim != CssTextSpacingTrim.Normal && textSpacingTrim != CssTextSpacingTrim.TrimAdjacent

    // 每次章节排版独占解析器与密度。完整样式键区分常规字形、halt 和字体分片。
    private fun punctuationWidth(char: String, style: TextStyle): Float {
        val key = char to style
        punctuationWidths[key]?.let { return it }
        val layout = withTextStyleCache { measurer.measure(
            AnnotatedString(char), style = style, overflow = TextOverflow.Visible, softWrap = false, maxLines = 1,
            layoutDirection = LayoutDirection.Ltr, density = cssDensity, skipCache = true,
        ) }
        checkCancellation()
        val width = layout.lineRect(0, 0f, checkCancellation, trimWhitespace = false, usePlaceholders = false).width
        if (punctuationWidths.size == 128) punctuationWidths.remove(punctuationWidths.keys.first())
        punctuationWidths[key] = width
        return width
    }

    private fun autospaceOffsets(paragraph: InlineParagraph): Map<Int, Float> = buildMap {
        for (range in paragraph.styles) {
            if (!range.item.autospace || range.item.autospaceSpacing <= 0f) continue
            for (offset in range.start until minOf(range.end, paragraph.text.length)) {
                checkCancellation()
                val actual = paragraph.text.spanStyles.asSequence()
                    .filter { offset in it.start until it.end }
                    .fold(range.item.span) { current, span -> current.merge(span.item) }
                val base = range.item.span.letterSpacing.takeIf { it.isSp }?.value ?: 0f
                val applied = actual.letterSpacing.takeIf { it.isSp }?.value ?: base
                if (kotlin.math.abs(applied - base - range.item.autospaceSpacing) < .02f) {
                    put(offset, range.item.autospaceSpacing)
                }
            }
        }
    }

    fun measure(
        paragraph: InlineParagraph, css: CssStyle, box: FlowBox, nativeWidth: Int? = null,
    ): List<MeasuredLine> {
        val pseudo = paragraph.firstLineStyle
        if (pseudo == null || css.writingMode != CssWritingMode.HorizontalTb) {
            return measureParagraph(measurementText(paragraph, css), css, box, nativeWidth)
        }
        val head = projectFirstLine(paragraph, box)
        val lineStyle = pseudo.copy(backgroundPosition = css.backgroundPosition)
        val styled = measureParagraph(measurementText(head, lineStyle), lineStyle, box, nativeWidth)
        val first = styled.firstOrNull() ?: return styled
        val end = first.flowEnd
        if (end !in 1 until paragraph.text.length) return styled
        // 断点按首行真实塑形确定；续行从同一原文边界恢复正文、清除缩进，保留绕排的整段坐标。
        val rest = measureFrom(paragraph, css, box, end)
        return listOf(first) + rest.map { it.copy(flowStart = it.flowStart + end, flowEnd = it.flowEnd + end) }
    }

    private fun projectFirstLine(paragraph: InlineParagraph, box: FlowBox): InlineParagraph {
        // Compose 的 em 按已叠加的父跨度计算。每个字符仅写一次最终字号，避免乘上正文与首行的两次比例。
        val builder = AnnotatedString.Builder(paragraph.text.text)
        val spaces = autospaceOffsets(paragraph)
        val styles = paragraph.styles.map { range ->
            checkCancellation()
            val original = range.item
            val line = original.spacingCss?.firstLine?.style
            val overlay = if (line == null || original.isImage || range.start == range.end) original else
                span(line, line.backgroundColor, box.paintBackground).copy(
                    isAuthoredRun = original.isAuthoredRun, backgroundBoxStyle = original.backgroundBoxStyle,
                ).withWordSpacing(paragraph.text[range.start])
            builder.addStyle(overlay.span, range.start, range.end)
            if (spaces.isNotEmpty() && overlay.autospace) {
                for (index in range.start until range.end) if (index in spaces) {
                    val spacing = (overlay.spacingCss?.letterSpacing ?: 0f) + overlay.autospaceSpacing
                    builder.addStyle(SpanStyle(letterSpacing = spacing.sp), index, index + 1)
                }
            }
            overlay.paint?.let { builder.addReaderPaint(it, range.start, range.end) }
            builder.addTextShadowLayers(overlay.spacingCss, range.start, range.end)
            AnnotatedString.Range(overlay, range.start, range.end)
        }
        return paragraph.copy(text = builder.toAnnotatedString(), styles = styles, firstLineStyle = null)
    }

    /** 盒宽保留 CSS 小数；原生整数约束向上容纳已测得的完整 advance，避免再次拆词。 */
    fun measureInlineBox(paragraph: InlineParagraph, css: CssStyle, box: FlowBox): List<MeasuredLine> =
        measureParagraph(measurementText(paragraph, css), css, box,
            ceil(box.width).toInt().coerceAtLeast(1), fillProse = false)

    private fun measurementText(paragraph: InlineParagraph, css: CssStyle): InlineParagraph =
        paragraph.displayTransformed(css.textTransform, checkCancellation)
            .expandedTabs(css.tabSize, { measureAdvance(it, css) }, checkCancellation)

    private fun softBreakPlan(paragraph: InlineParagraph, css: CssStyle, width: Float): SoftHyphenPlan {
        // 双向嵌入交给原生整段塑形，不能按单行副本重排并遗漏前一行的控制符。
        if (paragraph.hasBidiControls) return SoftHyphenPlan(paragraph.text.text)
        val pureAutomatic = css.hyphens == dev.composeepub.demo.css.CssHyphens.Auto &&
            !paragraph.hasAuthoredInlineRuns && paragraph.images.isEmpty() && paragraph.boxes.isEmpty() &&
            css.writingMode == CssWritingMode.HorizontalTb && css.whiteSpace != CssWhiteSpace.Pre &&
            css.whiteSpace != CssWhiteSpace.NoWrap && css.wordBreak == dev.composeepub.demo.css.CssWordBreak.Normal &&
            css.overflowWrap == dev.composeepub.demo.css.CssOverflowWrap.Normal &&
            css.lineBreak != dev.composeepub.demo.css.CssLineBreak.Anywhere && '\u00AD' !in paragraph.text.text
        val plan = if (pureAutomatic) {
            val indent = css.textIndentLength.resolve(width).coerceIn(-width, maxOf(0f, width - 1f))
            pureAutomaticHyphenPlan(
                paragraph.text.text, width, width - indent, measureAdvance("\u2010", css),
                { measureAdvance(it, css) }, checkCancellation,
            )
        } else paragraph.softBreakPlan(css, width, { measureAdvance(it, css) }, checkCancellation)
        return plan.withCjkHyphenBreaks(paragraph, css, documentRoot, checkCancellation)
    }

    private fun measureAdvance(text: String, css: CssStyle): Float {
        checkCancellation()
        val style = css.toTextStyle(1f, family(css), usedFontSize(css)).copy(textIndent = TextIndent.None)
        val result = withTextStyleCache { measurer.measure(AnnotatedString(text),
            style = style,
            overflow = TextOverflow.Visible, softWrap = false, density = cssDensity,
            layoutDirection = if (css.direction == CssDirection.Rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            skipCache = true) }
        checkCancellation()
        // 仅测 tab 的当前硬行前缀（LF 已清零）或冻结拉丁 token；CR 按原字形保留。
        // intrinsic 会向上取整，行沿会漏尾空格；完整字符框同时保留空白与双向视觉边缘。
        var maximum = 0f
        for (line in 0 until result.lineCount) {
            var left = Float.POSITIVE_INFINITY
            var right = Float.NEGATIVE_INFINITY
            for (offset in result.getLineStart(line) until result.getLineEnd(line, visibleEnd = false)) {
                checkCancellation()
                val bounds = result.getBoundingBox(offset)
                if (bounds.width <= 0f) continue
                left = minOf(left, bounds.left)
                right = maxOf(right, bounds.right)
            }
            if (left != Float.POSITIVE_INFINITY) maximum = maxOf(maximum, right - left)
        }
        return maximum
    }

    private fun measureParagraph(
        originalInput: InlineParagraph, css: CssStyle, box: FlowBox, nativeWidth: Int?, firstLine: Boolean = true,
        fillProse: Boolean = true,
    ): List<MeasuredLine> {
        val input = originalInput.withBidiControls(checkCancellation)
        val plan = softBreakPlan(input, css, box.width)
        val paragraph = input.mappedDisplay(plan.text, plan.map)
        val (measured, metrics) = measuredLines(input, css, box, nativeWidth, plan, firstLine)
        val original = if (projectRuns && css.float != CssFloat.None) measured.map { item ->
            // 刚好占满列宽时，原生首簇负字距会向左溢出半个字距。同步移动绘制、选区和命中。
            val shift = item.indent - item.line.rect.left
            if (shift > 0f && item.line.startsWithFloatEmoji()) item.shiftX(shift) else item
        } else alignBlockLines(measured, css, box)
        checkCancellation()
        val restored = if (css.writingMode == CssWritingMode.HorizontalTb) original.map { restoreDisplay(it, input, css) } else original
        if (css.ellipsis && css.overflow.clipsX && css.writingMode == CssWritingMode.HorizontalTb && restored.size == 1 &&
            restored.single().line.rect.width > box.width && '\n' !in input.text.text
        ) return listOf(ellipsize(input, css, box, restored.single()).second)
        val alignedParagraph = if (restored.any { it.line.originalDisplayText != null }) input else paragraph
        val justified = if (input.hasBidiControls) restored else justification.apply(restored, css, box.width, alignedParagraph)
        val filled = if (fillProse && !input.hasBidiControls) justification.fillProseLines(justified, css, box.width, alignedParagraph)
            else justified
        val aligned = if (css.direction == CssDirection.Rtl && css.writingMode == CssWritingMode.HorizontalTb &&
            css.whiteSpace == CssWhiteSpace.Normal
        ) filled.map(::alignRtlWrap) else filled
        checkCancellation()
        val painted = positionLineGradients(isolateParagraphLines(aligned, alignedParagraph), alignedParagraph, css, box.width)
        return HorizontalRubyLayout(measurer, metrics, checkCancellation)
            .apply(paragraph, original, painted, css.writingMode, plan.map)
    }

    /** 两端对齐和标点挤压会生成独立单行。段落与行内渐变都使用最终断行、字距和原点。 */
    private fun positionLineGradients(
        lines: List<MeasuredLine>, paragraph: InlineParagraph, css: CssStyle, width: Float,
    ): List<MeasuredLine> {
        val blockGradient = css.glyphFill?.gradient
        if (!paragraph.hasInlineGradient && blockGradient == null) return lines
        val gradients = if (paragraph.hasInlineGradient) paragraph.inlineGradients(lines, checkCancellation) else emptyMap()
        val height = if (blockGradient != null) lines.fold(0f) { sum, line -> sum + line.box.height } else 0f
        val horizontal = blockGradient is CssLinearGradient && !blockGradient.toCorner &&
            (blockGradient.angleDegrees == 90f || blockGradient.angleDegrees == 270f)
        val alignBlock = projectRuns && blockGradient != null && !horizontal
        var top = 0f
        var shared: TextLayoutResult? = null
        return lines.map { measured ->
            val line = measured.line
            val layout = measured.isolatedPaint ?: line.textLayout
            val input = layout.layoutInput
            val baseline = top + measured.box.ascent
            top += measured.box.height
            val colored = if (input.constraints.minWidth > 0) {
                shared ?: run {
                    val y = if (alignBlock) baseline - line.baseline + line.layoutOrigin.y + measured.gradientShift() else 0f
                    if (gradients.isEmpty() && y == 0f) return@map measured
                    val bounds = if (y == 0f) null else Rect(0f, -y, width, height - y)
                    measurer.restyle(input, layout.positionGradients(gradients, 0, bounds)).also { shared = it }
                }
            } else {
                if (input.text.spanStyles.none { it.item.brush is ReaderTextGradient }) return@map measured
                checkCancellation()
                val x = if (measured.isolatedPaint == null) line.layoutOrigin.x else line.rect.left
                val y = baseline - layout.firstBaseline + if (alignBlock) measured.gradientShift() else 0f
                val area = Rect(-x, -y, width - x, height - y)
                measurer.restyle(input, layout.positionGradients(gradients, measured.gradientStart, area))
            }
            if (measured.isolatedPaint == null) measured.copy(line = line.copy(textLayout = colored))
            else measured.copy(isolatedPaint = colored)
        }
    }

    /** 块级渐变固定在段落边缘，抵消原生文字原点之外的设备像素基线校正。 */
    private fun MeasuredLine.gradientShift(): Float {
        val density = metricsCache.devicePixelRatio
        return (box.paintBaseline?.shiftPx(density, null) ?: 0f) / density
    }

    private fun ellipsize(
        input: InlineParagraph, css: CssStyle, box: FlowBox, original: MeasuredLine,
        vertical: VerticalParagraphLayout? = null,
    ): Pair<InlineParagraph, MeasuredLine> {
        val boundaries = justifyGraphemeBoundaries(input.text.text, checkCancellation)
        val single = css.copy(whiteSpace = CssWhiteSpace.NoWrap)
        var low = 0
        var high = boundaries.lastIndex
        var best = ellipsisCandidate(input, 0, single, box)
        while (low + 1 < high) {
            checkCancellation()
            val mid = (low + high) ushr 1
            val probe = ellipsisCandidate(input, boundaries[mid], single, box)
            val extent = vertical?.apply(probe.first, single, listOf(probe.second))?.single()?.line?.rect?.height
                ?: probe.second.line.rect.width
            if (extent <= box.width) {
                low = mid
                best = probe
            } else high = mid
        }
        // 页面导航与搜索继续持有整行原文，字形命中只消费显示前缀的来源。
        val visible = best.second
        return best.first to visible.copy(sourceText = original.sourceText, flowEnd = original.flowEnd, line = visible.line.copy(
            firstCfi = original.line.firstCfi, endCfi = original.line.endCfi,
            firstOffset = original.line.firstOffset, endOffset = original.line.endOffset,
        ))
    }

    private fun ellipsisCandidate(
        input: InlineParagraph, end: Int, css: CssStyle, box: FlowBox,
    ): Pair<InlineParagraph, MeasuredLine> {
        val prefix = input.slice(0, end)
        val mark = span(css, null, box.paintBackground)
        val text = AnnotatedString.Builder(prefix.text).apply {
            append('…')
            addStyle(mark.span, end, end + 1)
            mark.paint?.let { addReaderPaint(it, end, end + 1) }
            addTextShadowLayers(mark.spacingCss, end, end + 1)
        }.toAnnotatedString()
        // 省略号是显示字符，不新增来源；原始 UTF-16 位置已保存在切片各 run 的映射里。
        val shortened = prefix.copy(text = text, layoutMap = null,
            styles = prefix.styles + AnnotatedString.Range(mark, end, end + 1))
        val (lines, metrics) = measuredLines(shortened, css, box, null, SoftHyphenPlan(text.text))
        if (css.writingMode != CssWritingMode.HorizontalTb) {
            return shortened.copy(text = projectedText(text, css, shortened.styles)) to lines.single()
        }
        val painted = positionLineGradients(alignBlockLines(lines, css, box), shortened, css, box.width)
        return shortened to HorizontalRubyLayout(measurer, metrics, checkCancellation)
            .apply(shortened, lines, painted, css.writingMode, null).single()
    }

    /**
     * 整段塑形时 RTL 软换行的尾空格悬在行框左侧。只把行框左沿扩到该空格，
     * 不移动字形原点，避免正文越过右边界被裁掉；绘制、命中和选区继续共用同一行框。
     */
    private fun alignRtlWrap(measured: MeasuredLine): MeasuredLine {
        checkCancellation()
        val line = measured.line
        val end = line.layoutEnd
        if (measured.isParagraphLast || line.hardBreak || end <= line.layoutStart ||
            line.textLayout.layoutInput.text[end - 1] != ' '
        ) return measured
        val space = line.textLayout.getBoundingBox(end - 1).translate(line.layoutOrigin)
        if (space.left >= line.rect.left || space.width <= 0f) return measured
        // 悬出内容盒左侧的部分由视口裁切，行框不越出段内左沿。
        val left = maxOf(0f, space.left)
        if (left >= line.rect.left) return measured
        return measured.copy(line = line.copy(rect = line.rect.copy(left = left)))
    }

    private fun alignBlockLines(lines: List<MeasuredLine>, css: CssStyle, box: FlowBox): List<MeasuredLine> {
        val right = css.direction == CssDirection.Ltr && (css.textAlign == CssTextAlign.Right || css.textAlign == CssTextAlign.End) &&
            css.textIndentLength.resolve(box.width) != 0f
        if ((!right && css.textAlign != CssTextAlign.Center) || css.writingMode != CssWritingMode.HorizontalTb ||
            css.display != CssDisplay.Block || css.float != CssFloat.None || css.initialLetterLines != null
        ) return lines
        // 表格和多栏以 Float.MAX_VALUE 试排，其图片放置路径不同，本次保留原行为。
        if (box.height == Float.MAX_VALUE) return lines
        val width = box.width
        val wrapping = css.whiteSpace != CssWhiteSpace.Pre && css.whiteSpace != CssWhiteSpace.NoWrap
        return lines.mapIndexed { index, measured ->
            checkCancellation()
            if (right && index != 0) return@mapIndexed measured
            val line = measured.line
            // 纯占位行已经按实际下沿分行。原生行首可能全部为零，重查会把各行的占位都分给末行。
            val rect = if (measured.placeholderBounds) line.rect else line.textLayout.lineRect(
                if (line.textLayout.lineCount == 1) 0 else index, line.layoutOrigin.x, checkCancellation,
                trimWhitespace = css.whiteSpace == CssWhiteSpace.Normal, usePlaceholders = true,
            ).let { it.copy(right = it.right + (line.hyphenTail?.advance ?: 0f)) }
            val indent = if (index == 0 && wrapping) {
                css.textIndentLength.resolve(width).coerceIn(-width, maxOf(0f, width - 1f))
            } else 0f
            // 从左侧缩进只改变可用区的起点，右对齐的终点仍是内容盒右边缘。
            val dx = if (right) width - rect.right else indent + (width - indent) / 2f - rect.center.x
            // 行内图仍是原生局部坐标，PageComposer.placeLine 通过最终 origin.x 施加同一位移。
            measured.copy(line = line.copy(
                rect = rect.translate(dx, 0f), layoutOrigin = line.layoutOrigin + Offset(dx, 0f),
            ))
        }
    }

    /** 浮动绕排慢路径：从段内布局偏移 [start] 起重测剩余正文，续片取消首行缩进。 */
    fun measureFrom(paragraph: InlineParagraph, css: CssStyle, box: FlowBox, start: Int): List<MeasuredLine> {
        if (start <= 0) return measure(paragraph, css, box)
        if (start >= paragraph.text.text.length) return emptyList()
        // 必须先转换完整原段；中词续片不能重新成为 capitalize 的词首。
        val prepared = measurementText(paragraph, css)
        val sliced = prepared.slice(prepared.layoutMap?.displayAt(start) ?: start, prepared.text.length)
        val adjusted = css.copy(
            textIndent = 0f,
            textIndentLength = dev.composeepub.demo.css.CssLength(0f),
        )
        val displayStart = prepared.layoutMap?.displayAt(start) ?: start
        return measureParagraph(sliced, adjusted, box, null, firstLine = prepared.text.text.getOrNull(displayStart - 1) == '\n')
    }

    /**
     * 横向首 grapheme 下沉；首字内的 ruby／对象沿普通段落处理。
     * 前 [CssStyle.initialLetterLines] 行按首字宽度收窄，其余正文恢复全宽。
     */
    fun measureWithDropCap(input: InlineParagraph, css: CssStyle, box: FlowBox,
        firstLetterStyle: CssStyle? = null): DropCapLayout? {
        val lines = css.initialLetterLines
        val floating = firstLetterStyle?.takeIf { lines == null && it.float == CssFloat.Left }
        if (input.bidiRuns.isNotEmpty()) return null
        val paragraph = measurementText(input, css)
        if (floating == null && (lines == null || lines <= 0)) return null
        if (css.writingMode != CssWritingMode.HorizontalTb || paragraph.text.isEmpty()) return null
        val boundaries = justifyGraphemeBoundaries(paragraph.text.text, checkCancellation)
        val firstRange = boundaries.zipWithNext().firstOrNull { (start, end) ->
            paragraph.text.text.substring(start, end).any { !it.isWhitespace() }
        } ?: return null
        val capStart = firstRange.first
        val capEnd = firstRange.second
        if (capStart != 0 || paragraph.text.text.substring(capStart, capEnd).contains('\uFFFC') ||
            paragraph.text.text.substring(capStart, capEnd).contains('\n')) return null
        // 首字前或首字内部的对象会破坏首字切片；首字之后的对象随正文切片保留。
        if (paragraph.images.any { it.layoutOffset < capEnd } || paragraph.boxes.any { it.layoutOffset < capEnd }) return null
        if (paragraph.rubies.any { it.start == 0 && it.end > 0 }) return null
        if (paragraph.sourceMarkers.any { it.layoutOffset < capEnd && it.kind == ReaderSourceMarkerKind.Image }) return null
        if (paragraph.text.length <= capEnd) return null
        // 冻结下沉路径仅采用段落与首字伪元素的合成样式，不继承被抽出的作者行内 run。
        val letterCss = firstLetterStyle ?: css
        val style = span(letterCss, null, box.paintBackground)
        val color = style.span.color
        if (color != Color.Unspecified && color.alpha == 0f) return null
        val capRuns = paragraph.sourceRuns.mapNotNull { it.intersectLayout(capStart, capEnd, capStart) }
        if (capRuns.sumOf { it.layoutEnd - it.layoutStart } != capEnd - capStart) return null
        val capText = paragraph.text.text.substring(capStart, capEnd)
        val body = paragraph.slice(capEnd, paragraph.text.length)
        if (body.text.isEmpty()) return null

        val capHeight = if (floating != null) {
            floating.lineHeight ?: usedFontSize(floating)
        } else {
            val first = measuredLines(body, css, box).first.firstOrNull() ?: return null
            first.box.height.coerceAtLeast(1f) * checkNotNull(lines)
        }
        val computedSize = letterCss.fontSize
        val usedSize = usedFontSize(letterCss)
        // 只有首字伪元素的显式字号替代默认缩放；默认比例保留 font-size-adjust 的实际/计算字号比例。
        val capFontSize = if (floating != null || firstLetterStyle?.hasExplicitFontSize == true) usedSize
            else capHeight * .85f * (if (computedSize > 0f) usedSize / computedSize else 1f)
        val capBuilder = AnnotatedString.Builder(capText)
        capBuilder.addStyle(style.span.copy(fontSize = capFontSize.sp, baselineShift = null), 0, capText.length)
        style.paint?.let { capBuilder.addReaderPaint(it, 0, capText.length) }
        val cap = projectedText(capBuilder.toAnnotatedString(), letterCss)
        val capStyle = css.toTextStyle(box.width, family(css), usedFontSize(css)).copy(textIndent = TextIndent.None)
        val capLayout = withTextStyleCache { measurer.measure(
            text = cap, style = capStyle,
            overflow = TextOverflow.Visible,
            softWrap = false,
            layoutDirection = LayoutDirection.Ltr,
            density = cssDensity,
            skipCache = true,
        ) }
        checkCancellation()
        val capWidth = capLayout.size.width.toFloat().coerceAtLeast(1f)
        val gap = floating?.margin?.right?.resolve(box.width) ?: (css.fontSize * 0.25f)
        if (floating != null && (capHeight <= 0f || capWidth + gap >= box.width)) return null
        val reducedWidth = (box.width - capWidth - gap).coerceAtLeast(1f)
        val narrow = measureParagraph(body, css, box.copy(width = reducedWidth), null)
        // 浮动只收窄与首字相交的行，注音增高的行也按实际行盒累计。
        var occupied = 0f
        val firstLines = if (lines != null) narrow.take(lines) else narrow.takeWhile {
            val overlaps = occupied < capHeight
            occupied += it.box.height
            overlaps
        }
        val prefixEnd = firstLines.lastOrNull()?.flowEnd ?: 0
        val prefixDisplayEnd = body.layoutMap?.displayAt(prefixEnd) ?: prefixEnd
        val rest = if (prefixDisplayEnd < body.text.length) {
            measureParagraph(
                body.slice(prefixDisplayEnd, body.text.length),
                css.copy(textIndent = 0f, textIndentLength = dev.composeepub.demo.css.CssLength(0f)),
                box, null,
            )
        } else {
            emptyList()
        }
        val shifted = firstLines.map { it.shiftX(capWidth + gap) }
        // 全宽续排的第一行仍与绕排末行相邻，不能丢失行间注音避让。
        val next = rest.firstOrNull()
        val continuation = if (next != null && next.rubies.isNotEmpty() && shifted.isNotEmpty()) {
            listOf(next.copy(box = next.clearPreviousLine(shifted.last()))) + rest.drop(1)
        } else rest
        val leading = capHeight - capLayout.size.height
        val vertical = (if (floating == null) leading.coerceAtLeast(0f) else leading) / 2f
        val capBaseline = vertical + capLayout.getLineBaseline(0)
        val capRect = Rect(0f, 0f, capWidth, capHeight)
        val firstRun = capRuns.first()
        val lastRun = capRuns.last()
        val capLine = ReaderLine(
            firstOffset = firstRun.firstOffset,
            endOffset = lastRun.endOffset,
            rect = capRect,
            baseline = capBaseline,
            sourceRuns = capRuns,
            sourceMarkers = emptyList(),
            hardBreak = false,
            firstCfi = textCursor.pointAt(firstRun.domPath, firstRun.domStart),
            endCfi = textCursor.pointAt(lastRun.domPath, lastRun.domEnd),
            layoutStart = 0,
            layoutEnd = capText.length,
            textLayout = capLayout,
            layoutOrigin = Offset(0f, vertical),
            emphasisRuns = emptyList(),
            baseFontFamilies = css.fontFamilies,
        )
        val capSource = paragraph.sourceText.substring(
            (firstRun.firstOffset - paragraph.firstOffset).coerceIn(0, paragraph.sourceText.length),
            (lastRun.endOffset - paragraph.firstOffset).coerceIn(0, paragraph.sourceText.length),
        )
        val capBox = LineBox(capBaseline, capHeight, contentAscent = capLayout.firstBaseline,
            contentDescent = capLayout.size.height - capLayout.firstBaseline, mixedMetrics = floating != null)
        val capMeasured = MeasuredLine(capLine, emptyList(), capSource, capBox)
        return DropCapLayout(capMeasured, shifted, continuation, capWidth, gap)
    }

    /** 表格列宽第一遍测量：自然宽与不拆西文词的最小内容宽。 */
    fun intrinsicWidths(
        input: InlineParagraph, css: CssStyle, table: Boolean = false, firstLineIndent: Float = 0f,
        inlineFlex: Boolean = false,
    ): IntrinsicWidths {
        val paragraph = measurementText(input, css)
        val family = family(css)
        fun spaced(source: InlineParagraph): AnnotatedString {
            val text = projectedText(source.text, css, source.styles).relativeFontSizes(usedFontSize(css))
            val spacing = punctuationPlan(source, css, text) ?: return text
            return applyTextSpacing(text, css.toSpanStyle(null, family, usedFontSize(css)),
                spacing.range(0, text.length, trimTrailing = false))
        }
        val placeholders = inlinePlaceholders(paragraph.images, paragraph.boxes, css.writingMode != CssWritingMode.HorizontalTb)
        val naturalText = spaced(paragraph)
        val style = css.toTextStyle(1f, family, usedFontSize(css)).copy(textIndent = TextIndent.None)
        val natural = withTextStyleCache { measurer.measure(
            text = naturalText, style = style,
            overflow = TextOverflow.Visible,
            softWrap = false,
            placeholders = placeholders,
            constraints = Constraints.fitPrioritizingWidth(
                minWidth = 0, maxWidth = Constraints.Infinity, minHeight = 0, maxHeight = Constraints.Infinity,
            ),
            layoutDirection = if (css.direction == CssDirection.Rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            density = cssDensity,
            skipCache = true,
        ) }
        checkCancellation()
        // 硬换行后的最长行可能比首行更宽。只给首行的文字宽度加缩进，排除居中偏移。
        val unindented = natural.size.width.toFloat()
        val maximum = when {
            // 原生整段宽度已经向上取整，嵌套标签逐项累加会放大舍入误差。
            inlineFlex -> (0 until natural.lineCount).maxOf { index ->
                val rect = natural.lineRect(index, 0f, checkCancellation, trimWhitespace = false, usePlaceholders = true)
                rect.width + if (index == 0) firstLineIndent.coerceAtLeast(0f) else 0f
            }
            firstLineIndent > 0f && naturalText.isNotEmpty() ->
                maxOf(unindented, ceil(natural.getLineRight(0) - natural.getLineLeft(0) + firstLineIndent))
            else -> unindented
        }
        if (css.whiteSpace == CssWhiteSpace.Pre || css.whiteSpace == CssWhiteSpace.NoWrap) {
            return IntrinsicWidths(maximum, maximum)
        }
        // 表格独立 rune 近似不增加自动音节点；保留已有手动 SHY 与逐字最小宽合同。
        val minimumCss = if (!table) css else css.copy(
            hyphens = if (css.hyphens == dev.composeepub.demo.css.CssHyphens.Auto) dev.composeepub.demo.css.CssHyphens.Manual else css.hyphens,
            wordBreak = dev.composeepub.demo.css.CssWordBreak.Normal,
            overflowWrap = dev.composeepub.demo.css.CssOverflowWrap.Normal,
            lineBreak = dev.composeepub.demo.css.CssLineBreak.Auto,
        )
        // 最小内容先插入合法断点，再用映射后的 owner 与 ruby 屏障重建标点计划；
        // 原段相邻标点的压缩不能跨过新插入的换行。
        val soft = paragraph.softBreakPlan(minimumCss, Float.POSITIVE_INFINITY, { measureAdvance(it, css) }, checkCancellation)
        val prepared = paragraph.mappedDisplay(soft.text, soft.map)
        val minimumText = prepared.minContentText(css, table, checkCancellation, soft.points)
        val minimumParagraph = prepared.copy(
            text = minimumText.text, images = minimumText.images, boxes = minimumText.boxes,
            styles = minimumText.styles, rubies = minimumText.rubies,
        )
        val spacedMinimum = spaced(minimumParagraph)
        val minimum = withTextStyleCache { measurer.measure(
            text = spacedMinimum, style = style,
            overflow = TextOverflow.Visible,
            softWrap = false,
            placeholders = inlinePlaceholders(minimumText.images, minimumText.boxes, css.writingMode != CssWritingMode.HorizontalTb),
            constraints = Constraints.fitPrioritizingWidth(
                minWidth = 0, maxWidth = Constraints.Infinity, minHeight = 0, maxHeight = Constraints.Infinity,
            ),
            layoutDirection = if (css.direction == CssDirection.Rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            density = cssDensity,
            skipCache = true,
        ) }
        checkCancellation()
        var minimumWidth = 0f
        for (line in 0 until minimum.lineCount) {
            checkCancellation()
            minimumWidth = maxOf(minimumWidth, minimum.lineRect(
                line, 0f, checkCancellation, trimWhitespace = false, usePlaceholders = true,
            ).width)
        }
        // 表格用真实词宽在多列之间分配余量，提前取整会平移相邻列的文字和边线。
        return IntrinsicWidths(if (table || inlineFlex) minimumWidth else ceil(minimumWidth), maximum)
    }

    fun vertical(
        input: InlineParagraph, css: CssStyle, box: FlowBox, pageColumnLength: Float? = null,
    ): MeasuredVerticalParagraph {
        val paragraph = measurementText(input, css).copy(rootDecorationPaint = ReaderPaintStyle(
            css.glyphColor ?: 0xFF24211Eu, css.backgroundColor ?: box.rootDecorationBackground, css.hasExplicitTextColor,
        ))
        val projected = if (runFonts == null && subsets == null) paragraph else paragraph.copy(text = projectedText(paragraph.text, css, paragraph.styles))
        val vertical = VerticalParagraphLayout(measurer, checkCancellation)
        return MeasuredVerticalParagraph(
            projected, css, box, vertical, pageColumnLength,
        ) { height ->
            val plan = softBreakPlan(paragraph, css, height)
            // 插入软点保留计划坐标并跳过零来源；原 SHY 仍按原字形逐字绘制。
            val display = if (plan.replaced.isEmpty()) plan.text else buildString(plan.text.length) {
                plan.text.forEachIndexed { index, char -> append(if (index in plan.replaced) '\u00AD' else char) }
            }
            val prepared = paragraph.mappedDisplay(display, plan.map)
            val content = if (runFonts == null && subsets == null) prepared else prepared.copy(text = projectedText(prepared.text, css, prepared.styles))
            val column = box.copy(width = height, trimTextEdges = false)
            val measured = measuredLines(paragraph, css, column, plan = plan).first
            // 原生单行测量可能忽略首行缩进。仅整章竖排恰好溢出时按首列净长重排，避免扣两次缩进。
            val single = measured.singleOrNull()
            val lines = if (pageColumnLength != null && single != null && single.indent > 0f &&
                single.line.rect.width + single.indent > height + .01f
            ) {
                val plain = css.copy(textIndent = 0f, textIndentLength = dev.composeepub.demo.css.CssLength(0f))
                measuredLines(paragraph, plain, column.copy(width = (height - single.indent).coerceAtLeast(1f)), plan = plan).first
            } else measured
            if (css.ellipsis && css.overflow.clipsY && lines.size == 1 && '\n' !in paragraph.text.text &&
                vertical.apply(content, css, lines).single().line.rect.height > height
            ) {
                val (shortened, visible) = ellipsize(paragraph, css, column, lines.single(), vertical)
                shortened to listOf(visible)
            } else content to lines
        }
    }

    private fun measuredLines(
        input: InlineParagraph, css: CssStyle, box: FlowBox, nativeWidth: Int? = null,
        plan: SoftHyphenPlan = softBreakPlan(input, css, box.width),
        firstLine: Boolean = true,
    ): Pair<List<MeasuredLine>, TextLineMetrics> {
        val prepared = input.mappedDisplay(plan.text, plan.map)
        val resolved = projectedText(prepared.text, css, prepared.styles).relativeFontSizes(usedFontSize(css))
        val punctuation = if (prepared.hasBidiControls) null else punctuationPlan(prepared, css, resolved)
        val base = css.toSpanStyle(null, family(css), usedFontSize(css))
        val inner = punctuation?.let { applyTextSpacing(resolved, base, it.range(0, resolved.length, trimTrailing = false)) } ?: resolved
        val result = layout(prepared, css, box.width, nativeWidth, inner)
        val left = (box.width - result.multiParagraph.width) * css.alignmentFraction(css.direction == CssDirection.Rtl)
        // 指标仍按计划行界读取，但片段必须映回原显示输入；原 TLR 的行数和断点不参与读取。
        // 原有独立 wrap 测量合同不在本段改写；真实 hyphens 计划才还原原显示行。
        val changed = plan.restoreBreakText || plan.points.isNotEmpty() || css.hyphens == dev.composeepub.demo.css.CssHyphens.Auto && plan.map != null
        val sourceLayout = if (changed) layout(input, css, box.width, nativeWidth) else result
        val metrics = TextLineMetrics(measurer, sourceLayout, css, box.trimTextEdges, checkCancellation,
            if (changed) plan.map else null, metricsCache) { font, text -> metricSample(font, text) }
        val sources = LineSources(prepared, textCursor, metrics, checkCancellation, css.writingMode != CssWritingMode.HorizontalTb, css)
        val quotes = if (result.lineCount > 1 && result.layoutInput.placeholders.isNotEmpty()) {
            chineseQuoteBreaks(resolved.text, css, checkCancellation)
        } else emptyList()
        val indentLimit = if (projectRuns && !prepared.hasBidiControls && css.direction == CssDirection.Ltr &&
            css.writingMode == CssWritingMode.HorizontalTb && plan.map == null) result.indentWordProbeLimit(checkCancellation) else null
        val refit = punctuation != null && (quotes.isNotEmpty() || punctuation.hasAdjustments ||
            punctuation.hasEdgeAdjustments || result.needsLineRefit(box.width))
        val spaced = if (refit || indentLimit != null) {
            val probes = lineMeasurer ?: TextMeasurer(result.layoutInput.fontFamilyResolver, cssDensity,
                LayoutDirection.Ltr, cacheSize = 64).also { lineMeasurer = it }
            SpacedParagraph(SpacedParagraphInput(resolved, result.layoutInput, box.width, firstLine,
                autospaceOffsets(prepared), quotes, indentLimit), punctuation, probes, checkCancellation).lines(result)
        } else null
        val tail = if (plan.points.isEmpty()) null else hyphenTail(css)
        val lines = (spaced?.let { sources.spacedLines(it, box.width) } ?: sources.lines(result, left)).map { measured ->
            val line = measured.line
            val start = plan.map?.sourceAt(measured.paragraphStart) ?: measured.paragraphStart
            val end = plan.map?.sourceAt(measured.paragraphEnd) ?: measured.paragraphEnd
            var display = if (changed) sourceLayout.layoutInput.text.subSequence(start, end) else null
            if (display != null && plan.forcedAutomatic) {
                var leading = 0
                while (leading < display!!.length && display[leading].code in setOf(0x20, 0x09, 0x0C)) leading++
                if (leading > 0) display = AnnotatedString.Builder(display!!).apply {
                    addStyle(SpanStyle(fontSize = 0.sp), 0, leading)
                }.toAnnotatedString()
            }
            val mappedSpacing = if (changed) line.spacing?.remap { local ->
                (plan.map?.sourceAt(measured.paragraphStart + local) ?: measured.paragraphStart + local) - start
            } else line.spacing
            val edged = textEdges(measured.copy(line = line.copy(
                originalDisplayText = display, originalDisplayStart = start, spacing = mappedSpacing,
            ), isolatedPaint = if (changed || prepared.hasBidiControls) null else isolatedWrappedLine(line)))
            if (tail == null || !plan.hyphenated(measured.paragraphEnd)) edged else {
                val shift = -tail.advance * css.alignmentFraction(css.direction == CssDirection.Rtl)
                edged.copy(line = edged.line.copy(
                    rect = edged.line.rect.copy(right = edged.line.rect.right + tail.advance).translate(shift, 0f),
                    layoutOrigin = edged.line.layoutOrigin + Offset(shift, 0f),
                    hyphenTail = tail.copy(offsetX = line.rect.width),
                ))
            }
        }.map { measured ->
            if (prepared.hasBidiControls || measured.line.originalDisplayText != null || measured.line.spacing != null) measured
            else retractWrappedAutospace(measured, prepared, measured.paragraphStart, measured.paragraphEnd,
                css.alignmentFraction(css.direction == CssDirection.Rtl))
        }
        val heading = input.isHeading && css.float == CssFloat.None && !css.outOfFlowPosition &&
            (css.display == CssDisplay.Block || css.display == CssDisplay.ListItem) &&
            css.writingMode == CssWritingMode.HorizontalTb && input.rubies.isEmpty() &&
            input.images.isEmpty() && input.boxes.isEmpty()
        return (if (heading) separateHeadingLines(lines, box.width) else lines) to metrics
    }

    /** 相邻行至少一行带装饰时，只把自然字框相交的高度加在前行下沿，保留首行基线。 */
    private fun separateHeadingLines(lines: List<MeasuredLine>, width: Float): List<MeasuredLine> {
        if (lines.size < 2 || lines.none { it.inlineBackgrounds.isNotEmpty() }) return lines
        return lines.mapIndexed { index, current ->
            val next = lines.getOrNull(index + 1) ?: return@mapIndexed current
            if ((!current.hasHeadingDecoration() && !next.hasHeadingDecoration()) ||
                current.sourceText.isBlank() || next.sourceText.isBlank()) return@mapIndexed current
            val bottom = current.box.ascent + current.headingExtents(width).descent
            val top = next.box.ascent - next.headingExtents(width).ascent
            val gap = bottom - current.box.height - top
            if (gap <= 0f) current else current.copy(box = current.box.copy(height = current.box.height + gap))
        }
    }

    private fun MeasuredLine.hasHeadingDecoration() =
        inlineBackgrounds.any { it.style.visibility == dev.composeepub.demo.css.CssVisibility.Visible }

    private fun MeasuredLine.headingExtents(width: Float): FontExtents {
        var extents = FontExtents(box.contentAscent, box.contentDescent)
        for (run in inlineBackgrounds) {
            val style = run.style
            if (style.visibility != dev.composeepub.demo.css.CssVisibility.Visible) continue
            val above = run.ascent + style.padding.top.resolve(width) + style.border.top.effectiveWidth
            val below = run.descent + style.padding.bottom.resolve(width) + style.border.bottom.effectiveWidth
            extents = extents.merge(FontExtents(above, below).shifted(run.offset))
        }
        return extents
    }

    /** 混合字号、行高或行内标签会改变相邻基线间距，平移整段再裁剪会带出邻行笔画。
     * 在断行和对齐完成后独绘各行，保留原段落的分页、命中与选区坐标。
     */
    private fun isolateParagraphLines(lines: List<MeasuredLine>, paragraph: InlineParagraph): List<MeasuredLine> {
        if (lines.size < 2 || paragraph.images.isNotEmpty() || paragraph.hasBidiControls ||
            lines.first().line.writingMode != CssWritingMode.HorizontalTb) return lines
        if (paragraph.boxes.isEmpty()) {
            // 同字号也可能因排版行高小于实际字号而跨越行带。
            val shortLineRisk = paragraph.isHeading || lines.any { it.line.hardBreak }
            val needsIsolation = lines.any {
                it.box.mixedMetrics || (shortLineRisk && it.box.height < it.line.textLayout.layoutInput.style.fontSize.value)
            }
            if (!needsIsolation) return lines
        } else if (paragraph.boxes.any { it.content == null }) return lines
        return lines.map { measured ->
            val line = measured.line
            if (line.textLayout.lineCount == 1) return@map measured
            val end = line.layoutEnd - if (line.hardBreak) 1 else 0
            // 空行也生成独立的空布局，保留来源和基线，避免回退到整段重画。
            val local = isolatedLine(line, end, TextUnit.Unspecified) ?: return lines
            measured.copy(isolatedPaint = local)
        }
    }

    /** 软换行前的拉丁文可能触发字体 locl 替换，改变续行数字的字形。仅重画等宽末行，分页和命中沿用整段。 */
    private fun isolatedWrappedLine(line: ReaderLine): TextLayoutResult? {
        val start = line.layoutStart
        if (start == 0 || line.hardBreak || line.writingMode != CssWritingMode.HorizontalTb) return null
        val input = line.textLayout.layoutInput
        val end = line.layoutEnd
        if (end != input.text.length || input.placeholders.isNotEmpty() || start >= end) return null
        val underline = input.text.spanStyles.any {
            it.start == start && it.end == end && it.item.textDecoration == TextDecoration.Underline
        }
        if (!underline && !input.text[start].isDigit()) return null
        return isolatedLine(line, end, input.style.lineHeight)?.takeIf {
            kotlin.math.abs(it.getLineRight(0) - line.rect.width) < .01f
        }
    }

    private fun TextLayoutInput.linePlaceholders(start: Int, end: Int): List<AnnotatedString.Range<Placeholder>> =
        placeholders.mapNotNull {
            if (it.start < start || it.end > end) null
            else AnnotatedString.Range(it.item, it.start - start, it.end - start)
        }

    private fun isolatedLine(line: ReaderLine, end: Int, height: TextUnit): TextLayoutResult? {
        val input = line.textLayout.layoutInput
        val start = line.layoutStart
        if (start < end && line.textLayout.getParagraphDirection(start) != ResolvedTextDirection.Ltr) return null
        checkCancellation()
        val local = withTextStyleCache { measurer.measure(
            text = input.text.subSequence(start, end), softWrap = false,
            placeholders = input.linePlaceholders(start, end),
            style = input.style.copy(textIndent = TextIndent.None, textAlign = TextAlign.Left, lineHeight = height),
            layoutDirection = input.layoutDirection, density = input.density,
        ) }
        return local.takeIf { it.lineCount == 1 }
    }

    /** Flutter 只将自动间距应用于同一行的相邻字符；被软换行拆开的边界不能留字距。 */
    private fun retractWrappedAutospace(
        measured: MeasuredLine,
        paragraph: InlineParagraph,
        start: Int,
        end: Int,
        alignmentFraction: Float,
        displayText: AnnotatedString = measured.line.textLayout.layoutInput.text.subSequence(start, end),
    ): MeasuredLine {
        if (end <= start || end >= paragraph.text.length) return measured
        val previousOffset = end - 1
        val left = paragraph.text.text[previousOffset]
        val right = paragraph.text.text[end]
        if (!autospaceBoundary(left, right)) return measured
        if (paragraph.sourceRuns.none { previousOffset in it.layoutStart until it.layoutEnd } ||
            paragraph.sourceRuns.none { end in it.layoutStart until it.layoutEnd }) return measured
        val inlineStyle = paragraph.styles.lastOrNull { previousOffset in it.start until it.end }?.item ?: return measured
        if (!inlineStyle.autospace || inlineStyle.autospaceSpacing <= 0f) return measured

        val line = measured.line
        val localOffset = line.layoutStart + previousOffset - start
        if (localOffset !in 0 until displayText.length) return measured
        val effective = displayText.spanStyles.asSequence().filter { localOffset in it.start until it.end }
            .fold(line.textLayout.layoutInput.style.toSpanStyle()) { current, range -> current.merge(range.item) }
        val spacing = (effective.letterSpacing.takeIf { it.isSp }?.value ?: 0f) - inlineStyle.autospaceSpacing
        val adjusted = AnnotatedString.Builder(displayText).apply {
            addStyle(SpanStyle(letterSpacing = spacing.sp), localOffset, localOffset + 1)
        }.toAnnotatedString()
        val input = line.textLayout.layoutInput
        val placeholders = input.linePlaceholders(line.layoutStart, line.layoutEnd)
        val layout = justification.measureLine(adjusted, input.copy(
            text = adjusted,
            placeholders = placeholders,
            constraints = Constraints(maxWidth = Constraints.Infinity, maxHeight = Constraints.Infinity),
        ))
        val bounds = layout.lineRect(0, 0f, checkCancellation, trimWhitespace = false, usePlaceholders = true)
        val delta = line.rect.width - (line.hyphenTail?.advance ?: 0f) - bounds.width
        val origin = Offset(line.rect.left + delta * alignmentFraction - bounds.left, line.baseline - layout.firstBaseline)
        val corrected = line.withLayout(layout, origin, bounds, checkCancellation).copy(
            originalDisplayText = line.originalDisplayText?.let { adjusted },
            originalDisplayStart = if (line.originalDisplayText == null) line.originalDisplayStart else start,
            hyphenTail = line.hyphenTail?.copy(offsetX = bounds.width),
        )
        val placeholderDelta = { paragraphOffset: Int ->
            val oldOffset = line.layoutStart + paragraphOffset - start
            val oldIndex = input.placeholders.indexOfFirst { it.start == oldOffset }
            val newIndex = placeholders.indexOfFirst { it.start == oldOffset - line.layoutStart }
            if (oldIndex < 0 || newIndex < 0) null else {
                val oldRect = line.textLayout.placeholderRects[oldIndex]
                val newRect = layout.placeholderRects[newIndex]
                if (oldRect == null || newRect == null) null else newRect.left - oldRect.left
            }
        }
        val imageDeltas = paragraph.images.asSequence()
            .filter { it.layoutOffset in start until end }
            .map { placeholderDelta(it.layoutOffset) }
            .filterNotNull()
            .toList()
        return measured.copy(
            line = corrected,
            images = measured.images.mapIndexed { index, image ->
                image.withGeometry(rect = image.rect.translate(imageDeltas.getOrElse(index) { 0f }, 0f))
            },
            boxes = measured.boxes.map { box ->
                box.copy(rect = box.rect.translate(placeholderDelta(box.box.layoutOffset) ?: 0f, 0f))
            },
        )
    }

    /** 原生计划只决定断点；冻结 _result.text 与最终横排行绘制使用带原注解的真实显示片段。 */
    private fun restoreDisplay(measured: MeasuredLine, paragraph: InlineParagraph, css: CssStyle): MeasuredLine {
        val line = measured.line
        val text = line.originalDisplayText ?: return measured
        val start = line.originalDisplayStart
        val end = start + text.length
        val spaced = line.spacing?.let { applyTextSpacing(text, line.textLayout.layoutInput.style.toSpanStyle(), it) } ?: text
        val layout = justification.measureLine(spaced, line.textLayout.layoutInput)
        val bounds = layout.lineRect(0, 0f, checkCancellation, trimWhitespace = false, usePlaceholders = true)
        val origin = Offset(line.rect.left - bounds.left, line.baseline - layout.firstBaseline)
        val final = line.withLayout(layout, origin, bounds, checkCancellation).copy(
            originalDisplayText = spaced,
            layoutEnd = text.length,
            sourceRuns = paragraph.sourceRuns.mapNotNull { it.intersectLayout(start, end, start) },
            sourceMarkers = paragraph.sourceMarkers.filter { it.layoutOffset in start until end }
                .map { it.copy(layoutOffset = it.layoutOffset - start) },
            emphasisRuns = paragraph.styles.mapNotNull { range ->
                val from = maxOf(start, range.start)
                val until = minOf(end, range.end)
                range.item.emphasis?.takeIf { from < until }?.let { AnnotatedString.Range(it, from - start, until - start) }
            },
        )
        return retractWrappedAutospace(measured.copy(line = final), paragraph, start, end,
            css.alignmentFraction(css.direction == CssDirection.Rtl), spaced)
    }

    private fun hyphenTail(css: CssStyle): ReaderLineTail {
        checkCancellation()
        val paint = ReaderPaintStyle(
            if (css.visibility == dev.composeepub.demo.css.CssVisibility.Visible) css.glyphColor ?: 0xFF24211Eu else 0u,
            readerPaintBackground(null, null), css.hasExplicitTextColor,
        )
        val text = AnnotatedString.Builder("\u2010").apply {
            addStyle(SpanStyle(color = Color(paint.color.toInt())), 0, 1)
            addReaderPaint(paint, 0, 1)
        }.toAnnotatedString()
        val projected = projectedText(text, css)
        val style = css.toTextStyle(1f, family(css), usedFontSize(css)).copy(textIndent = TextIndent.None,
            textAlign = TextAlign.Left, textDirection = TextDirection.Ltr)
        val layout = withTextStyleCache { measurer.measure(
            projected, style = style,
            overflow = TextOverflow.Visible, softWrap = false, density = cssDensity,
            layoutDirection = LayoutDirection.Ltr, skipCache = true,
        ) }
        checkCancellation()
        return ReaderLineTail(layout, layout.lineRect(0, 0f, checkCancellation).width)
    }

    /** 页尾按关闭首尾行高扩展后的整行总高裁边，不能把自然光标下沿当成总高。 */
    private fun textEdges(measured: MeasuredLine): MeasuredLine {
        val box = measured.box
        if (!box.trimMargin || measured.images.isNotEmpty() || measured.boxes.isNotEmpty()) return measured
        // 保存调整字距和还原软断点前的原行，后续仅在分页确实需要下沿时测量。
        val line = measured.line
        val edge = lazy(LazyThreadSafetyMode.NONE) { textBottomTrim(line, box) }
        return measured.copy(box = box.copy(bottomEdge = edge))
    }

    private fun textBottomTrim(line: ReaderLine, box: LineBox): Float {
        val input = line.textLayout.layoutInput
        val end = line.layoutEnd - if (line.hardBreak) 1 else 0
        checkCancellation()
        val text = line.originalDisplayText?.let { if (it.text.endsWith('\n')) it.subSequence(0, it.length - 1) else it }
            ?: input.text.subSequence(line.layoutStart, end)
        val trimmedHeight = metricsCache.trimmedTextHeight(text, input, measurer)
        checkCancellation()
        // 复用正式自然上沿；这里只读公开总高，不另取单行 baseline 或外推首行差值。
        val descent = trimmedHeight - box.contentAscent
        return (box.height - box.ascent - descent).coerceAtLeast(0f)
    }

    private fun layout(
        paragraph: InlineParagraph, css: CssStyle, width: Float, nativeWidth: Int?,
        text: AnnotatedString = projectedText(paragraph.text, css, paragraph.styles).relativeFontSizes(usedFontSize(css)),
    ): TextLayoutResult {
        val rtl = css.direction == CssDirection.Rtl
        val wrapping = css.whiteSpace != CssWhiteSpace.Pre && css.whiteSpace != CssWhiteSpace.NoWrap
        // 相对长度换算可能比整数边界小一个浮点步长，例如 18.4 × 18 ÷ 16 × 10。
        val widthPixels = nativeWidth ?: paragraphWidthPixels(width)
        val base = css.toTextStyle(width, family(css), usedFontSize(css))
        // 禁止软换行时，原生缩进仍可能让超宽词另起一行。
        val style = if (!wrapping && projectRuns && css.writingMode == CssWritingMode.HorizontalTb) {
            base.copy(textIndent = TextIndent.None)
        } else base
        val constraints = Constraints.fitPrioritizingWidth(
            minWidth = widthPixels,
            maxWidth = if (wrapping) widthPixels else Constraints.Infinity,
            minHeight = 0,
            maxHeight = Constraints.Infinity,
        )
        val direction = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
        val placeholders = inlinePlaceholders(paragraph.images, paragraph.boxes, css.writingMode != CssWritingMode.HorizontalTb)
        val eligible = layoutCache != null && css.writingMode == CssWritingMode.HorizontalTb &&
            paragraph.images.isEmpty() && paragraph.boxes.isEmpty() && paragraph.rubies.isEmpty() &&
            paragraph.layoutMap == null && paragraph.sourceMarkers.isEmpty() &&
            !paragraph.hasAuthoredInlineRuns && paragraph.text.text.length in 1..4096 &&
            '­' !in paragraph.text.text
        checkCancellation()
        val compute = {
            withTextStyleCache { measurer.measure(
                text = text, style = style, overflow = TextOverflow.Visible, softWrap = wrapping,
                placeholders = placeholders, constraints = constraints, layoutDirection = direction,
                density = cssDensity, skipCache = true,
            ) }
        }
        val result = if (eligible) {
            layoutCache!!.measure(measurer, "$cacheFontKey|${css.fontFamilies}|${css.fontStretch}",
                text, style, wrapping, constraints, direction, cssDensity, placeholders, compute)
        } else compute()
        checkCancellation()
        return result
    }
}

internal data class IntrinsicWidths(val minimum: Float, val maximum: Float)

internal data class DropCapLayout(
    val cap: MeasuredLine,
    val firstLines: List<MeasuredLine>,
    val rest: List<MeasuredLine>,
    val capWidth: Float,
    val gap: Float,
)

private fun ReaderSourceRun.trimToSource(length: Int): ReaderSourceRun = copy(
    layoutEnd = layoutStart + length,
    endOffset = firstOffset + length,
    domEnd = domStart + length,
    aliases = aliases.filter { it.layoutOffset < layoutStart + length },
)

private fun MeasuredLine.shiftX(dx: Float): MeasuredLine = copy(
    line = line.translated(Offset(dx, 0f)),
    rubies = rubies.map { it.copy(origin = it.origin + Offset(dx, 0f)) },
)

/** CSS run 已扁平化；保留根 Sp 的精度，避免 Android 的 AbsoluteSizeSpan 把局部字号取整。 */
internal fun AnnotatedString.relativeFontSizes(baseFontSize: Float): AnnotatedString {
    // font-size:0 合法，正字号子元素无法相对零基准表达，继续保留原 Sp 测量语义。
    if (baseFontSize <= 0f) return this
    val spans = spanStyles
    var index = 0
    while (index < spans.size && !spans[index].item.fontSize.isSp) index++
    if (index == spans.size) return this
    return mapAnnotations { range ->
        val span = range.item as? SpanStyle
        if (span == null || !span.fontSize.isSp) range else {
            val size = if (span.fontSize.value == baseFontSize) TextUnit.Unspecified else (span.fontSize.value / baseFontSize).em
            AnnotatedString.Range(span.copy(fontSize = size), range.start, range.end, range.tag)
        }
    }
}

internal data class MeasuredLine(
    val line: ReaderLine, val images: List<ReaderImage>, val sourceText: String, val box: LineBox,
    val rubies: List<MeasuredRuby> = emptyList(),
    val boxes: List<MeasuredInlineBox> = emptyList(),
    val placeholderBounds: Boolean = false,
    /** 原段布局边界，最终 TLR 切片归零后仍供字符样式、注音和占位查找。 */
    val paragraphStart: Int = line.layoutStart,
    val paragraphEnd: Int = line.layoutEnd,
    /** 原文来源边界，可能因显示文本映射与 paragraphStart/end 不同。 */
    val flowStart: Int = line.layoutStart,
    val flowEnd: Int = line.layoutEnd,
    /** 测量行原点与缩进单独保留；TLR origin 包含 glyph bearing，不能拿来比较 CSS 缩进。 */
    val offsetX: Float = 0f,
    val indent: Float = 0f,
    val isParagraphLast: Boolean = false,
    val isolatedPaint: TextLayoutResult? = null,
    val inlineBackgrounds: List<InlineBackgroundRun> = emptyList(),
)

private class LineSources(
    private val paragraph: InlineParagraph,
    private val cfi: ChapterCfiIndex.TextCursor,
    private val metrics: TextLineMetrics,
    private val checkCancellation: () -> Unit,
    private val vertical: Boolean,
    private val css: CssStyle,
) {
    private var runIndex = 0
    private var imageIndex = 0
    private var boxIndex = 0
    private val placeholderIndices = (paragraph.images.map { it.layoutOffset } + paragraph.boxes.map { it.layoutOffset })
        .sorted().withIndex().associate { it.value to it.index }
    private var markerIndex = 0
    private var styleIndex = 0
    private var offset = paragraph.firstOffset

    fun lines(layout: TextLayoutResult, left: Float): List<MeasuredLine> {
        val last = layout.lineCount - 1
        // 末尾换行后的空行，原生行首可能落在换行符上或其后。换行仍归上一行持有。
        val trailingEmpty = last > 0 && paragraph.text.text.endsWith('\n') &&
            layout.getLineStart(last) >= paragraph.text.lastIndex
        // 部分平台对纯 br 段落重复返回行首 0，按实际换行标记分行，避免多出无来源的空行。
        val breaksOnly = paragraph.sourceText.isEmpty() && paragraph.text.length > 0 &&
            paragraph.text.length <= layout.lineCount && paragraph.text.text.all { it == '\n' }
        val count = when {
            breaksOnly -> paragraph.text.length
            trailingEmpty -> last
            else -> layout.lineCount
        }
        val continuationSafe = layout.supportsContinuationBands()
        val starts = if (breaksOnly) IntArray(count) { it } else placeholderLineStarts(layout, count)
        return List(count) { index ->
            checkCancellation()
            val start = starts?.get(index) ?: layout.getLineStart(index)
            val end = if (index + 1 == count) paragraph.text.length else starts?.get(index + 1) ?: layout.getLineStart(index + 1)
            val indent = if (index == 0 && css.whiteSpace != CssWhiteSpace.Pre && css.whiteSpace != CssWhiteSpace.NoWrap) {
                layout.layoutInput.style.textIndent?.firstLine?.value ?: 0f
            } else 0f
            val lineLeft = layout.getLineLeft(index)
            val origin = if (indent > 0f && lineLeft == 0f && layout.missesColumnIndent(indent)) left + indent else left
            lineRange(layout, index, start, end, origin, index == count - 1, continuationSafe, null,
                end, indent = indent, offsetX = origin + lineLeft)
        }
    }

    // 部分原生布局在定宽文字栏扣掉了首行可用宽度，却仍从栏左端绘制。
    private fun TextLayoutResult.missesColumnIndent(indent: Float): Boolean =
        !vertical && css.width != null && css.direction == CssDirection.Ltr &&
            (css.textAlign == CssTextAlign.Start || css.textAlign == CssTextAlign.Left) &&
            getLineRight(0) + indent <= multiParagraph.width + .01f && getLineEnd(0) > 0 &&
            getBoundingBox(0).left == 0f

    /** Skia 对连续占位符可能返回重复行首。纯占位段落按占位框实际所在行划分，避免后行叠到前行。 */
    private fun placeholderLineStarts(layout: TextLayoutResult, count: Int): IntArray? {
        val placeholders = layout.layoutInput.placeholders
        if (count < 2 || vertical || placeholders.size < count ||
            paragraph.text.text.any { it != '\uFFFC' && it != ' ' }) return null
        val starts = IntArray(count)
        // 横排图片与行内盒均按 AboveBaseline 对齐。同一行的下沿相同，即使原生行高误报为零。
        var line = 0
        var baseline = layout.placeholderRects.firstOrNull()?.bottom ?: return null
        for (index in 1 until placeholders.size) {
            checkCancellation()
            val bottom = layout.placeholderRects[index]?.bottom ?: return null
            if (bottom > baseline + .01f) {
                if (++line >= count) return null
                starts[line] = placeholders[index].start
                baseline = bottom
            }
        }
        return starts.takeIf { line == count - 1 }
    }

    fun spacedLines(lines: List<SpacedLine>, width: Float): List<MeasuredLine> {
        runIndex = 0; imageIndex = 0; boxIndex = 0; markerIndex = 0; styleIndex = 0; offset = paragraph.firstOffset
        return lines.mapIndexed { index, spaced ->
            checkCancellation()
            val end = spaced.end
            val localEnd = end - spaced.start
            val left = spaced.indent + (width - spaced.indent - spaced.width) * css.alignmentFraction(false)
            lineRange(spaced.layout, 0, spaced.start, end, left, index == lines.lastIndex,
                spaced.layout.supportsContinuationBands(), spaced, localEnd,
                indent = spaced.indent, offsetX = left)
        }
    }

    private fun lineRange(
        layout: TextLayoutResult, index: Int, paragraphStart: Int, paragraphEnd: Int, left: Float, last: Boolean,
        continuationSafe: Boolean, spaced: SpacedLine?, layoutEnd: Int,
        indent: Float, offsetX: Float,
    ): MeasuredLine {
        val paragraphLocal = spaced != null
        val rebase = if (paragraphLocal) paragraphStart else 0
        val start = paragraphStart - rebase
        val end = if (paragraphLocal) layoutEnd else paragraphEnd
        val runs = runsInLine(paragraphStart, paragraphEnd, rebase)
        val images = if (paragraphLocal) imagesInSegment(layout, paragraphStart, paragraphEnd)
            else imagesInLine(layout, end)
        val boxes = if (paragraphLocal) boxesInSegment(layout, paragraphStart, paragraphEnd)
            else boxesInLine(layout, end)
        val markers = markersInLine(paragraphEnd, rebase)
        val endOffset = paragraph.sourceBoundaryAt(paragraphEnd)
        val sourceStyles = stylesInLine(paragraphStart, paragraphEnd)
        val styles = if (paragraphLocal) sourceStyles.mapNotNull { range ->
            val from = maxOf(paragraphStart, range.start)
            val until = minOf(paragraphEnd, range.end)
            if (from < until) AnnotatedString.Range(range.item, from - paragraphStart, until - paragraphStart) else null
        } else sourceStyles
        val onlyObjects = !vertical && (images.isNotEmpty() || boxes.isNotEmpty()) &&
            (start until end).all { layout.layoutInput.text[it] == '\uFFFC' ||
                css.whiteSpace == CssWhiteSpace.Normal && layout.layoutInput.text[it] == ' ' }
        val rect = if (onlyObjects) {
            val first = minOf(images.minOfOrNull { it.left } ?: Float.POSITIVE_INFINITY,
                boxes.minOfOrNull { it.second } ?: Float.POSITIVE_INFINITY)
            val lastEdge = maxOf(images.maxOfOrNull { it.left + it.item.outerWidth } ?: Float.NEGATIVE_INFINITY,
                boxes.maxOfOrNull { it.second + it.first.outerWidth } ?: Float.NEGATIVE_INFINITY)
            Rect(left + first, layout.getLineTop(index), left + lastEdge, layout.getLineBottom(index))
        } else {
            val usePlaceholders = boxes.isNotEmpty() || !vertical && images.isNotEmpty()
            val bounds = spaced?.bounds
            val positioned = if (!vertical && bounds != null && (usePlaceholders || layout.layoutInput.placeholders.isEmpty())) {
                Rect(left + bounds.left, bounds.top, left + bounds.right, bounds.bottom)
            } else layout.lineRect(index, left, checkCancellation, trimWhitespace = false, usePlaceholders = usePlaceholders)
            positioned.withContentBoxes(boxes, left)
        }
        val line = ReaderLine(
            firstOffset = offset,
            endOffset = endOffset,
            rect = rect,
            baseline = layout.getLineBaseline(index),
            sourceRuns = runs,
            sourceMarkers = markers,
            hardBreak = paragraph.text.text.getOrNull(paragraphEnd - 1) == '\n' && paragraphEnd > paragraphStart,
            firstCfi = firstAnchor(runs, markers, boxes, rebase),
            endCfi = endAnchor(runs, markers, boxes, rebase),
            layoutStart = start,
            layoutEnd = end,
            textLayout = layout,
            layoutOrigin = Offset(left, 0f),
            spacing = spaced?.spacing,
            continuationSafe = continuationSafe,
            emphasisRuns = styles.mapNotNull { range ->
                range.item.emphasis?.let {
                    val from = maxOf(range.start, start)
                    val until = minOf(range.end, end)
                    if (from < until) AnnotatedString.Range(it, from, until) else null
                }
            },
            baseFontFamilies = css.fontFamilies,
        )
        val sourceText = paragraph.sourceText.substring(offset - paragraph.firstOffset, endOffset - paragraph.firstOffset)
        offset = endOffset
        // 续行可能没有注音绘制对象，裁边资格仍须检查原始基文范围。
        val hasRuby = paragraph.rubies.any {
            checkCancellation()
            it.end > paragraphStart && it.start < paragraphEnd
        }
        val metricLine = if (paragraphLocal) line.copy(layoutStart = paragraphStart, layoutEnd = paragraphEnd) else line
        val box = metrics.box(metricLine, sourceStyles, images, hasRuby, boxes.map { it.first }).let { base ->
            if (vertical || !last) base else {
                val under = css.readerTextEmphasis()?.position?.isUnder == true
                base.copy(height = base.height + if (under) css.fontSize * .12f else 0f)
            }
        }
        return MeasuredLine(line, images.map { it.place(line.baseline, box, cfi) }, sourceText, box,
            boxes = boxes.map { (item, left) -> item.placed(left, line.baseline, box) }, placeholderBounds = onlyObjects,
            paragraphStart = paragraphStart,
            paragraphEnd = paragraphEnd,
            flowStart = paragraph.layoutMap?.sourceAt(paragraphStart) ?: paragraphStart,
            flowEnd = paragraph.layoutMap?.sourceAt(paragraphEnd) ?: paragraphEnd,
            inlineBackgrounds = metrics.inlineBackgroundRuns(sourceStyles, paragraphStart, paragraphEnd, box.ascent),
            offsetX = offsetX, indent = indent, isParagraphLast = last)
    }

    /** 纯原子段落的原生 visibleEnd 可能为零，外部行框仍须包含真实占位。 */
    private fun Rect.withContentBoxes(boxes: List<Pair<InlineBox, Float>>, x: Float): Rect {
        val content = boxes.filter { it.first.content != null }
        if (content.isEmpty()) return this
        val start = content.minOf { x + it.second }
        val end = content.maxOf { x + it.second + it.first.outerWidth }
        return copy(left = if (width > 0f) minOf(left, start) else start, right = maxOf(right, end))
    }

    private fun firstAnchor(runs: List<ReaderSourceRun>, markers: List<ReaderSourceMarker>,
        boxes: List<Pair<InlineBox, Float>>, rebase: Int): String? {
        val text = runs.firstOrNull()
        val objectMarker = markers.firstOrNull {
            it.isObjectAnchor(boxes, rebase) && it.layoutOffset < (text?.layoutStart ?: Int.MAX_VALUE)
        }
        return objectMarker?.let { objectAnchor(it, boxes, rebase, false) } ?:
            text?.let { cfi.pointAt(it.domPath, it.domStart) } ?: boxes.firstOrNull()?.first?.domPath?.let { cfi.pointAt(it) }
    }

    private fun endAnchor(runs: List<ReaderSourceRun>, markers: List<ReaderSourceMarker>,
        boxes: List<Pair<InlineBox, Float>>, rebase: Int): String? {
        val text = runs.lastOrNull()
        val objectMarker = markers.lastOrNull {
            it.isObjectAnchor(boxes, rebase) && it.layoutOffset >= (text?.layoutEnd ?: 0)
        }
        return objectMarker?.let { objectAnchor(it, boxes, rebase, true) } ?: text?.let { run ->
            val alias = run.aliases.lastOrNull { it.layoutOffset == run.layoutEnd - 1 }
            if (alias != null) cfi.pointAt(alias.domPath, alias.domEnd) else cfi.pointAt(run.domPath, run.domEnd)
        } ?: boxes.lastOrNull()?.first?.domPath?.let { cfi.pointAt(it) }
    }

    /** CFI 复用行内来源；只有对象盒查询需要恢复段内偏移。 */
    private fun objectAnchor(marker: ReaderSourceMarker, boxes: List<Pair<InlineBox, Float>>, rebase: Int, end: Boolean): String? {
        val content = boxes.firstOrNull { it.first.layoutOffset == marker.layoutOffset + rebase }?.first?.content
        return (if (end) content?.endCfi else content?.firstCfi)
            ?: marker.domPath?.let { cfi.pointAt(it) }
    }

    private fun ReaderSourceMarker.isObjectAnchor(boxes: List<Pair<InlineBox, Float>>, rebase: Int): Boolean = domPath != null &&
        (kind == ReaderSourceMarkerKind.Image || kind == ReaderSourceMarkerKind.InlineBox &&
            boxes.any { it.first.layoutOffset == layoutOffset + rebase && it.first.content != null })

    private fun stylesInLine(start: Int, end: Int): List<AnnotatedString.Range<InlineStyle>> {
        val styles = paragraph.styles
        while (styleIndex < styles.size && styles[styleIndex].end <= start) styleIndex++
        var limit = styleIndex
        while (limit < styles.size && styles[limit].start < end) limit++
        return styles.subList(styleIndex, limit)
    }

    private fun markersInLine(end: Int, rebase: Int): List<ReaderSourceMarker> = buildList {
        while (markerIndex < paragraph.sourceMarkers.size && paragraph.sourceMarkers[markerIndex].layoutOffset < end) {
            val marker = paragraph.sourceMarkers[markerIndex++]
            if (rebase == 0) add(marker)
            else if (marker.layoutOffset >= rebase) add(marker.copy(layoutOffset = marker.layoutOffset - rebase))
        }
    }

    private fun runsInLine(start: Int, end: Int, rebase: Int): List<ReaderSourceRun> = buildList {
        val runs = paragraph.sourceRuns
        while (runIndex < runs.size && runs[runIndex].layoutStart < end) {
            val run = runs[runIndex]
            if (run.layoutEnd > start) run.intersectLayout(start, end, rebase)?.let(::add)
            if (run.layoutEnd > end) break
            runIndex++
        }
    }

    private fun imagesInLine(layout: TextLayoutResult, end: Int): List<MeasuredInlineImage> = buildList {
        while (imageIndex < paragraph.images.size && paragraph.images[imageIndex].layoutOffset < end) {
            val image = paragraph.images[imageIndex]
            imageIndex++
            val rect = layout.placeholderRects[placeholderIndices.getValue(image.layoutOffset)] ?: continue
            add(MeasuredInlineImage(image, rect.left, if (vertical) image.image.size.width else image.outerHeight))
        }
    }

    private fun imagesInSegment(layout: TextLayoutResult, start: Int, end: Int): List<MeasuredInlineImage> = buildList {
        for (image in paragraph.images) {
            if (image.layoutOffset !in start until end) continue
            val local = image.layoutOffset - start
            val index = layout.layoutInput.placeholders.indexOfFirst { it.start == local }
            if (index < 0) continue
            val rect = layout.placeholderRects[index] ?: continue
            add(MeasuredInlineImage(image, rect.left, if (vertical) image.image.size.width else image.outerHeight))
        }
    }

    private fun boxesInLine(layout: TextLayoutResult, end: Int): List<Pair<InlineBox, Float>> = buildList {
        while (boxIndex < paragraph.boxes.size && paragraph.boxes[boxIndex].layoutOffset < end) {
            val box = paragraph.boxes[boxIndex++]
            val rect = layout.placeholderRects[placeholderIndices.getValue(box.layoutOffset)] ?: continue
            add(box to rect.left)
        }
    }

    private fun boxesInSegment(layout: TextLayoutResult, start: Int, end: Int): List<Pair<InlineBox, Float>> = buildList {
        for (box in paragraph.boxes) {
            if (box.layoutOffset !in start until end) continue
            val local = box.layoutOffset - start
            val index = layout.layoutInput.placeholders.indexOfFirst { it.start == local }
            if (index < 0) continue
            val rect = layout.placeholderRects[index] ?: continue
            add(box to rect.left)
        }
    }
}

private fun TextLayoutResult.supportsContinuationBands(): Boolean {
    val style = layoutInput.style
    return style.textDecoration == null && style.shadow == null &&
        style.background == androidx.compose.ui.graphics.Color.Unspecified &&
        layoutInput.text.spanStyles.none { range ->
            range.item.textDecoration != null || range.item.shadow != null ||
                range.item.background != androidx.compose.ui.graphics.Color.Unspecified
        }
}

internal data class MeasuredInlineImage(val item: InlineImage, val left: Float, val height: Float = item.outerHeight) {

    fun place(baseline: Float, line: LineBox, cfi: ChapterCfiIndex.TextCursor): ReaderImage {
        val top = when (item.alignment.align) {
            CssVerticalAlign.Top -> baseline - line.ascent
            CssVerticalAlign.Bottom -> baseline - line.ascent + line.height - height
            else -> baseline - item.alignment.ascent(height)
        }
        return ReaderImage(
            item.anchorOffset, item.domPath, item.domPath?.let { cfi.pointAt(it) },
            item.image.path, Rect(Offset(left + item.margins.left, top + item.margins.top), item.image.size), item.image.bitmap,
            isInline = true,
        ).also { it.imageFit = item.image.readerImageFit(item.margins.frame) }
    }
}

internal fun TextLayoutResult.lineRect(index: Int, x: Float, checkCancellation: () -> Unit = {}): Rect =
    lineRect(index, x, checkCancellation, trimWhitespace = false, usePlaceholders = false)

internal fun TextLayoutResult.lineRect(
    index: Int,
    x: Float,
    checkCancellation: () -> Unit,
    trimWhitespace: Boolean,
    usePlaceholders: Boolean,
): Rect {
    var start = getLineStart(index)
    // 居中测量只折叠 CSS 空白，保留行内盒两侧的不换行空格和全角空格。
    var end = getLineEnd(index, visibleEnd = !trimWhitespace)
    if (usePlaceholders) {
        // 纯占位行或行尾占位对象可能落在 visibleEnd 之外，但仍是该行的真实内容宽度。
        val limit = if (index + 1 < lineCount) getLineStart(index + 1) else layoutInput.text.length
        layoutInput.placeholders.forEach { placeholder ->
            if (placeholder.start >= start && placeholder.start < limit) end = maxOf(end, placeholder.end)
        }
    }
    while (trimWhitespace && start < end && layoutInput.text[start] in CSS_SPACE) {
        checkCancellation()
        start++
    }
    while (trimWhitespace && end > start && layoutInput.text[end - 1] in CSS_SPACE) {
        checkCancellation()
        end--
    }
    val top = getLineTop(index)
    val bottom = getLineBottom(index).coerceAtLeast(top + 1f)
    // 普通横排正文的字符框沿行单调前进。保留平台给出的缩进和实际字距，避免逐字重复塑形。
    if (end - start >= 4 && layoutInput.hasSimpleAdvances(start, end, checkCancellation)) {
        val first = getBoundingBox(start)
        val last = getBoundingBox(end - 1)
        if (first.width > 0f && last.width > 0f && first.right <= last.left) {
            return Rect(x + first.left, top, x + last.right, bottom)
        }
    }
    var left = Float.POSITIVE_INFINITY
    var right = Float.NEGATIVE_INFINITY
    val placeholders = if (usePlaceholders) layoutInput.placeholders else emptyList()
    var placeholderIndex = 0
    // 原生行左右沿不一定包含首行缩进；字符框与绘制、命中使用同一套实际位置。
    // 合并整行可见字符，避免混合双向文本仅取逻辑首尾时漏掉视觉边缘。
    for (offset in start until end) {
        checkCancellation()
        while (placeholderIndex < placeholders.size && placeholders[placeholderIndex].end <= offset) placeholderIndex++
        val placeholder = placeholders.getOrNull(placeholderIndex)?.takeIf { offset >= it.start }
        val bounds = if (placeholder != null) placeholderRects[placeholderIndex] ?: continue else getBoundingBox(offset)
        if (bounds.width <= 0f) continue
        left = minOf(left, bounds.left)
        right = maxOf(right, bounds.right)
    }
    if (left == Float.POSITIVE_INFINITY) {
        left = getHorizontalPosition(start, usePrimaryDirection = true)
        right = left
    }
    return Rect(x + left, top, x + right, bottom)
}

private fun TextLayoutInput.hasSimpleAdvances(start: Int, end: Int, checkCancellation: () -> Unit): Boolean {
    if (layoutDirection != LayoutDirection.Ltr || placeholders.isNotEmpty() ||
        style.textDirection == TextDirection.Rtl || style.letterSpacing.value < 0f || style.textGeometricTransform != null
    ) return false
    // 只对独立单行扩展中西混排，避免前一行的双向控制符影响当前行的视觉次序。
    val isolated = start == 0 && end == text.length
    for (i in start until end) {
        checkCancellation()
        when (text[i]) {
            in '一'..'鿿', in '㐀'..'䶿', in '0'..'9', '，', '。', '、', '：', '；', '！', '？', '“', '”', '《', '》', '（', '）' -> Unit
            in 'A'..'Z', in 'a'..'z', ' ', '·', '〔', '〕' -> if (!isolated) return false
            else -> return false
        }
    }
    return text.spanStyles.none {
        it.start < end && it.end > start && (it.item.letterSpacing.value < 0f || it.item.textGeometricTransform != null)
    }
}

private fun InlineImage.placeholder(vertical: Boolean) = AnnotatedString.Range(
    Placeholder((if (vertical) image.size.height else outerWidth).sp,
        (if (vertical) image.size.width else outerHeight).sp, PlaceholderVerticalAlign.AboveBaseline),
    layoutOffset, layoutOffset + 1,
)

private fun inlinePlaceholders(images: List<InlineImage>, boxes: List<InlineBox>, vertical: Boolean) =
    (images.map { it.placeholder(vertical) } + boxes.map { box ->
        AnnotatedString.Range(Placeholder((if (vertical) box.outerHeight else box.outerWidth).sp,
            (if (vertical) box.outerWidth else box.outerHeight).sp, PlaceholderVerticalAlign.AboveBaseline),
            box.layoutOffset, box.layoutOffset + 1)
    }).sortedBy { it.start }

internal fun CssStyle.usedFontSize(xHeightRatio: Float? = null): Float {
    val adjust = fontSizeAdjust ?: return fontSize
    // 冻结引擎对零值和非法比例保留原字号，不扩展为零尺寸文字。
    if (!adjust.isFinite() || adjust <= 0f || fontSize <= 0f) return fontSize
    val ratio = xHeightRatio?.takeIf { it.isFinite() && it > 0f } ?: .5f
    return fontSize * adjust / ratio
}

/** 苹方简体的粗体和更粗字重共用半粗字形。只限制系统黑体替代时的字重，书内字体仍按原值选字。 */
private fun CssStyle.displayWeight(family: FontFamily): FontWeight {
    if (fontWeight > 600 && family == FontFamily.SansSerif) {
        val name = fontFamilies.firstOrNull()
        if (name.equals("PingFang SC", true) || name.equals("PingFangSC", true) ||
            name.equals("PingFang", true) || name == "苹方") return FontWeight.SemiBold
    }
    return FontWeight(fontWeight)
}

internal fun CssStyle.toSpanStyle(
    background: UInt?, family: FontFamily, usedFontSize: Float = fontSize,
    lines: Set<CssTextDecorationLine> = textDecorationLines,
) = SpanStyle(
    color = (glyphColor?.let { Color(it.toInt()) } ?: Color(0xff24211e)).let {
        if (visibility == dev.composeepub.demo.css.CssVisibility.Visible) it else it.copy(alpha = 0f)
    },
    background = if (visibility == dev.composeepub.demo.css.CssVisibility.Visible) {
        background?.let { Color(it.toInt()) } ?: Color.Unspecified
    } else Color.Transparent,
    fontSize = usedFontSize.sp,
    fontWeight = displayWeight(family),
    fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
    fontFamily = family,
    fontFeatureSettings = fontFeatureSettings(),
    letterSpacing = letterSpacing.sp,
    baselineShift = if (verticalAlign == CssVerticalAlign.Baseline && verticalAlignOffset == null) null else {
        BaselineShift(-verticalAlignShift(fontSize, lineHeight ?: fontSize) / usedFontSize)
    },
    textDecoration = lines.toComposeDecoration(),
    shadow = components.text.shadows.firstOrNull()?.takeIf { visibility == dev.composeepub.demo.css.CssVisibility.Visible }?.let {
        androidx.compose.ui.graphics.Shadow(Color(it.color.toInt()), Offset(it.x, it.y), it.blur)
    },
).let { span ->
    val fill = glyphFill
    if (fill?.gradient == null || visibility != dev.composeepub.demo.css.CssVisibility.Visible ||
        writingMode != CssWritingMode.HorizontalTb) span
    else span.copy(brush = ReaderTextGradient(fill.gradient, fill.scope), alpha = 1f)
}

private fun Set<CssTextDecorationLine>.toComposeDecoration(): TextDecoration? {
    val decorations = buildList<TextDecoration> {
        if (this@toComposeDecoration.contains(CssTextDecorationLine.Underline)) add(TextDecoration.Underline)
        if (this@toComposeDecoration.contains(CssTextDecorationLine.LineThrough)) add(TextDecoration.LineThrough)
        if (this@toComposeDecoration.contains(CssTextDecorationLine.Overline)) add(TextDecoration.Underline)
    }
    return decorations.takeIf { it.isNotEmpty() }?.let { TextDecoration.combine(it) }
}

private fun CssStyle.toTextStyle(width: Float, family: FontFamily, usedFontSize: Float = fontSize) = TextStyle(
    fontSize = usedFontSize.sp,
    fontWeight = displayWeight(family),
    fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
    fontFamily = family,
    fontFeatureSettings = fontFeatureSettings(),
    letterSpacing = letterSpacing.sp,
    // 零字号不能按字号折算原生行高倍率，行盒由文字度量阶段合成。
    lineHeight = lineHeight?.takeIf { usedFontSize > 0f }?.sp ?: TextUnit.Unspecified,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    textIndent = TextIndent(firstLine = textIndentLength.resolve(width).sp, restLine = 0.sp),
    textAlign = when (textAlign) {
        CssTextAlign.Start -> TextAlign.Start
        CssTextAlign.End -> TextAlign.End
        CssTextAlign.Left -> TextAlign.Left
        CssTextAlign.Right -> TextAlign.Right
        CssTextAlign.Center -> TextAlign.Center
        CssTextAlign.Justify -> TextAlign.Justify
    },
    textDirection = if (direction == CssDirection.Rtl) TextDirection.Rtl else TextDirection.Ltr,
    // 保留原生塑形的小数字符 advance，测量结果继续直接用于页面绘制。
    textMotion = TextMotion.Animated,
)

/** 特性先按冻结优先级合并；空串在 Compose 中显式清除父样式的特性。 */
internal fun CssStyle.fontFeatureSettings(forEmphasis: Boolean = false): String {
    if (!forEmphasis && fontVariantCaps == CssFontVariantCaps.Normal &&
        fontVariantLigatures != CssFontVariantLigatures.None && fontKerning != CssFontKerning.None &&
        fontFeatureSettings.isEmpty()) return ""
    return mergedFontFeatures(forEmphasis)
}

private fun CssStyle.mergedFontFeatures(forEmphasis: Boolean): String = buildMap<String, Long> {
    when (fontVariantCaps) {
        CssFontVariantCaps.Normal -> Unit
        CssFontVariantCaps.SmallCaps -> put("smcp", 1L)
        CssFontVariantCaps.AllSmallCaps -> { put("smcp", 1L); put("c2sc", 1L) }
        CssFontVariantCaps.PetiteCaps -> put("pcap", 1L)
        CssFontVariantCaps.AllPetiteCaps -> { put("pcap", 1L); put("c2pc", 1L) }
        CssFontVariantCaps.Unicase -> put("unic", 1L)
        CssFontVariantCaps.TitlingCaps -> put("titl", 1L)
    }
    if (fontVariantLigatures == CssFontVariantLigatures.None) { put("liga", 0L); put("clig", 0L) }
    if (fontKerning == CssFontKerning.None) put("kern", 0L)
    fontFeatureSettings.forEach { put(it.tag, it.value) }
    if (forEmphasis) put("ruby", 1L)
}.entries.joinToString(", ") { (tag, value) ->
    // Skiko 以逗号和空格切词；私用区字符的低八位保留原始标签字节。
    val encoded = tag.replace(',', '\uE02C').replace(' ', '\uE020')
    // Flutter release 的 ByteData.setInt32 只把作者整数的低 32 位传给原生。
    val nativeValue = value.toInt()
    if (nativeValue == 1) encoded else "$encoded $nativeValue"
}

private fun CssStyle.alignmentFraction(rtl: Boolean): Float = when (textAlign) {
    CssTextAlign.Left -> 0f
    CssTextAlign.Right -> 1f
    CssTextAlign.Center -> 0.5f
    CssTextAlign.End -> if (rtl) 0f else 1f
    CssTextAlign.Start, CssTextAlign.Justify -> if (rtl) 1f else 0f
}

internal fun List<String>.composeFamily(): FontFamily = firstNotNullOfOrNull { name ->
    when (name.lowercase()) {
        "serif", "dk-serif", "dk-songti", "dk-fangsong", "dk-xiaobiaosong" -> FontFamily.Serif
        "sans-serif", "system-ui", "dk-heiti", "dk-xiheiti" -> FontFamily.SansSerif
        "monospace", "dk-code" -> FontFamily.Monospace
        "cursive" -> FontFamily.Cursive
        else -> null
    }
} ?: FontFamily.Default

private fun paragraphWidthPixels(width: Float): Int {
    if (width <= 1f) return 1
    val upper = ceil(width)
    return if (upper.toBits() - width.toBits() == 1) upper.toInt() else width.toInt()
}
