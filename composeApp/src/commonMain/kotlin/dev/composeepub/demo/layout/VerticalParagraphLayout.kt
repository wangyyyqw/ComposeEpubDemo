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
    private val measureLines: (Float) -> List<MeasuredLine>,
) {
    val sourceText get() = paragraph.sourceText
    val firstOffset get() = paragraph.firstOffset
    val endOffset get() = firstOffset + sourceText.length
    val writingMode get() = style.writingMode
    // 冻结入口初排列长使用内容宽；只有分页确认溢出后才以页内可用高重排。
    val initialColumns: List<MeasuredLine> = vertical.apply(
        paragraph, style, measureLines(columnLength(style.height?.let { box.height } ?: box.width)),
    )

    fun measure(availableHeight: Float): List<MeasuredLine> {
        val declaredHeight = style.height?.let { box.height }
        val height = if (declaredHeight != null) {
            if (declaredHeight > 0f && declaredHeight <= availableHeight) declaredHeight else availableHeight
        } else minOf(box.height, availableHeight)
        return vertical.apply(paragraph, style, measureLines(columnLength(height)))
    }

    // 冻结断行对 auto 正文保留 3em；作者列高、宽度和行内块保留请求值。
    private fun columnLength(requested: Float): Float = requested.coerceAtLeast(
        if (style.height == null && style.width == null && style.display != CssDisplay.InlineBlock) style.fontSize * 3f else 1f,
    )
}

/** 断行与来源由正式水平 TLR 提供；这里只将每条已断行结果转换为列和逐 scalar 绘制几何。 */
internal class VerticalParagraphLayout(
    private val measurer: TextMeasurer,
    private val checkCancellation: () -> Unit = {},
) {
    fun apply(paragraph: InlineParagraph, css: CssStyle, lines: List<MeasuredLine>): List<MeasuredLine> {
        if (lines.isEmpty()) return emptyList()
        val width = columnWidth(paragraph, css, lines).coerceAtLeast(1f)
        return lines.map { line ->
            checkCancellation()
            VerticalColumnLayout(measurer, paragraph, css, line, checkCancellation).measure(width)
        }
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
) {
    private val input = measured.line.textLayout.layoutInput
    private val text = paragraph.text.text
    private var styleIndex = 0
    private var imageIndex = 0
    private val defaultStyle = InlineStyle(input.style.toSpanStyle(), css.lineHeight,
        textOrientation = css.textOrientation, textCombineUpright = css.textCombineUpright)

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
                images += image.copy(rect = Rect(left, y, left + image.rect.width, y + image.rect.height))
            }
            y += piece.advance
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
            if (text[offset] == '\uFFFC') {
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
        val upright = combined || when (style.textOrientation) {
            CssTextOrientation.Upright -> true
            CssTextOrientation.Sideways -> false
            CssTextOrientation.Mixed -> text.scalarAt(start).isVerticalUpright()
        }
        val layout = measureText(paragraph.text.subSequence(start, end), style)
        val size = style.span.fontSize.takeUnless { it == TextUnit.Unspecified }?.value ?: css.fontSize
        val advance = ((if (upright) size else layout.verticalTextBounds().width) + extraLetterSpacing(style)).coerceAtLeast(0f)
        return ReaderVerticalGlyph(start, end, Rect(0f, 0f, 0f, advance), layout, Offset.Zero,
            if (upright) 0f else 90f, combined = combined, decoration = style.span.textDecoration,
            emphasis = style.emphasis)
    }

    private fun measureText(text: AnnotatedString, run: InlineStyle): TextLayoutResult {
        checkCancellation()
        val style = input.style.merge(run.span).copy(
            lineHeight = TextUnit.Unspecified, textIndent = TextIndent.None, textAlign = TextAlign.Left,
            letterSpacing = 0.sp, textDecoration = TextDecoration.None,
        )
        val clean = text.mapAnnotations { range ->
            val span = range.item as? SpanStyle
            if (span == null) range else AnnotatedString.Range(
                span.copy(letterSpacing = 0.sp, textDecoration = TextDecoration.None), range.start, range.end, range.tag,
            )
        }.relativeFontSizes(style.fontSize.value)
        return measurer.measure(
            text = clean, style = style, overflow = TextOverflow.Visible, softWrap = false,
            layoutDirection = input.layoutDirection, density = input.density,
            fontFamilyResolver = input.fontFamilyResolver, skipCache = true,
        ).also { checkCancellation() }
    }

    private fun extraLetterSpacing(run: InlineStyle): Float {
        val span = run.span
        val root = input.style
        val differs = span.fontSize != root.fontSize || span.fontWeight != root.fontWeight ||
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
            add(ReaderVerticalRuby(ruby.start, end, rubyGlyphs(ruby, base)))
        }
    }

    private fun rubyGlyphs(ruby: InlineRuby, base: Rect): List<ReaderVerticalGlyph> = buildList {
        val style = ruby.style.inline
        val size = style.span.fontSize.takeUnless { it == TextUnit.Unspecified }?.value ?: css.fontSize / 2f
        val count = ruby.text.scalarCount(checkCancellation)
        var y = base.top + (base.height - count * size) / 2f
        val left = if (ruby.style.position == CssRubyPosition.Under) -size / 2f else base.width - size / 2f
        var start = 0
        while (start < ruby.text.length) {
            checkCancellation()
            val end = ruby.text.scalarEnd(start)
            val builder = AnnotatedString.Builder(ruby.text.substring(start, end))
            style.paint?.let { builder.addReaderPaint(it, 0, end - start) }
            val layout = measureText(builder.toAnnotatedString(), style)
            val glyph = ReaderVerticalGlyph(start, end, Rect.Zero, layout, Offset.Zero, 0f)
            add(glyph.inCell(Rect(left, y, left + size, y + size)))
            y += size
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

private fun String.scalarCount(checkCancellation: () -> Unit): Int {
    var count = 0
    var offset = 0
    while (offset < length) {
        checkCancellation()
        count++
        offset = scalarEnd(offset)
    }
    return count
}

/** 冻结引擎 mixed 的明确范围；不将其冒称完整 Unicode Vertical_Orientation 表。 */
private fun Int.isVerticalUpright(): Boolean = this in 0x1100..0x11FF || this in 0x2E80..0x303F ||
    this in 0x3041..0x33FF || this in 0x3400..0x4DBF || this in 0x4E00..0x9FFF ||
    this in 0xF900..0xFAFF || this in 0xFF00..0xFF60 || this in 0x20000..0x3FFFF
