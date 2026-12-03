package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.CssWhiteSpace
import dev.composeepub.demo.position.ChapterCfiIndex
import kotlin.math.floor

internal val cssDensity = Density(1f, 1f)

internal class ParagraphLayout(
    private val measurer: TextMeasurer,
    private val cfi: ChapterCfiIndex,
    private val fontFamilyFor: (List<String>) -> FontFamily?,
) {
    private val fontFamilies = mutableMapOf<List<String>, FontFamily>()

    fun span(css: CssStyle, background: UInt?): SpanStyle = css.toSpanStyle(background, family(css))

    private fun family(css: CssStyle): FontFamily = fontFamilies.getOrPut(css.fontFamilies) {
        fontFamilyFor(css.fontFamilies) ?: css.fontFamilies.composeFamily()
    }

    fun measure(paragraph: InlineParagraph, css: CssStyle, width: Float): List<MeasuredLine> {
        val rtl = css.direction == CssDirection.Rtl
        val wrapping = css.whiteSpace != CssWhiteSpace.Pre && css.whiteSpace != CssWhiteSpace.NoWrap
        val widthPixels = floor(width).toInt().coerceAtLeast(1)
        val result = measurer.measure(
            text = paragraph.text,
            style = css.toTextStyle(width, family(css)),
            overflow = TextOverflow.Visible,
            softWrap = wrapping,
            placeholders = paragraph.images.map(InlineImage::placeholder),
            constraints = Constraints.fitPrioritizingWidth(
                minWidth = widthPixels,
                maxWidth = if (wrapping) widthPixels else Constraints.Infinity,
                minHeight = 0,
                maxHeight = Constraints.Infinity,
            ),
            layoutDirection = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            density = cssDensity,
            skipCache = true,
        )
        val left = (minOf(width - result.multiParagraph.width, 0f)) * css.alignmentFraction(rtl)
        return LineSources(paragraph, cfi).lines(result, left)
    }
}

internal data class MeasuredLine(val line: ReaderLine, val images: List<ReaderImage>, val sourceText: String)

private class LineSources(private val paragraph: InlineParagraph, private val cfi: ChapterCfiIndex) {
    private var runIndex = 0
    private var imageIndex = 0
    private var markerIndex = 0
    private var offset = paragraph.firstOffset

    fun lines(layout: TextLayoutResult, left: Float): List<MeasuredLine> {
        val last = layout.lineCount - 1
        val trailingEmpty = last > 0 && layout.getLineStart(last) == paragraph.text.length &&
            paragraph.text.text.endsWith('\n')
        val count = if (trailingEmpty) last else layout.lineCount
        return List(count) { index ->
            val end = if (index + 1 < count) layout.getLineStart(index + 1) else paragraph.text.length
            line(layout, index, end, left)
        }
    }

    private fun line(layout: TextLayoutResult, index: Int, end: Int, left: Float): MeasuredLine {
        val start = layout.getLineStart(index)
        val runs = runsInLine(start, end)
        val images = imagesInLine(layout, end)
        val markers = markersInLine(end)
        val head = runs.firstOrNull()?.let { cfi.pointAt(it.domPath, it.domStart) }
        val tail = runs.lastOrNull()?.let { cfi.pointAt(it.domPath, it.domEnd) }
        val firstCfi = if (images.firstOrNull()?.anchorOffset == offset) images.first().cfi ?: head else head
        val lastTextOffset = runs.lastOrNull()?.endOffset ?: offset
        val endOffset = maxOf(lastTextOffset, markers.lastOrNull()?.endOffset ?: offset)
        val lastImage = images.lastOrNull()?.takeIf { it.anchorOffset >= lastTextOffset }
        val endCfi = lastImage?.cfi ?: tail
        val line = ReaderLine(
            firstOffset = offset,
            endOffset = endOffset,
            rect = layout.lineRect(index, left),
            baseline = layout.getLineBaseline(index),
            sourceRuns = runs,
            sourceMarkers = markers,
            hardBreak = paragraph.text.text.getOrNull(end - 1) == '\n' && end > start,
            firstCfi = firstCfi,
            endCfi = endCfi,
            layoutStart = start,
            layoutEnd = end,
            textLayout = layout,
            layoutOrigin = Offset(left, 0f),
        )
        val sourceText = paragraph.sourceText.substring(offset - paragraph.firstOffset, endOffset - paragraph.firstOffset)
        offset = endOffset
        return MeasuredLine(line, images, sourceText)
    }

