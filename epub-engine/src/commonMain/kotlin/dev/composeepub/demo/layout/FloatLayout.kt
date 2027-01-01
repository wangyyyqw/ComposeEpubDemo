package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssClear
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssPosition
import dev.composeepub.demo.css.CssMixBlendMode
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTransformKind
import dev.composeepub.demo.css.CssWhiteSpace
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.resolveBoxWidth
import dev.composeepub.demo.css.resolveFlowWidth

internal fun StyledElement.supportsBasicTextFloat(): Boolean {
    val style = this.style
    return style.display in setOf(CssDisplay.Block, CssDisplay.Inline, CssDisplay.InlineBlock) && style.direction == CssDirection.Ltr &&
        style.writingMode == CssWritingMode.HorizontalTb && style.clear == CssClear.None &&
        style.whiteSpace == CssWhiteSpace.Normal &&
        style.initialLetterLines == null && style.clipPath == null && style.transforms.all { it.kind == CssTransformKind.Rotate } &&
        style.filters.isEmpty() && style.backdropFilters.isEmpty() &&
        style.mixBlendMode == CssMixBlendMode.Normal && source == StyledElementSource.Document
}

/** 复用正式行内构流前先排除会触发块事件或丢失独立盒绘制的子树。 */
internal fun StyledElement.hasOnlyTextFloatInlines(checkCancellation: () -> Unit): Boolean = children.all { child ->
    checkCancellation()
    when (child) {
        is StyledText -> child.sourcePath != null
        is StyledElement -> {
            val css = child.style
            css.display == CssDisplay.None || child.source == StyledElementSource.Document &&
                css.display == CssDisplay.Inline && css.float == CssFloat.None && css.clear == CssClear.None &&
                css.position == CssPosition.Static && css.direction == CssDirection.Ltr &&
                css.writingMode == CssWritingMode.HorizontalTb && css.whiteSpace == CssWhiteSpace.Normal &&
                css.opacity == 1f && css.mixBlendMode == CssMixBlendMode.Normal && css.clipPath == null &&
                css.transforms.isEmpty() && css.filters.isEmpty() && css.backdropFilters.isEmpty() &&
                css.backgroundLayers.all { it.gradient != null && it.url == null } && css.borderImage == null &&
                css.border.horizontal + css.border.vertical == 0f &&
                (style.float != CssFloat.None || listOf(css.padding.top, css.padding.right,
                    css.padding.bottom, css.padding.left).all { it.value == 0f }) &&
                !child.isImage() && child.tag !in setOf("ruby", "rt", "rtc", "rp") &&
                child.hasOnlyTextFloatInlines(checkCancellation)
        }
    }
}

/** 带行内装饰图的窄文字浮动交由完整子页测量，避免退回普通块流后压住同排浮动列。 */
private fun StyledElement.hasInlineImage(checkCancellation: () -> Unit): Boolean = children.any { child ->
    checkCancellation()
    child is StyledElement && child.style.display != CssDisplay.None &&
        (child.isImage() || child.source == StyledElementSource.Document &&
            child.style.display == CssDisplay.Inline && child.style.float == CssFloat.None &&
            child.hasInlineImage(checkCancellation))
}

/** 只开放普通横排块与其行内后代；特殊轴和分页指令保留原回退。 */
internal fun StyledElement.hasOrdinaryFloatBlocks(width: Float, checkCancellation: () -> Unit): Boolean = children.all { child ->
    checkCancellation()
    when (child) {
        is StyledText -> child.sourcePath != null
        is StyledElement -> {
            val css = child.style
            css.display == CssDisplay.None || child.source == StyledElementSource.Document &&
                (css.display == CssDisplay.Block || css.display == CssDisplay.Inline || css.display == CssDisplay.Table ||
                    css.display == CssDisplay.InlineBlock && child.supportsInlineBoxContent(checkCancellation)) &&
                // 局部分页器独立维护浮图占位，内部清除块只清除同一子树的浮动。
                (css.float == CssFloat.None || child.isImage() || child.supportsBasicTextFloat()) &&
                (css.clear == CssClear.None || css.display == CssDisplay.Block) &&
                css.position == CssPosition.Static && css.direction == CssDirection.Ltr &&
                css.writingMode == CssWritingMode.HorizontalTb && css.whiteSpace == CssWhiteSpace.Normal &&
                css.columnCount == null && css.columnWidth == null && css.initialLetterLines == null &&
                !css.breakBefore && !css.breakAfter && !css.breakInsideAvoid && !css.breakAfterAvoid &&
                child.tag !in setOf("ul", "ol", "li") && !child.isDuokanGallery() &&
                listOf(css.margin.top, css.margin.right, css.margin.bottom, css.margin.left).all { it.resolve(width) >= 0f } &&
                (css.display == CssDisplay.Table ||
                    child.hasOrdinaryFloatBlocks(if (css.display == CssDisplay.Block) css.resolveBoxWidth(width) else width,
                        checkCancellation))
        }
    }
}

