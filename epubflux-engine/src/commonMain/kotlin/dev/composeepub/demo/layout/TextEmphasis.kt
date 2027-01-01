package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextEmphasisPosition
import dev.composeepub.demo.css.CssTextEmphasisStyle
import dev.composeepub.demo.css.CssWritingMode
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/** 强调样式属于行内来源，不进入 CFI；颜色为 null 时跟随当前正文主题色。 */
internal data class ReaderTextEmphasis(
    val style: CssTextEmphasisStyle,
    val customGlyph: String? = null,
    val color: UInt? = null,
    val position: CssTextEmphasisPosition = CssTextEmphasisPosition.Over,
    val visible: Boolean = true,
    val mark: ReaderEmphasisMark? = null,
)

/** 半字号标记真实字形；基准字体的上下边用于与冻结版一致的横排定位。 */
internal data class ReaderEmphasisMark(
    val layout: TextLayoutResult,
    val baseAscent: Float,
    val baseDescent: Float,
    val baseFontSize: Float,
    val baseBaseline: Float,
)

internal fun CssStyle.readerTextEmphasis(): ReaderTextEmphasis? {
    if (textEmphasisStyle == CssTextEmphasisStyle.None) return null
    if (textEmphasisStyle == CssTextEmphasisStyle.Custom && textEmphasisString.isNullOrEmpty()) return null
    return ReaderTextEmphasis(
        textEmphasisStyle, textEmphasisString, textEmphasisColor, textEmphasisPosition,
        visible = visibility == dev.composeepub.demo.css.CssVisibility.Visible,
    )
}

internal fun ReaderTextEmphasis.glyphText(): String? = when (style) {
    CssTextEmphasisStyle.None -> null
    CssTextEmphasisStyle.Dot -> "\u2022"
    CssTextEmphasisStyle.OpenDot -> "\u25E6"
    CssTextEmphasisStyle.Circle -> "\u25CF"
    CssTextEmphasisStyle.OpenCircle -> "\u25CB"
    CssTextEmphasisStyle.DoubleCircle -> "\u25C9"
    CssTextEmphasisStyle.OpenDoubleCircle -> "\u25CE"
    CssTextEmphasisStyle.Triangle -> "\u25B2"
    CssTextEmphasisStyle.OpenTriangle -> "\u25B3"
    CssTextEmphasisStyle.Sesame -> "\uFE45"
    CssTextEmphasisStyle.OpenSesame -> "\uFE46"
    CssTextEmphasisStyle.Custom -> customGlyph?.takeIf(String::isNotEmpty)?.let { glyph ->
        glyph.substring(0, justifyGraphemeBoundaries(glyph) {}.getOrElse(1) { glyph.length })
    }
}

internal fun DrawScope.drawReaderTextEmphasis(lines: List<ReaderLine>, paint: ReaderPagePaint?) {
    for (line in lines) {
        if (line.writingMode != CssWritingMode.HorizontalTb || line.emphasisRuns.isEmpty()) continue
        drawHorizontalTextEmphasis(line, paint)
    }
}

private fun DrawScope.drawHorizontalTextEmphasis(line: ReaderLine, paint: ReaderPagePaint?) {
    val spans = line.textLayout.layoutInput.text.spanStyles
    line.forEachHorizontalMark { offset, bounds, emphasis ->
        val mark = checkNotNull(emphasis.mark)
        val markLayout = paint?.layoutFor(mark.layout) ?: mark.layout
        val letterSpacing = spans.lastOrNull {
            offset >= it.start && offset < it.end && it.item.letterSpacing.isSp
        }?.item?.letterSpacing?.value ?: 0f
        withTextStyleCache { drawText(
            markLayout,
            topLeft = Offset(
                line.layoutOrigin.x + (bounds.left + bounds.right - letterSpacing) / 2f - markLayout.size.width / 2f,
                line.markTop(offset, emphasis, markLayout, line.baseline, line.rect.top),
            ),
        ) }
    }
}

internal data class HorizontalEmphasisBounds(val top: Float, val bottom: Float, val followsBaseline: Boolean) {
    fun trimOffset(trim: Float): Float = if (followsBaseline) trim else 0f
}

