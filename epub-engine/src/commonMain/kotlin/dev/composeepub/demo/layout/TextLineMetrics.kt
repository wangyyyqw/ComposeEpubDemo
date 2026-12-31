package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.MultiParagraphIntrinsics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssVerticalAlign
import dev.composeepub.demo.css.CssWritingMode
import kotlin.math.floor
import kotlin.math.roundToInt

internal data class LineBox(
    val ascent: Float,
    val height: Float,
    val trimTop: Float = 0f,
    /** 只在本次构流内求值，跨页试排与回退复用同一份页尾度量。 */
    val bottomEdge: Lazy<Float>? = null,
    val trimMargin: Boolean = false,
    val contentAscent: Float = 0f,
    val contentDescent: Float = 0f,
    val paintBaseline: LinePaintBaseline? = null,
    val mixedMetrics: Boolean = false,
)

/** 先在设备坐标中分别取整字体上下沿，再把行距的余数留到基线下方。 */
internal data class LinePaintBaseline(
    private val height: Float, private val ascent: Float, private val descent: Float,
    private val logicalAscent: Int,
) {
    private val unit = offsetPx(1f)

    /** 页首裁掉行距后以首行作参照，避免同字体相邻行的间距随密度改变。 */
    fun shiftPx(density: Float, first: LinePaintBaseline?): Float = when {
        first == this -> 0f
        density == 1f -> unit - (first?.unit ?: 0f)
        else -> offsetPx(density) - (first?.offsetPx(density) ?: 0f)
    }

    private fun offsetPx(density: Float): Float =
        inlineAscentPx(height, ascent, descent, density) - logicalAscent * density
}

private fun inlineAscentPx(height: Float, ascent: Float, descent: Float, density: Float): Float =
    floor((height * density + (ascent * density).roundToInt() - (descent * density).roundToInt()) / 2f)

/** 原生行高和基线上沿分别取整，文字与装饰共用同一条栅格基线。 */
internal fun Rect.glyphBaselineShift(ascent: Float, adjustment: Float = 0f): Float {
    val heightDelta = height.roundToInt() - height
    val ascentDelta = ascent.roundToInt() - ascent
    if (heightDelta == 0f && ascentDelta == 0f) return 0f
    return heightDelta + adjustment - ascentDelta
}

/** 只有已提升为整纸背景的真实 body 可以忽略背景；其他装饰条件不变。 */
internal fun CssStyle.allowsTextEdgeTrim(ignoreBackground: Boolean = false): Boolean =
    writingMode == CssWritingMode.HorizontalTb && height == null &&
        (ignoreBackground || (backgroundColor?.shr(24) ?: 0u) == 0u) &&
        padding.top.value == 0f && padding.bottom.value == 0f &&
        display != CssDisplay.ListItem && display != CssDisplay.Table && display != CssDisplay.Flex && display != CssDisplay.Grid

/** 仅在本次章节构流内复用。键包含实际字串、跨度和字体，禁止用字号推测回退字体范围。 */
internal class ChapterTextMetrics(val devicePixelRatio: Float = 1f, val projectRuns: Boolean = false) {
    private data class Key(val text: AnnotatedString, val style: TextStyle, val direction: LayoutDirection,
                           val familyProbe: Boolean = false)
    private data class LineMetrics(
        val height: Float, val extents: FontExtents?, val resolver: FontFamily.Resolver, val fonts: MultiParagraphIntrinsics,
    )
    private val cache = linkedMapOf<Key, NaturalFontExtents>()
    private val measured = linkedMapOf<Key, LineMetrics>()

    fun natural(text: AnnotatedString, style: TextStyle, direction: LayoutDirection, familyProbe: Boolean = false,
                measure: () -> NaturalFontExtents): NaturalFontExtents {
        if (text.length > 128 || text.spanStyles.size > 8) return measure()
        val key = Key(text, style, direction, familyProbe)
        cache[key]?.let { return it }
        val result = measure()
        if (cache.size == 256) cache.remove(cache.keys.first())
        cache[key] = result
        return result
    }

