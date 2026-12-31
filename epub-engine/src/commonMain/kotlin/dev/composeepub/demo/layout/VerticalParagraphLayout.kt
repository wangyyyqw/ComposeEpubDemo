package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssRubyPosition
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextCombineUpright
import dev.composeepub.demo.css.CssTextOrientation

/** 准备事件临时持有；重新测量只产生新列，不改已交付页面，也不把测量器放入页缓存。 */
internal class MeasuredVerticalParagraph(
    private val paragraph: InlineParagraph,
    private val style: CssStyle,
    val box: FlowBox,
    private val vertical: VerticalParagraphLayout,
    val pageColumnLength: Float? = null,
    private val measureLines: (Float) -> Pair<InlineParagraph, List<MeasuredLine>>,
) {
    val usesReaderStyle get() = style.usesReaderStyle
    val minimumColumnLength get() =
        if (style.width == null && style.display != CssDisplay.InlineBlock) style.fontSize * 3f else 1f
    val sourceText get() = paragraph.sourceText
    val firstOffset get() = paragraph.firstOffset
    val endOffset get() = firstOffset + sourceText.length
    val writingMode get() = style.writingMode
    // 整章竖排直接按版心高度断列，避免先按宽度断行再重排丢失注音。
    private val initial: InlineParagraph
    val initialColumns: List<MeasuredLine>

    init {
        val length = pageColumnLength ?: columnLength(style.height?.let { box.height } ?: box.width)
        val (content, lines) = measureLines(length)
        val columns = vertical.apply(content, style, lines)
        // 横排断行会合并标点字距，英文逐字旋转也可能比整词宽。用实际字格超出的距离校正断点。
        val excess = if (pageColumnLength == null) 0f else columns.maxOfOrNull { it.line.rect.height - length } ?: 0f
        if (excess > .01f && length > excess && columns.any { it.line.verticalGlyphs.size > 1 }) {
            // 旋转的西文按单字度量，整词断行还可能忽略尾空格，至少退半个全角字格。
            val shorter = (length - maxOf(excess, style.fontSize / 2f)).coerceAtLeast(1f)
            val (adjusted, wrapped) = measureLines(shorter)
            initial = adjusted
            initialColumns = vertical.apply(adjusted, style, wrapped)
        } else {
            initial = content
            initialColumns = columns
        }
    }

    // 不在准备事件上懒持有第二组TLR；未含图片的列直接复用，图片列只投影几何。
    val publicationInitialColumns: List<MeasuredLine>
        get() = vertical.publicationImages(initial, style, initialColumns)

    fun measure(availableHeight: Float): List<MeasuredLine> {
        val declaredHeight = style.height?.let { box.height }
        val height = if (declaredHeight != null) {
            if (declaredHeight > 0f && declaredHeight <= availableHeight) declaredHeight else availableHeight
        } else minOf(box.height, availableHeight)
        val measured = measureLines(columnLength(height))
        return vertical.apply(measured.first, style, measured.second)
    }

    /** 冻结作者height以当页available解析，放不下才扣除块leading。 */
    fun publicationColumnLength(available: Float, leading: Float): Float {
        val declared = style.height?.resolve(available)
        return declared?.takeIf { it > 0f && it <= available } ?: (available - leading).coerceAtLeast(1f)
    }

    /** 已选好列长；仅屏蔽作者height，auto仍保留原3em下限。 */
    fun measurePublicationColumn(columnLength: Float): List<MeasuredLine> {
        val adjusted = style.copy(height = null)
        val (source, lines) = measureLines(columnLength.coerceAtLeast(minimumColumnLength))
        // 冻结 Flutter 的 _verticalChunk 不携带注音。只投影本次重排，保留原段落和初排列。
        val chunk = if (source.rubies.isEmpty()) source else source.copy(rubies = emptyList())
        return vertical.applyPublication(chunk, adjusted, lines)
    }

    // 冻结断行对 auto 正文保留 3em；作者列高、宽度和行内块保留请求值。
    private fun columnLength(requested: Float): Float = requested.coerceAtLeast(
        if (style.height == null) minimumColumnLength else 1f,
    )
}