/** 相对未裁边行顶的标记范围。只有命中正式绘制条件的标记才占用页边空间。 */
internal fun ReaderLine.horizontalEmphasisBounds(ascent: Float): HorizontalEmphasisBounds? {
    if (writingMode != CssWritingMode.HorizontalTb || emphasisRuns.isEmpty()) return null
    var top = Float.POSITIVE_INFINITY
    var bottom = Float.NEGATIVE_INFINITY
    forEachHorizontalMark { offset, _, emphasis ->
        val mark = checkNotNull(emphasis.mark)
        val y = markTop(offset, emphasis, mark.layout, ascent, 0f)
        top = minOf(top, y)
        bottom = maxOf(bottom, y + mark.layout.size.height)
    }
    return if (top <= bottom) HorizontalEmphasisBounds(top, bottom, !usesShiftedEmphasisBaseline()) else null
}

private fun ReaderLine.markTop(
    offset: Int, emphasis: ReaderTextEmphasis, markLayout: TextLayoutResult, baseline: Float, lineTop: Float,
): Float {
    val mark = checkNotNull(emphasis.mark)
    val markBaseline = markLayout.getLineBaseline(0)
    // 上下着重号都以基文的 em 框为准，排除字体自然高度多出的半行距。
    val halfLeading = (mark.baseAscent + mark.baseDescent - mark.baseFontSize) / 2f
    val emAscent = mark.baseAscent - halfLeading
    val emDescent = mark.baseDescent - halfLeading
    val baselineOffset = if (emphasis.position.isUnder) {
        ceil(emDescent + markBaseline)
    } else {
        floor(-emAscent - (markLayout.size.height - markBaseline))
    }
    val spans = textLayout.layoutInput.text.spanStyles
    val fontSize = spans.lastOrNull {
        offset >= it.start && offset < it.end && it.item.fontSize.isSp
    }?.item?.fontSize?.value ?: mark.baseFontSize
    val shift = spans.lastOrNull {
        offset >= it.start && offset < it.end && it.item.baselineShift != null
    }?.item?.baselineShift?.let { it.multiplier * fontSize } ?: 0f
    val baselineY = if (usesShiftedEmphasisBaseline()) lineTop + mark.baseBaseline else baseline
    return baselineY + shift + baselineOffset - markBaseline
}

private fun ReaderLine.usesShiftedEmphasisBaseline(): Boolean = textLayout.layoutInput.text.spanStyles.any {
    it.item.baselineShift != null && it.start < layoutEnd && it.end > layoutStart
}

private inline fun ReaderLine.forEachHorizontalMark(draw: (Int, Rect, ReaderTextEmphasis) -> Unit) {
    val layout = textLayout
    val text = layout.layoutInput.text.text
    val hasMeasuredLineFeed = hardBreak && layoutEnd > layoutStart && text.getOrNull(layoutEnd - 1) == '\n'
    val limit = layoutEnd - if (hasMeasuredLineFeed) 1 else 0
    var offset = layoutStart
    while (offset < limit) {
        val end = textEmphasisClusterEnd(text, offset, limit)
        val emphasis = emphasisAt(offset)
        if (emphasis?.mark != null && emphasis.visible && receivesTextEmphasis(text, offset, end)) {
            val bounds = layout.getBoundingBox(offset)
            if (bounds.width > 0f && bounds.height > 0f) draw(offset, bounds, emphasis)
        }
        offset = end
    }
}

private fun ReaderLine.emphasisAt(offset: Int): ReaderTextEmphasis? =
    emphasisRuns.lastOrNull { offset >= it.start && offset < it.end }?.item