    /** 显式行高复用完整字串的原生上下沿，异步字体换面后继续测量。 */
    fun leading(text: AnnotatedString, style: TextStyle, source: TextLayoutInput,
        measure: () -> TextLayoutResult): FontExtents =
        checkNotNull(lineMetrics(text, style, source, true, measure).extents)

    fun trimHeight(text: AnnotatedString, style: TextStyle, source: TextLayoutInput,
        measure: () -> TextLayoutResult): Float = lineMetrics(text, style, source, false, measure).height

    /** 页尾裁边与显式行高共用章内上限。仅裁边时不查询原生光标。 */
    private fun lineMetrics(text: AnnotatedString, style: TextStyle, source: TextLayoutInput,
        needCursor: Boolean, measure: () -> TextLayoutResult): LineMetrics {
        val key = if (text.length <= 128 && text.spanStyles.size <= 8) Key(text, style, source.layoutDirection) else null
        val resolver = source.fontFamilyResolver
        if (key != null) {
            measured.remove(key)?.let {
                if (it.resolver === resolver && (!needCursor || it.extents != null) &&
                    !it.fonts.hasStaleResolvedFonts) {
                    measured[key] = it
                    return it
                }
            }
        }
        val layout = measure()
        val extents = if (needCursor) {
            val bounds = layout.getCursorRect(0)
            FontExtents(layout.firstBaseline - bounds.top, bounds.bottom - layout.firstBaseline)
        } else null
        val result = LineMetrics(layout.multiParagraph.height, extents, resolver, layout.multiParagraph.intrinsics)
        if (key != null && layout.layoutInput.fontFamilyResolver === resolver) {
            if (measured.size == 16) measured.remove(measured.keys.first())
            measured[key] = result
        }
        return result
    }

    fun trimmedTextHeight(text: AnnotatedString, input: TextLayoutInput, measurer: TextMeasurer): Float {
        val style = input.style.copy(
            textIndent = TextIndent.None, textAlign = TextAlign.Start,
            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
        )
        return trimHeight(text, style, input) {
            withTextStyleCache { measurer.measure(
                text = text, style = style, overflow = TextOverflow.Visible, softWrap = false,
                layoutDirection = input.layoutDirection, density = cssDensity,
            ) }
        }
    }
}