/** 断行与来源由正式水平 TLR 提供；这里只将每条已断行结果转换为列和逐 scalar 绘制几何。 */
internal class VerticalParagraphLayout(
    private val measurer: TextMeasurer,
    private val checkCancellation: () -> Unit = {},
) {
    fun apply(paragraph: InlineParagraph, css: CssStyle, lines: List<MeasuredLine>): List<MeasuredLine> =
        apply(paragraph, css, lines, null)

    private fun apply(
        paragraph: InlineParagraph, css: CssStyle, lines: List<MeasuredLine>, orientation: CssTextOrientation?,
    ): List<MeasuredLine> {
        if (lines.isEmpty()) return emptyList()
        val width = columnWidth(paragraph, css, lines).coerceAtLeast(1f)
        return lines.map { line ->
            checkCancellation()
            VerticalColumnLayout(measurer, paragraph, css, line, checkCancellation, orientation).measure(width)
        }
    }

    fun applyPublication(paragraph: InlineParagraph, css: CssStyle, lines: List<MeasuredLine>): List<MeasuredLine> =
        publicationImages(paragraph, css, apply(paragraph, css, lines))

    fun publicationImages(paragraph: InlineParagraph, css: CssStyle, initial: List<MeasuredLine>): List<MeasuredLine> {
        // 固定正式入口用段落方向决定逐字度量；字号、字重和间距仍取原行内样式。
        val columns = if (paragraph.styles.any { checkCancellation(); it.item.textOrientation != css.textOrientation }) {
            apply(paragraph, css, initial, css.textOrientation)
        } else initial
        if (paragraph.images.isEmpty() || columns.isEmpty()) return columns
        val input = columns.first().line.textLayout.layoutInput
        val advance = if (css.textOrientation == CssTextOrientation.Upright) css.fontSize else {
            // 正式TextPainter沿用系统逐字回退；不能把测试绑定的禁回退行为带入产品。
            withTextStyleCache { measurer.measure(
                AnnotatedString("\uFFFC"), style = input.style.copy(lineHeight = TextUnit.Unspecified,
                    textIndent = TextIndent.None, textAlign = TextAlign.Left,
                    letterSpacing = 0.sp, textDecoration = TextDecoration.None),
                overflow = TextOverflow.Visible, softWrap = false, layoutDirection = input.layoutDirection,
                density = input.density, fontFamilyResolver = input.fontFamilyResolver,
                skipCache = true,
            ) }.verticalTextBounds().width
        }
        return columns.map { measured ->
            checkCancellation()
            val line = measured.line
            val images = paragraph.images.filter { it.layoutOffset in line.layoutStart until line.layoutEnd }
            if (images.isEmpty()) measured else projectPublicationImages(measured, images, advance)
        }
    }

    private fun projectPublicationImages(measured: MeasuredLine, images: List<InlineImage>, advance: Float): MeasuredLine {
        val line = measured.line
        fun shiftBefore(offset: Int): Float = images.indices.sumOf { index ->
            if (images[index].layoutOffset < offset) (advance - measured.images[index].rect.height).toDouble() else 0.0
        }.toFloat()
        val glyphs = line.verticalGlyphs.map { glyph ->
            val delta = Offset(0f, shiftBefore(glyph.layoutStart))
            if (delta == Offset.Zero) glyph else glyph.copy(rect = glyph.rect.translate(delta), origin = glyph.origin + delta)
        }
        val rubies = line.verticalRubies.map { ruby ->
            val bases = line.verticalGlyphs.filter { it.layoutStart >= ruby.baseStart && it.layoutEnd <= ruby.baseEnd }
            val delta = Offset(0f, (shiftBefore(bases.first().layoutStart) + shiftBefore(bases.last().layoutStart)) / 2f)
            if (delta == Offset.Zero) ruby else ruby.copy(glyphs = ruby.glyphs.map {
                it.copy(rect = it.rect.translate(delta), origin = it.origin + delta)
            })
        }
        return measured.copy(line = line.copy(
            rect = line.rect.copy(bottom = line.rect.bottom + shiftBefore(line.layoutEnd)),
            verticalGlyphs = glyphs, verticalRubies = rubies,
        ), images = measured.images.mapIndexed { index, image ->
            image.withGeometry(rect = image.rect.translate(0f, shiftBefore(images[index].layoutOffset)))
        })
    }

    private fun columnWidth(paragraph: InlineParagraph, css: CssStyle, lines: List<MeasuredLine>): Float {
        val measured = lines.maxOf { checkCancellation(); it.box.height }
        var width = css.lineHeight ?: return measured
        for (run in paragraph.styles) {
            checkCancellation()
            if (run.item.isImage || (run.start until run.end).none {
                checkCancellation(); paragraph.text.text[it] != '\n'
            }) continue
            val lineHeight = run.item.lineHeight ?: return measured
            width = maxOf(width, lineHeight)
        }
        // 横排合并基线会放大小数行高；竖排明确行高直接给列宽，normal 仍用真实测量盒。
        for (line in lines) for (image in line.images) {
            checkCancellation()
            width = maxOf(width, image.rect.width)
        }
        return width
    }
}

