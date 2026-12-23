package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.css.CssAlignItems
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssFlexDirection
import dev.composeepub.demo.css.CssFlexWrap
import dev.composeepub.demo.css.CssJustifyContent
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssVerticalAlign
import dev.composeepub.demo.css.CssWhiteSpace
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.canGrowForReaderText
import dev.composeepub.demo.css.clipOverflow
import dev.composeepub.demo.css.resolveBoxHeight
import dev.composeepub.demo.css.resolveBoxWidth

/** 原子盒在宿主布局串中只占一个对象；内部来源和测量结果独立保留。 */
internal data class InlineBox(
    val layoutOffset: Int,
    val anchorOffset: Int,
    val domPath: List<Int>?,
    val style: CssStyle,
    val width: Float,
    val height: Float,
    val marginLeft: Float,
    val marginRight: Float,
    val marginTop: Float,
    val marginBottom: Float,
    val alignment: InlineImageAlignment,
    val content: InlineBoxContent? = null,
) {
    val outerWidth get() = (marginLeft + width + marginRight).coerceAtLeast(0f)
    val outerHeight get() = (marginTop + height + marginBottom).coerceAtLeast(0f)
    val ascent get() = if (alignment.align == CssVerticalAlign.Baseline) (content?.baseline?.plus(marginTop) ?: outerHeight) - alignment.shift
        else alignment.ascent(outerHeight)

    fun placed(left: Float, baseline: Float, line: LineBox): MeasuredInlineBox {
        val top = when (alignment.align) {
            CssVerticalAlign.Top -> baseline - line.ascent
            CssVerticalAlign.Bottom -> baseline - line.ascent + line.height - outerHeight
            else -> baseline - ascent
        }
        return MeasuredInlineBox(this, Rect(left + marginLeft, top + marginTop,
            left + marginLeft + width, top + marginTop + height))
    }
}

internal data class MeasuredInlineBox(val box: InlineBox, val rect: Rect)

/** 内部内容坐标以边框盒左上角为原点，来源偏移仍属于原章节。 */
internal data class InlineBoxContent(
    val paragraph: InlineParagraph,
    val lines: List<MeasuredLine>,
    val left: Float,
    val top: Float,
    val baseline: Float,
    val clip: Rect? = null,
    val canPaginate: Boolean = false,
    val flex: MeasuredTable? = null,
) {
    val firstCfi get() = lines.firstOrNull()?.line?.firstCfi ?:
        flex?.cells?.firstNotNullOfOrNull { it.lines.firstOrNull()?.line?.firstCfi }
    val endCfi get() = lines.lastOrNull()?.line?.endCfi ?:
        flex?.cells?.asReversed()?.firstNotNullOfOrNull { it.lines.lastOrNull()?.line?.endCfi }
}

internal val StyledElement.needsFlexItems: Boolean
    get() = style.isInlineFlex && children.singleOrNull() !is StyledText

/** 与绘制共享的实际边框盒，用于零长度正文的链接／脚注命中。 */
data class ReaderInlineBox(
    val anchorOffset: Int,
    val domPath: List<Int>?,
    val cfi: String?,
    val rect: Rect,
    /** 非空盒的文字和图片有独立命中几何，盒背景只作为空隙命中的回退。 */
    val hasContent: Boolean = false,
    val paintGroupId: Int? = null,
    /** 盒内首行来源与元素命中 CFI 分开，空盒没有文字锚点。 */
    internal val contentCfi: String? = null,
    internal val paintOrder: Int = 0,
)

internal fun StyledElement.measureEmptyInlineBox(
    containing: FlowBox, alignment: InlineImageAlignment, anchorOffset: Int,
): InlineBox {
    val reference = containing.width
    val left = style.padding.left.resolve(reference) + style.border.left.effectiveWidth
    val right = style.padding.right.resolve(reference) + style.border.right.effectiveWidth
    val top = style.padding.top.resolve(reference) + style.border.top.effectiveWidth
    val bottom = style.padding.bottom.resolve(reference) + style.border.bottom.effectiveWidth
    val marginLeft = style.margin.left.resolve(reference)
    val marginRight = style.margin.right.resolve(reference)
    val available = minOf(reference, left + right + marginLeft + marginRight)
    val width = style.resolveBoxWidth(reference, available)
    val height = style.resolveBoxHeight(reference, 0f, containing.height)
    val marginTop = style.margin.top.resolve(reference)
    val marginBottom = style.margin.bottom.resolve(reference)
    return InlineBox(0, anchorOffset, sourcePath, style, width + left + right, height + top + bottom,
        marginLeft, marginRight, marginTop, marginBottom, alignment)
}

internal fun InlineParagraph.hasTextContent(): Boolean =
    sourceRuns.isNotEmpty() || text.any { it != '\uFFFC' && !it.isWhitespace() } ||
        boxes.any { it.content?.paragraph?.hasTextContent() == true }