internal class TextLineMetrics(
    private val measurer: TextMeasurer,
    layout: TextLayoutResult,
    private val css: CssStyle,
    private val trimTextEdges: Boolean,
    private val checkCancellation: () -> Unit = {},
    private val measuredMap: Utf16TextMap? = null,
    private val metrics: ChapterTextMetrics = ChapterTextMetrics(),
    private val fontSample: (SpanStyle, CharSequence?) -> String = { _, _ -> "x" },
) {
    private val input = layout.layoutInput
    private val text = (if (css.float == CssFloat.None) input.text else input.text.floatMetricText()).unshifted()
    private val naturalStyle = input.style.copy(
        lineHeight = TextUnit.Unspecified, textIndent = TextIndent.None, textAlign = TextAlign.Start,
    )
    private val baseFont = naturalStyle.toSpanStyle()
    private val strutSample by lazy { AnnotatedString(fontSample(baseFont, text.text)) }
    private class Strut(val extents: FontExtents, val baseline: LinePaintBaseline?)

    private val strutFont by lazy { natural(strutSample) }
    private val strut by lazy {
        val sample = strutSample
        val font = strutFont
        val extents = leading(sample, css.lineHeight, font)
        val baseline = css.lineHeight?.let { LinePaintBaseline(it, font.ascent, font.descent, extents.ascent.roundToInt()) }
        Strut(extents, baseline)
    }
    private val mixedStrut by lazy {
        strutFont.inlineHeight(checkNotNull(css.lineHeight), metrics.devicePixelRatio)
    }
    private val familyStrut by lazy {
        natural(strutSample, familyProbe = true).inlineHeight(checkNotNull(css.lineHeight), 1f)
    }

    private fun sample(font: SpanStyle, actual: CharSequence? = text.text): AnnotatedString =
        AnnotatedString(fontSample(baseFont.merge(font), actual), font)

    /** 只取选中基文自身的自然框；不混入段落 strut、其他大字号或作者行高。 */
    fun contentExtents(start: Int, end: Int, runs: List<AnnotatedString.Range<InlineStyle>>): NaturalFontExtents? {
        var result: FontExtents? = null
        for (run in runs) {
            checkCancellation()
            val from = maxOf(start, run.start)
            val until = minOf(end, run.end)
            if (from >= until || run.item.isImage) continue
            val fragment = sourceText(from, until)
            if (fragment.isEmpty()) continue
            val raw = natural(fragment).shifted(run.item.baselineOffset)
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
        val hasInlineBox = images.isNotEmpty() || boxes.isNotEmpty()
        val mix = metricMix(runs, start, end)
        val mixed = mix != null
        val base = when (mix) {
            MetricMix.Size -> mixedStrut
            MetricMix.Family -> familyStrut
            MetricMix.NativeFamily, null -> strut.extents
        }
        var used = base
        var shifted: FontExtents? = null
        var content = FontExtents(0f, 0f)
        val lineText = if (trimTextEdges && !hasRuby) sourceText(start, end) else null
        var canTrim = lineText != null && !lineText.hasStringAnnotations(INLINE_INSET, 0, lineText.length) &&
            lineText.text.any { it != '\uFFFC' && !it.isWhitespace() }
        for (run in runs) {
            val from = maxOf(start, run.start)
            val until = minOf(end, run.end)
            if (from >= until || run.item.isImage) continue
            val fragment = if (from == start && until == end && lineText != null) lineText else sourceText(from, until)
            if (fragment.isEmpty()) continue
            val raw = natural(fragment)
            val offset = run.item.baselineOffset
            val box = runBox(run.item, fragment, raw, base, mix)
            content = content.merge(raw.shifted(offset))
            if (box !== base) used = used.merge(box)
            if (offset != 0f) {
                val moved = box.shifted(offset)
                shifted = shifted?.merge(moved) ?: moved
            }
            canTrim = canTrim && run.item.trimTextEdges
        }
        // normal 需要合并回退字体的上下沿。显式行高已由段落和各个跨度提供。
        val baseHeight = when {
            // 同字号换族先合并真实基线两侧的范围，再按整行取整并恢复接近的 CSS 小数行高。
            mix == MetricMix.NativeFamily -> used.height(css.lineHeight)
            mixed -> used.ascent + used.descent
            hasInlineBox && css.lineHeight == null -> maxOf(used.height(null), natural(inlineText(start, end)).height(null))
            else -> used.height(css.lineHeight)
        }
        if (hasInlineBox || shifted != null) used = FontExtents(used.ascent, baseHeight - used.ascent)
        if (shifted != null) used = used.merge(shifted)
        val textHeight = if (shifted == null) baseHeight else used.ascent + used.descent
        var height = textHeight.coerceAtLeast(1f)
        var ascent = used.ascent
        if (hasInlineBox) {
            val objects = InlineExtents(used, content)
            for (image in images) {
                val alignment = image.item.alignment
                objects.mergeWrappers(alignment.wrapper)
                objects.add(alignment.align, image.item.layoutOffset, image.height, alignment.ascent(image.height))
            }
            for (box in boxes) {
                objects.mergeWrappers(box.alignment.wrapper)
                objects.add(box.alignment.align, box.layoutOffset, box.outerHeight, box.ascent)
            }
            canTrim = canTrim && boxes.isEmpty() && !objects.hasEdge
            height = maxOf(height, objects.height)
            ascent = objects.ascent
            content = objects.content
        }
        return LineBox(
            ascent, height,
            if (canTrim) (ascent - content.ascent).coerceAtLeast(0f) else 0f,
            if (canTrim && images.isNotEmpty()) imageBottom(checkNotNull(lineText), ascent, height, images) else null,
            canTrim,
            content.ascent,
            content.descent,
            // 混排、注音、行内盒和位移已经在上面合成了独立基线。
            if (!mixed && used === base && !hasRuby && css.writingMode == CssWritingMode.HorizontalTb &&
                height == css.lineHeight
            ) strut.baseline else null,
            mixedMetrics = mixed,
        )
    }

    private enum class MetricMix { Size, Family, NativeFamily }

    private fun metricMix(runs: List<AnnotatedString.Range<InlineStyle>>, start: Int, end: Int): MetricMix? {
        if (css.lineHeight == null || css.writingMode != CssWritingMode.HorizontalTb) return null
        // 表格将下一块的分隔字体并入上一行，格根与分隔符必须共用原生度量。
        if (css.display == CssDisplay.TableCell || css.display == CssDisplay.TableCaption) return null
        var mix: MetricMix? = null
        for (run in runs) {
            val item = run.item
            if (run.start >= end || run.end <= start || item.isImage || item.lineHeight == null) continue
            if (item.computedFontSize != css.fontSize || item.lineHeight != css.lineHeight) return MetricMix.Size
            if (item.changesFamily()) mix = MetricMix.Family
        }
        if (mix == MetricMix.Family && metrics.projectRuns && !strutFont.shaped) return MetricMix.NativeFamily
        return mix
    }

    private fun InlineStyle.changesFamily(): Boolean = span.fontFamily != null && span.fontFamily != baseFont.fontFamily &&
        spacingCss != null && spacingCss.fontFamilies != css.fontFamilies

    /** 同一行按字号和实际使用的字族选择基线度量。 */
    private fun runBox(
        item: InlineStyle, fragment: AnnotatedString, raw: FontExtents, base: FontExtents, mix: MetricMix?,
    ): FontExtents {
        if (css.lineHeight != null && item.spacingCss?.sameLineFont(css) == true) return base
        if (mix == null || mix == MetricMix.NativeFamily || item.lineHeight == null) return leading(fragment, item.lineHeight, raw)
        // 同行有其他字号时，换族的正文仍按实际字形度量，避免用首选字体的拉丁字母代替回退汉字。
        if (mix == MetricMix.Size && metrics.projectRuns && item.computedFontSize == css.fontSize && item.changesFamily()) {
            return raw.inlineHeight(item.lineHeight, metrics.devicePixelRatio)
        }
        val font = if (item.baselineOffset == 0f) item.span else item.span.copy(baselineShift = null)
        // 同字号换族时，两个字体各自按 CSS 像素分配行距，再合并基线两侧的最大值。
        val familyProbe = mix == MetricMix.Family
        return natural(sample(font, fragment.text), familyProbe)
            .inlineHeight(item.lineHeight, if (familyProbe) 1f else metrics.devicePixelRatio)
    }

    fun inlineBackgroundRuns(
        styles: List<AnnotatedString.Range<InlineStyle>>, start: Int, end: Int, ascent: Float,
    ): List<InlineBackgroundRun> {
        fun run(owner: InlineBackgroundStyle, from: Int, until: Int): InlineBackgroundRun {
            val font = natural(sample(owner.font))
            return InlineBackgroundRun(owner.css, maxOf(start, from) - start, minOf(end, until) - start,
                from >= start, until <= end, owner.offset, ascent, font.ascent, font.descent)
        }
        if (styles.size == 1) {
            val range = styles.first()
            val owner = range.item.backgroundBoxStyle ?: return emptyList()
            if (owner.outer == null) return listOf(run(owner, range.start, range.end))
        } else if (styles.none { it.item.backgroundBoxStyle != null }) return emptyList()
        val runs = linkedMapOf<InlineBackgroundStyle, InlineBackgroundRun>()
        fun include(owner: InlineBackgroundStyle, from: Int, until: Int) {
            owner.outer?.let { include(it, from, until) }
            val previous = runs[owner]
            runs[owner] = previous?.copy(until = minOf(end, until) - start, last = until <= end)
                ?: run(owner, from, until)
        }
        for (range in styles) range.item.backgroundBoxStyle?.let { include(it, range.start, range.end) }
        return runs.values.toList()
    }

    /** 行和跨度仍是计划坐标；字体只测原显示片段，禁止把插入 ZWSP 的回退指标算入正文。 */
    private fun InlineExtents.mergeWrappers(wrapper: InlineWrapper?) {
        var current = wrapper
        while (current != null) {
            val probe = sample(current.font)
            val metrics = natural(probe)
            include(metrics.withLeading(current.lineHeight).shifted(current.offset))
            current = current.outer
        }
    }

    private fun sourceText(start: Int, end: Int): AnnotatedString = text.subSequence(
        measuredMap?.sourceAt(start) ?: start, measuredMap?.sourceAt(end) ?: end,
    )

    /** 外部盒占位按段落样式塑形；盒内上标和字号不能再次扩展占位文字。 */
    private fun inlineText(start: Int, end: Int): AnnotatedString {
        val result = AnnotatedString.Builder()
        var cursor = start
        for (placeholder in input.placeholders) {
            if (placeholder.start < start || placeholder.start >= end) continue
            checkCancellation()
            result.append(text.subSequence(cursor, placeholder.start))
            // 段落 strut 取正文字体度量；U+FFFC 的缺字回退会带入无关字体上下沿，撑高行盒。
            result.append(strutSample)
            cursor = placeholder.end
        }
        result.append(text.subSequence(cursor, end))
        return result.toAnnotatedString()
    }

    /** 图片行的原生文字下限改变后，页尾额度仍须以完整文字总高和真实图片下沿限制。 */
    private fun imageBottom(
        text: AnnotatedString, ascent: Float, height: Float, images: List<MeasuredInlineImage>,
    ): Lazy<Float> = lazy(LazyThreadSafetyMode.NONE) {
        val naturalAscent = natural(text).ascent
        checkCancellation()
        val trimmedHeight = metrics.trimmedTextHeight(text, input, measurer)
        checkCancellation()
        // 只读取原生总高；正式基线不变，真实外部盒的小数 descent 不参与文字取整。
        var bottom = (height - ascent - (trimmedHeight - naturalAscent)).coerceAtLeast(0f)
        for (image in images) {
            checkCancellation()
            val descent = image.height - image.item.alignment.ascent(image.height)
            bottom = minOf(bottom, (height - ascent - descent).coerceAtLeast(0f))
        }
        bottom
    }

    private fun natural(text: AnnotatedString, familyProbe: Boolean = false): FontExtents {
        checkCancellation()
        val raw = metrics.natural(text, naturalStyle, input.layoutDirection, familyProbe) measure@{
            // Android 可以直接取得同质文本片段的真实回退字体范围，无需先建立一次无换行段落。
            val probe = TextLayoutInput(text, naturalStyle, emptyList(), Int.MAX_VALUE, false, TextOverflow.Visible,
                cssDensity, input.layoutDirection, input.fontFamilyResolver, Constraints())
            platformNaturalFontExtents(probe, familyProbe)?.let { return@measure it.copy(shaped = true) }
            val layout = withTextStyleCache { measurer.measure(
                text = text, style = naturalStyle, overflow = TextOverflow.Visible, softWrap = false,
                layoutDirection = input.layoutDirection, density = cssDensity,
            ) }
            checkCancellation()
            layout.cursorFontExtents()
        }
        checkCancellation()
        return FontExtents(raw.ascent, raw.descent, raw.shaped)
    }

    private fun leading(
        text: AnnotatedString,
        lineHeight: Float?,
        raw: FontExtents = natural(text),
    ): FontExtents {
        if (lineHeight == null || naturalStyle.fontSize.value == 0f) return raw
        // 平台已按同一字串完成自然塑形，行距不影响字体选择，直接在原始范围上分配。
        if (raw.shaped) return raw.withLeading(lineHeight)
        checkCancellation()
        // 同一完整 run 的公开光标保留原生逐字体 leading 合并，不能先合并自然上下沿。
        val style = naturalStyle.copy(lineHeight = lineHeight.sp)
        val extents = metrics.leading(text, style, input) {
            withTextStyleCache { measurer.measure(
                text = text, style = style, overflow = TextOverflow.Visible, softWrap = false,
                layoutDirection = input.layoutDirection, density = cssDensity,
            ) }.also { checkCancellation() }
        }
        checkCancellation()
        return extents
    }
}

/** 原生绘制保留位移，度量时先移除，合成行盒时只移动一次带行距的文字框。 */
private fun AnnotatedString.unshifted(): AnnotatedString {
    if (spanStyles.none { (it.item.baselineShift?.multiplier ?: 0f) != 0f }) return this
    return mapAnnotations { range ->
        val style = range.item as? SpanStyle
        if (style?.baselineShift == null) range else
            AnnotatedString.Range(style.copy(baselineShift = null), range.start, range.end, range.tag)
    }
}

internal fun TextLayoutResult.naturalFontExtents(): NaturalFontExtents {
    platformNaturalFontExtents(layoutInput)?.let { return it.copy(shaped = true) }
    return cursorFontExtents()
}

private fun TextLayoutResult.cursorFontExtents(): NaturalFontExtents {
    // 不支持的平台或跨度继续使用同一排版结果；Android 光标高度本身为整数。
    val bounds = getCursorRect(0)
    return NaturalFontExtents(firstBaseline - bounds.top, bounds.bottom - firstBaseline)
}

/** 先合并基线对齐的外边距盒。最高的贴边盒决定多出的空间放在哪一侧，同高时按原文顺序。 */
private class InlineExtents(private var used: FontExtents, var content: FontExtents) {
    private var edgeHeight = 0f
    private var edgeOffset = Int.MAX_VALUE
    private var bottom = false

    val hasEdge: Boolean get() = edgeOffset != Int.MAX_VALUE
    val height: Float get() = maxOf(used.ascent + used.descent, edgeHeight)
    val ascent: Float get() = if (bottom) maxOf(used.ascent, edgeHeight - used.descent) else used.ascent

    fun add(align: CssVerticalAlign, offset: Int, height: Float, ascent: Float) {
        if (align == CssVerticalAlign.Top || align == CssVerticalAlign.Bottom) {
            if (height > edgeHeight || height == edgeHeight && offset < edgeOffset) {
                edgeHeight = height
                edgeOffset = offset
                bottom = align == CssVerticalAlign.Bottom
            }
        } else {
            include(FontExtents(ascent, height - ascent))
        }
    }

    fun include(extents: FontExtents) {
        used = used.merge(extents)
        content = content.merge(extents)
    }
}

internal data class FontExtents(val ascent: Float, val descent: Float, val shaped: Boolean = false) {
    fun shifted(offset: Float) = if (offset == 0f) this else FontExtents(ascent - offset, descent + offset)

    fun merge(other: FontExtents): FontExtents = FontExtents(maxOf(ascent, other.ascent), maxOf(descent, other.descent))

    // normal 与冻结引擎一致：两侧各自取整；自然 baseline 仍保留原始小数。
    fun height(lineHeight: Float?): Float = if (lineHeight == null) {
        (ascent.roundToInt() + descent.roundToInt()).toFloat()
    } else {
        val measured = (ascent + descent).roundToInt().toFloat()
        // 与冻结产品相同：只把接近作者行高的原生取整还原为小数；fallback 扩展仍保留。
        if (measured in (lineHeight - .6f)..(lineHeight + .6f)) lineHeight else measured
    }

    // 混排先对各自的字体上下沿取整，上半行距向下取整，剩余量全部留在基线下方。
    fun inlineHeight(height: Float, density: Float): FontExtents {
        val above = inlineAscentPx(height, ascent, descent, density) / density
        return FontExtents(above, height - above)
    }

    fun withLeading(lineHeight: Float?): FontExtents {
        if (lineHeight == null) return this
        val halfLeading = (lineHeight - ascent - descent) / 2f
        return FontExtents(ascent + halfLeading, descent + halfLeading)
    }
}