private data class VerticalPiece(val advance: Float, val glyph: ReaderVerticalGlyph? = null, val image: ReaderImage? = null)

private class VerticalColumnLayout(
    private val measurer: TextMeasurer,
    private val paragraph: InlineParagraph,
    private val css: CssStyle,
    private val measured: MeasuredLine,
    private val checkCancellation: () -> Unit,
    private val orientation: CssTextOrientation?,
) {
    private val input = measured.line.textLayout.layoutInput
    private val text = paragraph.text.text
    private val decorationRootPaint = paragraph.rootDecorationPaint ?: ReaderPaintStyle(css.color ?: 0xFF24211Eu,
        css.backgroundColor, css.hasExplicitTextColor)
    private var styleIndex = 0
    private var imageIndex = 0
    private val defaultStyle = InlineStyle(input.style.toSpanStyle(), css.lineHeight,
        textOrientation = css.textOrientation, textCombineUpright = css.textCombineUpright,
        computedFontSize = css.fontSize)

    fun measure(width: Float): MeasuredLine {
        var y = 0f
        val glyphs = mutableListOf<ReaderVerticalGlyph>()
        val images = mutableListOf<ReaderImage>()
        for (piece in pieces()) {
            checkCancellation()
            val cell = Rect(0f, y, width, y + piece.advance)
            piece.glyph?.let { glyphs += it.inCell(cell) }
            piece.image?.let { image ->
                val left = (width - image.rect.width) / 2f
                images += image.withGeometry(rect = Rect(left, y, left + image.rect.width, y + image.rect.height))
            }
            y += piece.advance
        }
        measured.line.hyphenTail?.let { tail ->
            // 冻结列长用根 U+2010 advance，正式画布却旋转 ASCII '-'；不替真源统一字形。
            val source = tail.layout.layoutInput.text
            val builder = AnnotatedString.Builder("-")
            source.spanStyles.forEach { builder.addStyle(SpanStyle(color = it.item.color), 0, 1) }
            source.getStringAnnotations(0, source.length).forEach {
                builder.addStringAnnotation(it.tag, it.item, 0, 1)
            }
            val layout = measureText(builder.toAnnotatedString(), defaultStyle)
            val end = measured.line.layoutEnd
            val glyph = ReaderVerticalGlyph(end, end, Rect.Zero, layout, Offset.Zero, 90f)
            glyphs += glyph.inCell(Rect(0f, y, width, y + tail.advance))
            y += tail.advance
        }
        val line = measured.line.copy(
            rect = Rect(0f, 0f, width, y), baseline = 0f, layoutOrigin = Offset.Zero,
            writingMode = css.writingMode, verticalGlyphs = glyphs.toList(),
        )
        return measured.copy(line = line.copy(verticalRubies = rubies(line)), images = images)
    }

    private fun pieces(): List<VerticalPiece> = buildList {
        var offset = measured.line.layoutStart
        val end = measured.line.layoutEnd - if (measured.line.hardBreak) 1 else 0
        while (offset < end) {
            checkCancellation()
            if (text[offset] == '\u200B' && paragraph.layoutMap?.let { it.sourceAt(offset) == it.sourceAt(offset + 1) } == true) {
                // 原生软点零 advance；竖排逐字绘制也不能将它扩成一个 em。
                offset++
            } else if (text[offset] == '\uFFFC') {
                val image = measured.images[imageIndex++]
                add(VerticalPiece(image.rect.height, image = image))
                offset++
            } else {
                val style = styleAt(offset)
                val until = combinedEnd(offset, end, style)
                val glyph = glyph(offset, until, style)
                add(VerticalPiece(glyph.rect.height, glyph))
                offset = until
            }
        }
    }


    private fun styleAt(offset: Int): InlineStyle {
        val ranges = paragraph.styles
        while (styleIndex < ranges.size && ranges[styleIndex].end <= offset) {
            checkCancellation()
            styleIndex++
        }
        return ranges.getOrNull(styleIndex)?.takeIf { it.start <= offset }?.item ?: defaultStyle
    }

    private fun combinedEnd(start: Int, end: Int, style: InlineStyle): Int {
        if (style.textCombineUpright == CssTextCombineUpright.None || text[start] !in '0'..'9') return text.scalarEnd(start)
        var until = start + 1
        while (until < minOf(end, start + 4) && text[until] in '0'..'9') {
            checkCancellation()
            val next = paragraph.styles.firstOrNull { until >= it.start && until < it.end }?.item ?: defaultStyle
            if (next.textCombineUpright != style.textCombineUpright || next.textOrientation != style.textOrientation) break
            until++
        }
        return until
    }

    private fun glyph(start: Int, end: Int, style: InlineStyle): ReaderVerticalGlyph {
        val combined = end - start > 1 && text[start] in '0'..'9'
        val upright = combined || (orientation ?: style.textOrientation).uprightAt(text, start)
        val verticalMark = upright && text[start] in VERTICAL_MARKS
        val layout = measureText(paragraph.text.subSequence(start, end), style, verticalMark)
        // 冻结正立字格和合并数字占原始 CSS 的一 em，绘制字号仍由 span 的 used 值控制。
        val size = style.computedFontSize ?: style.span.fontSize.takeUnless { it == TextUnit.Unspecified }?.value ?: css.fontSize
        val advance = ((if (upright) size else layout.verticalTextBounds().width) + extraLetterSpacing(style)).coerceAtLeast(0f)
        val source = style.spacingCss ?: css
        val decoration = if (source.textDecorationLines.isEmpty()) null else
            ReaderVerticalDecoration(source.textDecorationLines, source.textDecorationColor,
                decorationRootPaint, source.color ?: 0xFF24211Eu)
        return ReaderVerticalGlyph(start, end, Rect(0f, 0f, 0f, advance), layout, Offset.Zero,
            if (upright) 0f else 90f, combined = combined, decoration = style.span.textDecoration,
            emphasis = style.emphasis?.takeIf { receivesTextEmphasis(text, start, end) },
            decorationFontSize = style.computedFontSize ?: css.fontSize,
            decorationSource = decoration)
    }

    private fun measureText(text: AnnotatedString, run: InlineStyle, verticalMark: Boolean = false): TextLayoutResult {
        checkCancellation()
        val merged = input.style.merge(run.span)
        // 保留原字、来源与字体，只为正立标点请求字体自带的竖排字形。
        fun features(value: String?) = when {
            !verticalMark -> value
            value.isNullOrBlank() -> "vert"
            else -> "$value, vert"
        }
        val style = merged.copy(
            fontFeatureSettings = features(merged.fontFeatureSettings),
            // 单字画笔按所属区间的行高居中，字格推进仍由字号和方向决定。
            lineHeight = run.lineHeight?.sp ?: TextUnit.Unspecified, textIndent = TextIndent.None, textAlign = TextAlign.Left,
            letterSpacing = 0.sp, textDecoration = TextDecoration.None,
        )
        val clean = text.mapAnnotations { range ->
            val span = range.item as? SpanStyle
            if (span == null) range else AnnotatedString.Range(
                span.copy(letterSpacing = 0.sp, textDecoration = TextDecoration.None,
                    fontFeatureSettings = span.fontFeatureSettings?.let(::features)), range.start, range.end, range.tag,
            )
        }.relativeFontSizes(style.fontSize.value)
        return withTextStyleCache { measurer.measure(
            text = clean, style = style, overflow = TextOverflow.Visible, softWrap = false,
            layoutDirection = input.layoutDirection, density = input.density,
            fontFamilyResolver = input.fontFamilyResolver, skipCache = true,
        ) }.also { checkCancellation() }
    }

    private fun extraLetterSpacing(run: InlineStyle): Float {
        val span = run.span
        val root = input.style
        val differs = run.computedFontSize?.let { it != css.fontSize } == true ||
            span.fontSize != root.fontSize || span.fontWeight != root.fontWeight ||
            span.fontStyle != root.fontStyle || span.fontFamily != root.fontFamily || span.letterSpacing != root.letterSpacing ||
            (run.lineHeight?.sp ?: TextUnit.Unspecified) != root.lineHeight ||
            run.textOrientation != css.textOrientation || run.textCombineUpright != css.textCombineUpright
        return if (differs && span.letterSpacing != TextUnit.Unspecified) span.letterSpacing.value else 0f
    }

    private fun rubies(line: ReaderLine): List<ReaderVerticalRuby> = buildList {
        for (ruby in paragraph.rubies) {
            checkCancellation()
            if (ruby.start < line.layoutStart || ruby.start >= line.layoutEnd) continue
            val end = minOf(ruby.end, line.layoutEnd - if (line.hardBreak) 1 else 0)
            val bases = line.verticalGlyphs.filter { checkCancellation(); it.layoutStart >= ruby.start && it.layoutEnd <= end }
            if (bases.isEmpty()) continue
            val base = Rect(0f, bases.first().rect.top, line.rect.width, bases.last().rect.bottom)
            add(ReaderVerticalRuby(ruby.start, end, rubyGlyphs(ruby, base), ruby.style.inline.spacingCss))
        }
    }

    private fun rubyGlyphs(ruby: InlineRuby, base: Rect): List<ReaderVerticalGlyph> {
        val style = ruby.style.inline
        val size = style.span.fontSize.takeUnless { it == TextUnit.Unspecified }?.value ?: css.fontSize / 2f
        val left = if (ruby.style.position == CssRubyPosition.Under) -size / 2f else base.width - size / 2f
        val glyphs = measureRuby(ruby.text, style, size)
        // 拼音按旋转前的实际字宽推进，组合声调和基字共用一个字格。注音不参与正文断列。
        var y = base.center.y - glyphs.sumOf { it.rect.height.toDouble() }.toFloat() / 2f
        return glyphs.map { glyph ->
            checkCancellation()
            val top = y
            y += glyph.rect.height
            glyph.inCell(Rect(left, top, left + size, y))
        }
    }

    private fun measureRuby(value: String, style: InlineStyle, size: Float): List<ReaderVerticalGlyph> = buildList {
        val combine = style.textCombineUpright
        val ends = if (combine == CssTextCombineUpright.All) listOf(value.length)
            else graphemeClusterEnds(value, checkCancellation)
        var start = 0
        var index = 0
        while (index < ends.size) {
            checkCancellation()
            val first = ends[index++]
            if (combine == CssTextCombineUpright.Digits && first == start + 1 && value[start] in '0'..'9') {
                index = value.digitGroupEnd(ends, index, start)
            }
            val end = ends[index - 1]
            val combined = combine == CssTextCombineUpright.All || end > first
            val upright = combined || style.textOrientation.uprightAt(value, start)
            val builder = AnnotatedString.Builder(value.substring(start, end))
            style.paint?.let { builder.addReaderPaint(it, 0, end - start) }
            val layout = measureText(builder.toAnnotatedString(), style, upright && value[start] in VERTICAL_MARKS)
            val advance = if (upright) size else layout.verticalTextBounds().width
            add(ReaderVerticalGlyph(start, end, Rect(0f, 0f, 0f, advance), layout, Offset.Zero,
                if (upright) 0f else 90f, combined = combined))
            start = end
        }
    }
}

