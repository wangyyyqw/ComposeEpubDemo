package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.css.CssAlignContent
import dev.composeepub.demo.css.CssAlignItems
import dev.composeepub.demo.css.CssBorders
import dev.composeepub.demo.css.CssFlexDirection
import dev.composeepub.demo.css.CssFlexWrap
import dev.composeepub.demo.css.CssInsets
import dev.composeepub.demo.css.CssJustifyContent
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.resolveBoxWidth
import dev.composeepub.demo.css.resolveBoxHeight
import kotlin.math.max

/**
 * 横向 Flex 的子项按行分配宽度后复用表格格位绘制载荷。
 * 首版只处理直接元素子项、row/row-reverse 与 nowrap/wrap；column 回退普通块流。
 */
internal class FlexLayout(
    private val paragraphs: ParagraphLayout,
    private val images: ChapterImages,
    private val checkCancellation: () -> Unit,
) {
    fun measure(element: StyledElement, box: FlowBox, startOffset: Int): MeasuredTable? {
        val style = element.style
        if (style.flexDirection != CssFlexDirection.Row &&
            style.flexDirection != CssFlexDirection.RowReverse
        ) {
            return null
        }
        // 直接文本没有匿名 Flex 子项；回退普通块流，避免静默丢失原文。
        if (element.children.any { it is dev.composeepub.demo.css.StyledText && it.text.isNotBlank() }) {
            return null
        }
        val nodes = element.children.filterIsInstance<StyledElement>()
            .filter { it.style.display != dev.composeepub.demo.css.CssDisplay.None && it.source != dev.composeepub.demo.css.StyledElementSource.Before && it.source != dev.composeepub.demo.css.StyledElementSource.After }
        if (nodes.isEmpty()) return null
        var offset = startOffset
        val items = nodes.map { item ->
            checkCancellation()
            val content = TableCellContentBuilder(offset, images, paragraphs, checkCancellation, blockAtRoot = false)
                .build(item, box)
            offset = content.endOffset
            val widths = content.paragraphs.fold(0f to 0f) { acc, paragraph ->
                val intrinsic = paragraphs.intrinsicWidths(paragraph.paragraph, paragraph.style)
                max(acc.first, intrinsic.minimum) to max(acc.second, intrinsic.maximum)
            }
            FlexItem(item, content, widths.second, measureInsets(item.style, box.width), box.width, box.height)
        }
        val gap = style.columnGap.coerceAtLeast(0f)
        val rowGap = style.rowGap.coerceAtLeast(0f)
        val rows = flexRows(items, style, box.width, gap)
        if (rows.isEmpty()) return null
        val rowHeights = rows.map { row ->
            row.maxOfOrNull { item ->
                measureOuterHeight(item, finalWidth(item, box.width, row, gap), paragraphs, checkCancellation)
            } ?: 0f
        }.toMutableList()
        val naturalHeight = rowHeights.sumOf { it.toDouble() }.toFloat() +
            rowGap * (rows.size - 1).coerceAtLeast(0)
        val declaredHeight = style.resolveBoxHeight(box.width, naturalHeight, box.height)
        val layoutHeight = maxOf(naturalHeight, declaredHeight)
        var contentOffset = 0f
        var lineGap = rowGap
        if (rows.size > 1) {
            val distribution = crossDistribution(style.alignContent, max(0f, layoutHeight - naturalHeight), rows.size)
            contentOffset = distribution.first
            lineGap += distribution.second
            if (style.alignContent == CssAlignContent.Stretch) {
                for (index in rowHeights.indices) rowHeights[index] += distribution.third
            }
        } else if (rowHeights.isNotEmpty()) {
            rowHeights[0] = maxOf(rowHeights[0], layoutHeight)
        }
        val rowTops = mutableListOf<Float>()
        var y = contentOffset
        for ((index, height) in rowHeights.withIndex()) {
            rowTops += y
            y += height
            if (index < rowHeights.lastIndex) y += lineGap
        }
        val rowEnd = y
        val cells = mutableListOf<MeasuredTableCell>()
        for ((rowIndex, row) in rows.withIndex()) {
            val widths = row.map { item -> finalWidth(item, box.width, row, gap) }
            val total = row.indices.sumOf { index ->
                outerWidth(row[index], widths[index]).toDouble()
            }.toFloat() + gap * (row.size - 1).coerceAtLeast(0)
            val distribution = mainDistribution(style.justifyContent, max(0f, box.width - total), row.size)
            var cursor = distribution.first
            val ordered = if (style.flexDirection == CssFlexDirection.RowReverse) row.indices.reversed().toList() else row.indices.toList()
            val positions = mutableMapOf<Int, Float>()
            for (index in ordered) {
                checkCancellation()
                positions[index] = cursor
                cursor += outerWidth(item = row[index], width = widths[index]) +
                    gap + distribution.second
            }
            for ((cellIndex, item) in row.withIndex()) {
                checkCancellation()
                val width = widths[cellIndex]
                val height = measureOuterHeight(item, width, paragraphs, checkCancellation) -
                    item.marginTop - item.marginBottom
                val outer = height + item.marginTop + item.marginBottom
                val rowHeight = rowHeights[rowIndex]
                val align = when (style.alignItems) {
                    CssAlignItems.FlexEnd -> (rowHeight - outer).coerceAtLeast(0f)
                    CssAlignItems.Center -> ((rowHeight - outer) / 2f).coerceAtLeast(0f)
                    else -> 0f
                }
                val cellHeight = if (style.alignItems == CssAlignItems.Stretch) {
                    (rowHeight - item.marginTop - item.marginBottom).coerceAtLeast(height)
                } else {
                    height
                }
                val cellTop = rowTops[rowIndex] + item.marginTop + align
                val cellLeft = positions.getValue(cellIndex) + item.marginLeft
                val rect = Rect(
                    cellLeft,
                    cellTop,
                    cellLeft + width + item.inset.left + item.inset.right,
                    cellTop + cellHeight,
                )
                val lines = measureLines(item, width, paragraphs, checkCancellation).map { line ->
                    TableCellLine(
                        line.line.translated(androidx.compose.ui.geometry.Offset(
                            rect.left + item.inset.left,
                            rect.top + item.inset.top,
                        )),
                        line.images.map { image ->
                            image.copy(rect = image.rect.translate(androidx.compose.ui.geometry.Offset(
                                rect.left + item.inset.left,
                                rect.top + item.inset.top,
                            )))
                        },
                        line.sourceText,
                    )
                }
                cells += MeasuredTableCell(
                    rowIndex, cellIndex, 1, 1, rect, item.element.style,
                    lines, item.content.startOffset, item.content.endOffset, item.content.paragraphs.isEmpty(),
                )
            }
        }
        val paintStyle = style.copy(backgroundColor = null, border = CssBorders(), margin = CssInsets())
        val tableElement = element.copy(style = paintStyle)
        val rowsMeasured = rows.mapIndexed { index, _ ->
            MeasuredTableRow(paintStyle, rowTops[index], rowHeights[index])
        }
        return MeasuredTable(
            tableElement, box.width, layoutHeight,
            listOf(0f), rowTops + rowEnd,
            rowHeights, rowsMeasured, cells, null, 0, 0f, startOffset, offset,
        )
    }

    private fun flexRows(
        items: List<FlexItem>,
        style: CssStyle,
        container: Float,
        gap: Float,
    ): List<List<FlexItem>> {
        if (style.flexWrap == CssFlexWrap.NoWrap) return listOf(items)
        val rows = mutableListOf<MutableList<FlexItem>>()
        var row = mutableListOf<FlexItem>()
        var width = 0f
        for (item in items) {
            val outer = outerWidth(item)
            val next = if (row.isEmpty()) outer else width + gap + outer
            if (row.isNotEmpty() && next > container + 0.5f) {
                rows += row
                row = mutableListOf()
                width = outer
            } else {
                width = next
            }
            row += item
        }
        if (row.isNotEmpty()) rows += row
        return if (style.flexWrap == CssFlexWrap.WrapReverse) rows.reversed() else rows
    }

    private fun finalWidth(
        item: FlexItem,
        container: Float,
        row: List<FlexItem>,
        gap: Float,
    ): Float {
        val widths = row.map { outerWidth(it) }.toMutableList()
        val index = row.indexOfFirst { it === item }
        if (index < 0) return 0f
        val base = widths.sum() + gap * (row.size - 1).coerceAtLeast(0)
        val free = container - base
        if (free > 0f) {
            val grow = row.sumOf { it.element.style.flexGrow.toDouble() }.toFloat()
            if (grow > 0f) {
                for (i in row.indices) widths[i] += free * row[i].element.style.flexGrow / grow
            }
        } else if (free < 0f) {
            val shrinkTotal = row.indices.sumOf {
                (row[it].element.style.flexShrink * widths[it]).toDouble()
            }.toFloat()
            if (shrinkTotal > 0f) {
                for (i in row.indices) {
                    widths[i] = (widths[i] + free * (row[i].element.style.flexShrink * widths[i]) / shrinkTotal)
                        .coerceAtLeast(0f)
                }
            }
        }
        val outer = widths[index]
        val margins = item.marginLeft + item.marginRight
        return (outer - margins - item.inset.left - item.inset.right).coerceAtLeast(0f)
    }

    private fun outerWidth(item: FlexItem, width: Float? = null): Float {
        val content = width ?: baseWidth(item)
        return content + item.inset.left + item.inset.right + item.marginLeft + item.marginRight
    }

    private fun baseWidth(item: FlexItem): Float {
        val container = item.containerWidth
        val css = item.element.style
        val basis = css.flexBasis?.resolve(container)
        val content = when {
            basis != null -> if (css.boxSizing == dev.composeepub.demo.css.CssBoxSizing.BorderBox) {
                (basis - item.inset.left - item.inset.right).coerceAtLeast(0f)
            } else basis
            css.flexBasisContent -> item.maxWidth
            css.width != null -> css.resolveBoxWidth(container)
            else -> item.maxWidth
        }
        val minimum = css.minWidth?.resolve(container) ?: 0f
        val maximum = css.maxWidth?.resolve(container) ?: Float.MAX_VALUE
        return content.coerceIn(minimum, maximum)
    }

    private fun measureHeight(
        item: FlexItem,
        width: Float,
        paragraphs: ParagraphLayout,
        checkCancellation: () -> Unit,
    ): Float = measureLines(item, width, paragraphs, checkCancellation)
        .sumOf { it.line.rect.height.toDouble() }.toFloat()

    private fun measureOuterHeight(
        item: FlexItem,
        width: Float,
        paragraphs: ParagraphLayout,
        checkCancellation: () -> Unit,
    ): Float {
        val measured = measureHeight(item, width, paragraphs, checkCancellation)
        val resolved = item.element.style.resolveBoxHeight(item.containerWidth, measured, item.containerHeight)
        return resolved + item.inset.top + item.inset.bottom + item.marginTop + item.marginBottom
    }

    private fun measureLines(
        item: FlexItem,
        width: Float,
        paragraphs: ParagraphLayout,
        checkCancellation: () -> Unit,
    ): List<TableCellLine> = measureFlexCellContent(item.content, width, paragraphs, checkCancellation).lines

    private fun measureFlexCellContent(
        content: TableCellContent,
        width: Float,
        paragraphs: ParagraphLayout,
        checkCancellation: () -> Unit,
    ): TableCellContentLayout = measureTableCellContent(content, width, paragraphs, checkCancellation)

    private fun measureInsets(style: CssStyle, reference: Float): FlexInset = FlexInset(
        style.padding.left.resolve(reference) + style.border.left.effectiveWidth,
        style.padding.right.resolve(reference) + style.border.right.effectiveWidth,
        style.padding.top.resolve(reference) + style.border.top.effectiveWidth,
        style.padding.bottom.resolve(reference) + style.border.bottom.effectiveWidth,
    )

    private fun mainDistribution(align: CssJustifyContent, free: Float, count: Int): Pair<Float, Float> {
        val gap = when (align) {
            CssJustifyContent.SpaceBetween if count > 1 -> free / (count - 1)
            CssJustifyContent.SpaceAround if count > 0 -> free / count
            CssJustifyContent.SpaceEvenly -> free / (count + 1)
            else -> 0f
        }
        val offset = when (align) {
            CssJustifyContent.FlexEnd -> free
            CssJustifyContent.Center -> free / 2f
            CssJustifyContent.SpaceAround -> gap / 2f
            CssJustifyContent.SpaceEvenly -> gap
            else -> 0f
        }
        return offset to gap
    }

    private fun crossDistribution(
        align: CssAlignContent,
        free: Float,
        count: Int,
    ): Triple<Float, Float, Float> {
        val gap = when (align) {
            CssAlignContent.SpaceBetween if count > 1 -> free / (count - 1)
            CssAlignContent.SpaceAround if count > 0 -> free / count
            CssAlignContent.SpaceEvenly -> free / (count + 1)
            else -> 0f
        }
        val offset = when (align) {
            CssAlignContent.FlexEnd -> free
            CssAlignContent.Center -> free / 2f
            CssAlignContent.SpaceAround -> gap / 2f
            CssAlignContent.SpaceEvenly -> gap
            else -> 0f
        }
        val stretch = if (align == CssAlignContent.Stretch && count > 0) free / count else 0f
        return Triple(offset, gap, stretch)
    }
}

private data class FlexInset(val left: Float, val right: Float, val top: Float, val bottom: Float)

private data class FlexItem(
    val element: StyledElement,
    val content: TableCellContent,
    val maxWidth: Float,
    val inset: FlexInset,
    val containerWidth: Float,
    val containerHeight: Float,
) {
    val marginLeft: Float get() = element.style.margin.left.resolve(containerWidth)
    val marginRight: Float get() = element.style.margin.right.resolve(containerWidth)
    val marginTop: Float get() = element.style.margin.top.resolve(containerWidth)
    val marginBottom: Float get() = element.style.margin.bottom.resolve(containerWidth)
}