internal fun DrawScope.drawReaderVerticalEmphasis(glyph: ReaderVerticalGlyph, paint: ReaderPagePaint?) {
    val emphasis = glyph.emphasis?.takeIf { it.visible } ?: return
    val mark = emphasis.mark ?: return
    val markLayout = paint?.layoutFor(mark.layout) ?: mark.layout
    val fontSize = glyph.layout.layoutInput.style.fontSize.value
    val geometric = emphasis.style in setOf(
        CssTextEmphasisStyle.Dot, CssTextEmphasisStyle.OpenDot,
        CssTextEmphasisStyle.Circle, CssTextEmphasisStyle.OpenCircle,
        CssTextEmphasisStyle.Sesame,
    )
    if (geometric) {
        val radius = if (emphasis.style in setOf(
                CssTextEmphasisStyle.Dot, CssTextEmphasisStyle.OpenDot,
                CssTextEmphasisStyle.Sesame,
            )) max(1f, fontSize * .08f) else max(1f, fontSize * .16f)
        // 手绘形状沿用标记字形的有效色，保留整页作者色和墨水主题的同一规则。
        val input = markLayout.layoutInput
        val color = input.text.spanStyles.lastOrNull { it.item.color != Color.Unspecified }?.item?.color ?: input.style.color
        val centerX = if (emphasis.position.isVerticalLeft) glyph.rect.left + radius + 1f
        else glyph.rect.right - radius - 1f
        val center = Offset(centerX, glyph.rect.center.y)
        when (emphasis.style) {
            CssTextEmphasisStyle.Dot, CssTextEmphasisStyle.Circle -> drawCircle(color, radius, center)
            CssTextEmphasisStyle.OpenDot, CssTextEmphasisStyle.OpenCircle ->
                drawCircle(color, radius, center, style = Stroke(max(1f, fontSize * .05f)))
            CssTextEmphasisStyle.Sesame -> {
                val halfWidth = max(1.2f, fontSize * .08f)
                val halfHeight = max(2f, fontSize * .13f)
                drawLine(color, center + Offset(-halfWidth, -halfHeight), center + Offset(halfWidth, halfHeight),
                    strokeWidth = max(1f, fontSize * .07f), cap = StrokeCap.Round)
            }
            else -> Unit
        }
        return
    }
    // 空心芝麻使用已测量的 U+FE46 轮廓，实心几何笔画无法保留内部留白。
    val centerX = if (emphasis.position.isVerticalLeft) {
        glyph.rect.left + markLayout.size.width / 2f + 1f
    } else {
        glyph.rect.right - markLayout.size.width / 2f - 1f
    }
    withTextStyleCache { drawText(
        markLayout,
        topLeft = Offset(centerX - markLayout.size.width / 2f, glyph.rect.center.y - markLayout.size.height / 2f),
    ) }
}

private val EMPHASIS_PUNCTUATION_EXCEPTIONS = "#%‰‱٪؉؊&⁊@§¶⁋⁓〽＃％＆＠﹟﹠﹪﹫".toSet()
private val EMPHASIS_MARK_CATEGORIES = setOf(
    CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK,
)

internal fun receivesTextEmphasis(text: String, start: Int, end: Int): Boolean {
    if (start >= end) return false
    val code = text.codePointAt(start)
    if (code == 0xFFFC) return false
    if (code == 0x3007) return true
    if (code <= 0xFFFF && EMPHASIS_PUNCTUATION_EXCEPTIONS.contains(code.toChar())) return true
    if (code <= 0xFFFF) return when (text[start].category) {
        CharCategory.CONTROL, CharCategory.FORMAT, CharCategory.UNASSIGNED,
        CharCategory.DASH_PUNCTUATION, CharCategory.START_PUNCTUATION, CharCategory.END_PUNCTUATION,
        CharCategory.CONNECTOR_PUNCTUATION, CharCategory.OTHER_PUNCTUATION,
        CharCategory.INITIAL_QUOTE_PUNCTUATION, CharCategory.FINAL_QUOTE_PUNCTUATION -> false
        CharCategory.SPACE_SEPARATOR, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR ->
            start + 1 < end && (start + 1 until end).all {
                text[it].category in EMPHASIS_MARK_CATEGORIES
            }
        else -> true
    }
    // 补充平面无公共分类 API：仅排除已知格式符与装饰标点，其余按可标记处理。
    return code !in 0x1D173..0x1D17A && code !in 0x1F676..0x1F678 && code !in 0xE0001..0xE007F
}

internal fun textEmphasisClusterEnd(text: String, start: Int, limit: Int): Int {
    var end = codePointEnd(text, start, limit)
    while (end < limit) {
        val next = text.codePointAt(end)
        if (next == 0x200D) {
            end = codePointEnd(text, end, limit)
            if (end < limit) end = codePointEnd(text, end, limit)
            continue
        }
        if (next in 0x0300..0x036F || next in 0x1AB0..0x1AFF || next in 0x1DC0..0x1DFF ||
            next in 0x20D0..0x20FF || next in 0xFE00..0xFE0F || next in 0xFE20..0xFE2F ||
            next in 0x1F3FB..0x1F3FF || next in 0xE0100..0xE01EF) {
            end = codePointEnd(text, end, limit)
            continue
        }
        break
    }
    return end
}

private fun codePointEnd(text: String, start: Int, limit: Int): Int =
    if (text[start].isHighSurrogate() && start + 1 < limit && text[start + 1].isLowSurrogate()) start + 2 else start + 1

private fun String.codePointAt(offset: Int): Int =
    if (this[offset].isHighSurrogate() && offset + 1 < length && this[offset + 1].isLowSurrogate()) {
        0x10000 + ((this[offset].code - 0xD800) shl 10) + (this[offset + 1].code - 0xDC00)
    } else this[offset].code