internal fun StyledElement.canFloatAsBlock(width: Float, singleImage: Boolean, checkCancellation: () -> Unit): Boolean {
    if (style.position != CssPosition.Static || style.breakBefore || style.breakAfter || style.breakAfterAvoid) return false
    val declared = (style.width ?: style.maxWidth)?.resolveOrNull(width)
    if (declared != null && declared <= 0f) return false
    return singleImage || style.columnCount != null || style.columnWidth != null ||
        children.any { it is StyledElement && (it.style.display == CssDisplay.Block || it.style.display == CssDisplay.Table) } ||
        hasInlineImage(checkCancellation) || hasOnlyTextFloatInlines(checkCancellation)
}

/** 检查子页是否完整落入浮动框内容区，避免装饰和图文越界。 */
internal fun List<ReaderPage>.fitsFloatBox(
    width: Float, height: Int, allowTables: Boolean, checkCancellation: () -> Unit,
): Boolean {
    if (isEmpty()) return false
    for (page in this) {
        checkCancellation()
        val extent = page.flowExtent
        if (extent > height + .01f || page.galleries.isNotEmpty()) return false
        if (page.tableFlowLines.any { flow ->
                !allowTables || flow.bottom > extent + .01f || flow.cells.any { it.rect.right > width + .01f }
            }) return false
        if (page.lines.any { it.rect.top < 0f || it.rect.bottom > extent + .01f } ||
            page.images.any { it.rect.top < 0f || it.rect.bottom > extent + .01f }
        ) return false
    }
    return true
}

internal fun CssStyle.horizontalExtras(width: Float): Float =
    margin.left.resolve(width) + margin.right.resolve(width) + padding.left.resolve(width) +
        padding.right.resolve(width) + border.horizontal

internal class FloatColumnFit(val frame: StyledElement, val rowEnds: List<Int>)

private class ColumnWidth(val index: Int, val width: Float, val spacing: Float) {
    val fixed get() = width - spacing
}

// 定高单字列在首列落位前一起量宽。只让出横向 em 留白，保持字格、行高和印章尺寸。
internal fun StyledElement.fitFloatColumns(parentWidth: Float): FloatColumnFit? {
    val spacing = style.components.box.columnSpacing ?: return null
    if (style.float != CssFloat.None) return null
    val width = style.resolveFlowWidth(parentWidth)
    val columns = children.mapIndexedNotNull { index, child ->
        val column = (child as? StyledElement)?.style ?: return@mapIndexedNotNull null
        if (column.display == CssDisplay.None) return@mapIndexedNotNull null
        val flexible = column.components.box.columnSpacing?.total ?: 0f
        ColumnWidth(index, column.resolveBoxWidth(width) + column.horizontalExtras(width), flexible)
    }
    val available = width + spacing.total
    if (columns.isEmpty() || columns.any { it.fixed > available }) return null
    val rows = columns.balancedRows(available)
    // 各排沿用单排的浮点求和顺序，以最挤的一排确定共同的留白倍率。
    val scale = rows.minOf { row ->
        val required = row.fold(0f) { sum, it -> sum + it.width }
        val flexible = row.fold(spacing.total) { sum, it -> sum + it.spacing }
        if (required <= width || flexible == 0f) 1f else (1f - (required - width) / flexible).coerceAtLeast(0f)
    }
    if (rows.size == 1 && scale == 1f) return null
    val scaled = scaledColumnStyle(scale)
    // 换排后作者高度只作下限，实际占高由每排最高的浮动外边距盒决定。
    val frame = if (rows.size == 1) scaled else scaled.copy(height = null, minHeight = scaled.minHeight ?: scaled.height)
    val fitted = copy(style = frame, children = children.map {
        if (it is StyledElement) it.copy(style = it.scaledColumnStyle(scale)) else it
    })
    val ends = if (rows.size == 1) emptyList() else rows.dropLast(1).map { it.last().index + 1 } + children.size
    return FloatColumnFit(fitted, ends)
}

// 先按不可压缩宽度求最少排数，再均分列数，避免落款独占末排。宽度不均时以实际容纳量为准。
private fun List<ColumnWidth>.balancedRows(width: Float): List<List<ColumnWidth>> {
    val rows = mutableListOf<List<ColumnWidth>>()
    var start = 0
    var used = 0f
    for ((index, column) in withIndex()) {
        if (used + column.fixed > width + .01f) {
            rows += subList(start, index)
            start = index
            used = 0f
        }
        used += column.fixed
    }
    rows += subList(start, size)
    if (rows.size == 1) return rows
    val balanced = List(rows.size) { i -> subList(i * size / rows.size, (i + 1) * size / rows.size) }
    return if (balanced.all { row -> row.sumOf { it.fixed.toDouble() } <= width + .01f }) balanced else rows
}

private fun StyledElement.scaledColumnStyle(scale: Float): CssStyle {
    val space = style.components.box.columnSpacing ?: return style
    fun side(value: Float, original: CssLength) = if (value > 0f) CssLength(value * scale) else original
    val padding = style.padding
    val margin = style.margin
    return style.copy(
        padding = padding.copy(left = side(space.paddingLeft, padding.left), right = side(space.paddingRight, padding.right)),
        margin = margin.copy(left = side(space.marginLeft, margin.left), right = side(space.marginRight, margin.right)),
    )
}