private fun ReaderVerticalGlyph.inCell(cell: Rect): ReaderVerticalGlyph {
    val bounds = layout.verticalTextBounds()
    val width = bounds.width
    val height = bounds.height
    val factor = if (combined && width > cell.width) cell.width / width else 1f
    val origin = if (rotationDegrees == 0f) {
        Offset(cell.center.x - bounds.center.x * factor, cell.center.y - height * factor / 2f)
    } else Offset(cell.center.x + height / 2f, cell.center.y - bounds.center.x)
    return copy(rect = cell, origin = origin, scale = factor)
}

/** 容器宽会取整；真实 TLR 行边界保留小数，字符框补回行度量略去的尾空白。 */
private fun TextLayoutResult.verticalTextBounds(): Rect {
    var left = getLineLeft(0)
    var right = getLineRight(0)
    for (offset in layoutInput.text.indices) {
        val bounds = getBoundingBox(offset)
        left = minOf(left, bounds.left)
        right = maxOf(right, bounds.right)
    }
    return Rect(left, 0f, right, multiParagraph.height)
}

private fun String.scalarEnd(offset: Int): Int = offset +
    if (this[offset].isHighSurrogate() && getOrNull(offset + 1)?.isLowSurrogate() == true) 2 else 1

private fun String.scalarAt(offset: Int): Int = if (scalarEnd(offset) == offset + 1) this[offset].code else
    0x10000 + ((this[offset].code - 0xD800) shl 10) + (this[offset + 1].code - 0xDC00)

// 只合并独立的数字字簇，避开带组合键帽的数字。
private fun String.digitGroupEnd(ends: List<Int>, next: Int, start: Int): Int {
    var index = next
    while (index < ends.size) {
        val end = ends[index - 1]
        if (end - start == 4 || ends[index] != end + 1 || this[end] !in '0'..'9') break
        index++
    }
    return index
}

private const val VERTICAL_MARKS = "，。、：；！？「」『』（）《》〈〉【】〔〕［］…—"

private fun CssTextOrientation.uprightAt(value: String, start: Int): Boolean = when (this) {
    CssTextOrientation.Upright -> true
    CssTextOrientation.Sideways -> false
    CssTextOrientation.Mixed -> value.scalarAt(start).isVerticalUpright()
}

/** 冻结引擎 mixed 的明确范围；不将其冒称完整 Unicode Vertical_Orientation 表。 */
private fun Int.isVerticalUpright(): Boolean = this in 0x1100..0x11FF || this in 0x2E80..0x303F ||
    this in 0x3041..0x33FF || this in 0x3400..0x4DBF || this in 0x4E00..0x9FFF ||
    this in 0xF900..0xFAFF || this in 0xFF00..0xFF60 || this in 0x20000..0x3FFFF