/** 正文与表格复用同一套行内盒宽高、基线和裁剪计算，只有内容收集方式不同。 */
internal inline fun StyledElement.measureTextInlineBox(
    containing: FlowBox, empty: InlineBox, layout: ParagraphLayout, flex: FlexLayout?,
    content: (StyledElement, FlowBox) -> InlineParagraph,
): InlineBox {
    val left = style.padding.left.resolve(containing.width) + style.border.left.effectiveWidth
    val right = style.padding.right.resolve(containing.width) + style.border.right.effectiveWidth
    val top = style.padding.top.resolve(containing.width) + style.border.top.effectiveWidth
    val bottom = style.padding.bottom.resolve(containing.width) + style.border.bottom.effectiveWidth
    val root = copy(style = style.copy(verticalAlign = CssVerticalAlign.Baseline, verticalAlignOffset = null))
    var width = style.resolveBoxWidth(containing.width)
    val fixedHeight = style.height?.let { style.resolveBoxHeight(containing.width, 0f, containing.height) }
    val inner = containing.copy(left = 0f, width = width, trimTextEdges = false,
        height = fixedHeight ?: containing.height, definiteHeight = fixedHeight,
        paintBackground = readerPaintBackground(containing.paintBackground, style.backgroundColor))
    var paragraph = content(root, inner)
    val table = flex?.measureInline(root, containing, inner, paragraph)
    if (table != null) width = table.width
    var lines = if (table == null) layout.measureInlineBox(paragraph, root.style, inner) else emptyList()
    if (table == null && style.width == null) {
        val preferred = (lines.maxOfOrNull { it.line.rect.width } ?: 0f) + left + right + empty.marginLeft + empty.marginRight
        val available = if (style.whiteSpace == CssWhiteSpace.NoWrap) preferred else minOf(containing.width, preferred)
        val fitted = style.resolveBoxWidth(containing.width, available)
        if (fitted != width) {
            width = fitted
            val box = inner.copy(width = width)
            paragraph = content(root, box)
            lines = layout.measureInlineBox(paragraph, root.style, box)
        }
    }
    val natural = table?.height ?: lines.sumOf { it.box.height.toDouble() }.toFloat()
    val declared = fixedHeight ?: style.resolveBoxHeight(containing.width, natural, containing.height)
    val height = if (declared < natural && style.canGrowForReaderText && paragraph.hasTextContent()) natural else declared
    val last = lines.lastOrNull()?.box
    val shift = if (style.isInlineFlex && table == null) style.flexTextOffset(width, height, lines, natural) else Offset.Zero
    val baseline = table?.inlineBaseline() ?: (natural - (last?.height ?: 0f) + (last?.ascent ?: 0f))
    val canPaginate = height > declared || table != null && style.height == null && !style.clipOverflow && style.clipPath == null
    return empty.copy(width = width + left + right, height = height + top + bottom,
        content = InlineBoxContent(paragraph, lines, left + shift.x, top + shift.y, top + shift.y + baseline,
            Rect(left, top, left + width, top + height).takeIf { natural > height }, canPaginate, table))
}

private fun MeasuredTable.inlineBaseline(): Float? {
    val row = rows.first()
    row.flexBaseline?.let { return row.top + it + inlineRowShift(cells.first()) }
    return cells.firstNotNullOfOrNull { cell ->
        cell.lines.firstOrNull()?.line?.baseline?.plus(inlineRowShift(cell))
    }
}

/** 单个匿名项只分配剩余空间，行内文字本身仍沿用原来的基线与来源。 */
private fun CssStyle.flexTextOffset(width: Float, height: Float, lines: List<MeasuredLine>, natural: Float): Offset {
    val main = when (justifyContent) {
        CssJustifyContent.Center, CssJustifyContent.SpaceAround, CssJustifyContent.SpaceEvenly -> .5f
        CssJustifyContent.FlexEnd -> 1f
        else -> 0f
    }
    val alignment = when (alignItems) {
        CssAlignItems.Center -> .5f
        CssAlignItems.FlexEnd -> 1f
        else -> 0f
    }
    val cross = if (flexWrap == CssFlexWrap.WrapReverse) 1f - alignment else alignment
    val (horizontal, vertical) = when (flexDirection) {
        CssFlexDirection.Row -> main to cross
        CssFlexDirection.RowReverse -> 1f - main to cross
        CssFlexDirection.Column -> cross to main
        CssFlexDirection.ColumnReverse -> cross to 1f - main
    }
    val left = lines.minOfOrNull { it.line.rect.left } ?: 0f
    val right = lines.maxOfOrNull { it.line.rect.right } ?: 0f
    val x = if (direction == CssDirection.Rtl) 1f - horizontal else horizontal
    val column = flexDirection == CssFlexDirection.Column || flexDirection == CssFlexDirection.ColumnReverse
    val dx = if (column && alignItems == CssAlignItems.Stretch) 0f
        else (width - (right - left)).coerceAtLeast(0f) * x - left
    return Offset(dx, (height - natural).coerceAtLeast(0f) * vertical)
}