    private fun markersInLine(end: Int): List<ReaderSourceMarker> = buildList {
        while (markerIndex < paragraph.sourceMarkers.size && paragraph.sourceMarkers[markerIndex].layoutOffset < end) {
            add(paragraph.sourceMarkers[markerIndex++])
        }
    }

    private fun runsInLine(start: Int, end: Int): List<ReaderSourceRun> = buildList {
        val runs = paragraph.sourceRuns
        while (runIndex < runs.size && runs[runIndex].layoutStart < end) {
            val run = runs[runIndex]
            if (run.layoutEnd > start) add(run.intersect(start, end))
            if (run.layoutEnd > end) break
            runIndex++
        }
    }

    private fun imagesInLine(layout: TextLayoutResult, end: Int): List<ReaderImage> = buildList {
        while (imageIndex < paragraph.images.size && paragraph.images[imageIndex].layoutOffset < end) {
            val image = paragraph.images[imageIndex]
            val rect = layout.placeholderRects[imageIndex++] ?: continue
            add(ReaderImage(
                image.anchorOffset, image.domPath, image.domPath?.let { cfi.pointAt(it) },
                image.image.path, rect, image.image.bitmap,
            ))
        }
    }
}

private fun ReaderSourceRun.intersect(start: Int, end: Int): ReaderSourceRun {
    if (start <= layoutStart && end >= layoutEnd) return this
    val trimStart = (start - layoutStart).coerceAtLeast(0)
    val trimEnd = (layoutEnd - end).coerceAtLeast(0)
    // 多对一的空白映射只有一个测量码元，两端只会整体落在同一行。
    return copy(
        layoutStart = layoutStart + trimStart, layoutEnd = layoutEnd - trimEnd,
        firstOffset = firstOffset + trimStart, endOffset = endOffset - trimEnd,
        domStart = domStart + trimStart, domEnd = domEnd - trimEnd,
    )
}

private fun TextLayoutResult.lineRect(index: Int, x: Float): Rect {
    val left = getLineLeft(index)
    val right = getLineRight(index)
    val top = getLineTop(index)
    val bottom = getLineBottom(index).coerceAtLeast(top + 1f)
    return Rect(x + minOf(left, right), top, x + maxOf(left, right), bottom)
}

private fun InlineImage.placeholder() = AnnotatedString.Range(
    Placeholder(image.size.width.sp, image.size.height.sp, PlaceholderVerticalAlign.AboveBaseline),
    layoutOffset, layoutOffset + 1,
)

internal fun CssStyle.toSpanStyle(background: UInt?, family: FontFamily) = SpanStyle(
    color = color?.let { Color(it.toInt()) } ?: Color(0xff24211e),
    background = background?.let { Color(it.toInt()) } ?: Color.Unspecified,
    fontSize = fontSize.sp,
    fontWeight = FontWeight(fontWeight),
    fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
    fontFamily = family,
    letterSpacing = letterSpacing.sp,
)

private fun CssStyle.toTextStyle(width: Float, family: FontFamily) = TextStyle(
    fontSize = fontSize.sp,
    fontWeight = FontWeight(fontWeight),
    fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
    fontFamily = family,
    letterSpacing = letterSpacing.sp,
    lineHeight = lineHeight?.sp ?: TextUnit.Unspecified,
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
)

private fun CssStyle.alignmentFraction(rtl: Boolean): Float = when (textAlign) {
    CssTextAlign.Left -> 0f
    CssTextAlign.Right -> 1f
    CssTextAlign.Center -> 0.5f
    CssTextAlign.End -> if (rtl) 0f else 1f
    CssTextAlign.Start, CssTextAlign.Justify -> if (rtl) 1f else 0f
}

internal fun List<String>.composeFamily(): FontFamily = firstNotNullOfOrNull { name ->
    when (name.lowercase()) {
        "serif" -> FontFamily.Serif
        "sans-serif", "system-ui" -> FontFamily.SansSerif
        "monospace" -> FontFamily.Monospace
        "cursive" -> FontFamily.Cursive
        else -> null
    }
} ?: FontFamily.Default
