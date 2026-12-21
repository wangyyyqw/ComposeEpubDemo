package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.css.CssAlignContent
import dev.composeepub.demo.css.CssAlignItems
import dev.composeepub.demo.css.CssBorders
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFlexDirection
import dev.composeepub.demo.css.CssFlexWrap
import dev.composeepub.demo.css.CssInsets
import dev.composeepub.demo.css.CssJustifyContent
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssLengthUnit
import dev.composeepub.demo.css.CssPosition
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.autoMargin
import dev.composeepub.demo.css.positionOffsets
import dev.composeepub.demo.css.zIndex
import dev.composeepub.demo.css.resolveBoxWidth
import dev.composeepub.demo.css.resolveBoxHeight
import kotlin.math.max

/**
 * Flex 子项测量后复用表格格位绘制载荷。
 * 横向按行分配宽度与换行；纵向按主轴高度分配并在交叉轴对齐。
 */
internal class FlexLayout(
    private val paragraphs: ParagraphLayout,
    private val images: ChapterImages,
    private val checkCancellation: () -> Unit,
    private val viewportHeight: Int,
    private val nestedContent: suspend (StyledElement, FlowBox, Int) -> ReaderPage?,
) {
    suspend fun measure(
        element: StyledElement, box: FlowBox, startOffset: Int, containingWidth: Float = box.width,
    ): MeasuredTable? {
        val style = element.style
        val backdrop = element.flexBackdrop()
        val flow = if (backdrop == null) element else element.copy(children = element.children.drop(1))
        val table = when (style.flexDirection) {
            CssFlexDirection.Row, CssFlexDirection.RowReverse -> measureRow(flow, box, startOffset)
            CssFlexDirection.Column -> measureColumn(flow, box, startOffset, containingWidth)
            // 反向列会颠倒原文与视觉顺序；保留普通块流，避免破坏来源连续性。
            CssFlexDirection.ColumnReverse -> null
        }
        return if (backdrop == null) table else table?.copy(flexBackdrop = backdrop)
    }

    /** 铺满定位容器且位于所有内容下方的空遮罩只参与绘制，不参与弹性分配或分页。 */
    private fun StyledElement.flexBackdrop(): CssStyle? {
        if (style.position == CssPosition.Static || style.padding != CssInsets()) return null
        val before = children.firstOrNull() as? StyledElement ?: return null
        if (before.source != StyledElementSource.Before || (before.children.singleOrNull() as? StyledText)?.text != "") return null
        val layer = before.style
        val offsets = layer.positionOffsets ?: return null
        val full = CssLength(100f, CssLengthUnit.Percent)
        if (layer.display == CssDisplay.None || layer.position != CssPosition.Absolute ||
            offsets.left?.value != 0f || offsets.top?.value != 0f || layer.width != full || layer.height != full ||
            layer.maxWidth != null || layer.maxHeight != null || layer.minWidth != null || layer.minHeight != null ||
            layer.margin != CssInsets() || layer.padding != CssInsets() || layer.border.horizontal + layer.border.vertical != 0f ||
            layer.backdropFilters.isNotEmpty() ||
            layer.opacity != 1f || layer.transforms.isNotEmpty() || layer.filters.isNotEmpty() || layer.clipPath != null
        ) return null
        for (child in children) {
            checkCancellation()
            if (child === before || child is StyledText && child.text.isBlank()) continue
            if (child !is StyledElement) return null
            if (child.style.display != CssDisplay.None && child.style.zIndex <= layer.zIndex) return null
        }
        return layer
    }

    /** 生成节点已在样式阶段求值。匿名文本只继承文字样式，不复制父盒尺寸、间距和装饰。 */
    private fun measureItems(element: StyledElement, box: FlowBox, startOffset: Int): List<FlexItem> {
        var offset = startOffset
        return element.children.mapNotNull { child ->
            checkCancellation()
            val item = when (child) {
                is StyledElement -> child.takeUnless { it.style.display == CssDisplay.None } ?: return@mapNotNull null
                is StyledText -> {
                    if (child.text.isBlank()) return@mapNotNull null
                    val style = element.style.copy(
                        display = CssDisplay.Block, margin = CssInsets(), padding = CssInsets(), border = CssBorders(),
                        width = null, height = null, maxWidth = null, minWidth = null, maxHeight = null, minHeight = null,
                        flexGrow = 0f, flexShrink = 1f, flexBasis = null, backgroundColor = null,
                        backgroundGradient = null, backgroundImageUrl = null, borderImage = null,
                    )
                    StyledElement("reader-anonymous", emptyMap(), style, listOf(child))
                }
            }
            val content = TableCellContentBuilder(offset, images, paragraphs, checkCancellation, blockAtRoot = false)
                .build(item, box)
            offset = content.endOffset
            val width = content.paragraphs.maxOfOrNull {
                paragraphs.intrinsicWidths(it.paragraph, it.style).maximum
            } ?: 0f
            val imageWidth = if (item.style.width == null) item.blockImageWidth(box) else 0f
            FlexItem(item, content, maxOf(width, imageWidth), measureInsets(item.style, box.width), box.width, box.height)
        }
    }

    // 自动宽度不能只看文字。父宽尚未确定时，百分比图片先以固有宽度参与测量。
    private fun StyledElement.blockImageWidth(box: FlowBox): Float = children.maxOfOrNull { child ->
        checkCancellation()
        when {
            child !is StyledElement || child.style.display == CssDisplay.None -> 0f
            child.style.display == CssDisplay.Block && child.isImage() -> {
                val image = images.resolve(child, box)
                if (child.style.width?.unit == CssLengthUnit.Percent) image.intrinsicSize?.width ?: image.size.width
                else image.size.width
            }
            else -> child.blockImageWidth(box)
        }
    } ?: 0f

    private suspend fun measureRow(element: StyledElement, box: FlowBox, startOffset: Int): MeasuredTable? {
        val style = element.style
        val items = measureItems(element, box, startOffset)
        if (items.isEmpty()) return null
        val offset = items.last().content.endOffset
        val gap = style.columnGap.coerceAtLeast(0f)
        val rowGap = style.rowGap.coerceAtLeast(0f)
        val rows = flexRows(items, style, box.width, gap)
        if (rows.isEmpty()) return null
        val rowHeights = rows.map { row ->
            row.maxOfOrNull { item ->
                measureOuterHeight(item, finalWidth(item, box.width, row, gap))
            } ?: 0f
        }.toMutableList()
        // 子项需要跨页嵌套排版或单页嵌套格位已超过页高时，整行保持普通块流回退。
        if (items.any { it.nestedUnsupported }) return null
        if (items.any { it.page != null } && rowHeights.any { it > box.height + .01f }) return null
        val naturalHeight = rowHeights.sumOf { it.toDouble() }.toFloat() +
            rowGap * (rows.size - 1).coerceAtLeast(0)
        val declaredHeight = if (element.tag == "body" && style.height != null) box.height
        else style.resolveBoxHeight(box.width, naturalHeight, box.height)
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
            val positions = rowPositions(row, widths, style, box.width)
            for ((cellIndex, item) in row.withIndex()) {
                checkCancellation()
                val width = widths[cellIndex]
                val height = measureOuterHeight(item, width) -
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
                val cellLeft = positions[cellIndex]
                val rect = Rect(
                    cellLeft,
                    cellTop,
                    cellLeft + width + item.inset.left + item.inset.right,
                    cellTop + cellHeight,
                )
                cells += measuredCell(item, rect, rowIndex, cellIndex, width)
            }
        }
        val paintStyle = style.copy(backgroundColor = null, backgroundGradient = null, border = CssBorders(), margin = CssInsets())
        val tableElement = element.copy(style = paintStyle)
        val rowsMeasured = rows.mapIndexed { index, _ ->
            MeasuredTableRow(paintStyle, rowTops[index], rowHeights[index])
        }
        return MeasuredTable(
            tableElement, box.width, layoutHeight,
            listOf(0f), listOf(0f) + rowTops.drop(1) + rowEnd,
            rowHeights, rowsMeasured, cells, null, 0, 0f, startOffset, offset,
        )
    }

    private suspend fun measureColumn(
        element: StyledElement, box: FlowBox, startOffset: Int, containingWidth: Float,
    ): MeasuredTable? {
        val style = element.style
        val items = measureItems(element, box, startOffset)
        if (items.isEmpty()) return null
        val offset = items.last().content.endOffset
        val gap = style.rowGap.coerceAtLeast(0f)
        val widths = items.map { item -> columnItemWidth(item, style, box.width) }
        val measuredHeights = items.mapIndexed { index, item ->
            measureItem(item, widths[index]).height
        }.toMutableList()
        if (items.any { it.nestedUnsupported }) return null
        val outerHeights = items.indices.map { index ->
            val basis = flexBasisHeight(items[index])
            val contentHeight = items[index].element.style.resolveBoxHeight(
                items[index].containerWidth, measuredHeights[index], items[index].containerHeight,
            )
            (basis ?: contentHeight) + items[index].inset.top + items[index].inset.bottom +
                items[index].marginTop + items[index].marginBottom
        }.toMutableList()
        if (items.any { it.page != null } && outerHeights.any { it > box.height + .01f }) return null
        val naturalHeight = outerHeights.sumOf { it.toDouble() }.toFloat() + gap * (items.size - 1).coerceAtLeast(0)
        // 根盒显式高度已扣除内边距。仅声明最小高度时按包含块宽度换算百分比内边距。
        val root = element.tag == "body" || element.tag == "html"
        val declaredHeight = if (root && (style.height != null || style.minHeight == null)) box.height
        else style.resolveBoxHeight(containingWidth, naturalHeight, box.height)
        val layoutHeight = maxOf(naturalHeight, declaredHeight)
        val free = layoutHeight - naturalHeight
        if (free > 0f) {
            val grow = items.sumOf { it.element.style.flexGrow.toDouble() }.toFloat()
            if (grow > 0f) {
                for (index in outerHeights.indices) {
                    outerHeights[index] += free * items[index].element.style.flexGrow / grow
                }
            }
        } else if (free < 0f) {
            val shrinkTotal = items.indices.sumOf {
                (items[it].element.style.flexShrink * outerHeights[it]).toDouble()
            }.toFloat()
            if (shrinkTotal > 0f) {
                for (index in outerHeights.indices) {
                    outerHeights[index] = (outerHeights[index] +
                        free * (items[index].element.style.flexShrink * outerHeights[index]) / shrinkTotal)
                        .coerceAtLeast(0f)
                }
            }
        }
        val distribution = mainDistribution(style.justifyContent, max(0f, layoutHeight - outerHeights.sum()), items.size)
        val ordered = if (style.flexDirection == CssFlexDirection.ColumnReverse) {
            items.indices.reversed().toList()
        } else {
            items.indices.toList()
        }
        val tops = mutableMapOf<Int, Float>()
        var cursor = distribution.first
        for (index in ordered) {
            checkCancellation()
            tops[index] = cursor
            cursor += outerHeights[index] + gap + distribution.second
        }
        val cells = mutableListOf<MeasuredTableCell>()
        val rowTops = mutableListOf<Float>()
        for (index in items.indices) {
            checkCancellation()
            val item = items[index]
            val width = widths[index]
            val top = tops.getValue(index)
            rowTops += top
            val outerWidth = width + item.inset.left + item.inset.right + item.marginLeft + item.marginRight
            val free = (box.width - outerWidth).coerceAtLeast(0f)
            val left = when {
                item.autoLeft -> free / item.autoSides
                item.autoSides > 0 -> item.marginLeft
                style.alignItems == CssAlignItems.FlexEnd -> box.width - item.marginRight - outerWidth + item.marginLeft
                style.alignItems == CssAlignItems.Center -> (box.width - outerWidth) / 2f + item.marginLeft
                else -> item.marginLeft
            }.coerceAtLeast(0f)
            val cellHeight = outerHeights[index] - item.marginTop - item.marginBottom
            val rect = Rect(
                left, top + item.marginTop,
                left + width + item.inset.left + item.inset.right,
                top + item.marginTop + cellHeight,
            )
            cells += measuredCell(item, rect, index, 0, width)
        }
        val paintStyle = style.copy(backgroundColor = null, backgroundGradient = null, border = CssBorders(), margin = CssInsets())
        val tableElement = element.copy(style = paintStyle)
        val rows = items.indices.map { index ->
            MeasuredTableRow(paintStyle, rowTops[index], outerHeights[index])
        }
        return MeasuredTable(
            tableElement, box.width, layoutHeight,
            listOf(0f), listOf(0f) + rowTops.drop(1) + layoutHeight,
            outerHeights, rows, cells, null, 0, 0f, startOffset, offset,
        )
    }

    /** 每条弹性行先按伸缩后的宽度均分自动边距，剩余空间才交给主轴对齐。 */
    private fun rowPositions(row: List<FlexItem>, widths: List<Float>, style: CssStyle, container: Float): FloatArray {
        val gap = style.columnGap.coerceAtLeast(0f)
        val outer = FloatArray(row.size) { outerWidth(row[it], widths[it]) }
        val free = (container - outer.sum() - gap * (row.size - 1)).coerceAtLeast(0f)
        val sides = row.sumOf { it.autoSides }
        val share = if (sides == 0) 0f else free / sides
        val (start, extraGap) = mainDistribution(style.justifyContent, if (sides == 0) free else 0f, row.size)
        var cursor = start
        val positions = FloatArray(row.size)
        val indices = if (style.flexDirection == CssFlexDirection.RowReverse) row.indices.reversed() else row.indices
        for (index in indices) {
            checkCancellation()
            val item = row[index]
            positions[index] = cursor + if (item.autoLeft) share else item.marginLeft
            cursor += outer[index] + share * item.autoSides + gap + extraGap
        }
        return positions
    }

    private fun columnItemWidth(item: FlexItem, style: CssStyle, container: Float): Float {
        val css = item.element.style
        val available = (container - item.marginLeft - item.marginRight -
            item.inset.left - item.inset.right).coerceAtLeast(0f)
        val width = when {
            style.alignItems == CssAlignItems.Stretch && item.autoSides == 0 -> available
            css.width != null -> css.resolveBoxWidth(container)
            // 自动宽度的短内容保持自然宽度，长内容在扣除边距和边框后换行。
            else -> minOf(item.maxWidth, available)
        }
        val minimum = css.minWidth?.resolve(container) ?: 0f
        val maximum = css.maxWidth?.resolveOrNull(container) ?: Float.MAX_VALUE
        return width.coerceIn(minimum, maximum)
    }

    private fun flexBasisHeight(item: FlexItem): Float? {
        val basis = item.element.style.flexBasis?.resolve(item.containerHeight) ?: return null
        val inset = item.inset.top + item.inset.bottom
        return if (item.element.style.boxSizing == dev.composeepub.demo.css.CssBoxSizing.BorderBox) {
            (basis - inset).coerceAtLeast(0f)
        } else {
            basis
        }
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
        val maximum = css.maxWidth?.resolveOrNull(container) ?: Float.MAX_VALUE
        return content.coerceIn(minimum, maximum)
    }

    private suspend fun measureOuterHeight(item: FlexItem, width: Float): Float {
        val measured = measureItem(item, width).height
        val resolved = item.element.style.resolveBoxHeight(item.containerWidth, measured, item.containerHeight)
        return resolved + item.inset.top + item.inset.bottom + item.marginTop + item.marginBottom
    }

    /** 行高与格位共用终宽测量；有嵌套排版时只构流一次，不能反复推进计数器或原文。 */
    private suspend fun measureItem(item: FlexItem, width: Float): TableCellContentLayout {
        item.measured?.let { return it }
        val content = item.content
        if (width > 0 && item.element.needsNestedLayout()) {
            val box = FlowBox(0f, width, item.containerHeight, false)
            val nested = nestedContent(item.element, box, content.startOffset)
            if (nested != null && nested.endOffset == content.endOffset) item.page = nested
            else item.nestedUnsupported = true
        }
        val cell = if (content.cell.isImage()) content.fitImage(width) else content
        val result = item.page?.let { TableCellContentLayout(it.flowExtent, emptyList()) }
            ?: measureTableCellContent(cell, width, paragraphs, checkCancellation,
                maxLineHeight = viewportHeight - item.inset.top - item.inset.bottom, images = images, blockAtRoot = false)
        item.measured = result
        return result
    }

    private fun StyledElement.needsNestedLayout(): Boolean {
        checkCancellation()
        if (style.display == CssDisplay.Flex) return true
        if (style.display == CssDisplay.Block && source != StyledElementSource.Document && !isImage()) return true
        // 子块的背景和边框需要完整盒子，按文字行测量会把背景拆成逐行色块。
        return children.any { child ->
            if (child !is StyledElement || child.style.display == CssDisplay.None) return@any false
            val css = child.style
            val decorated = css.backgroundColor != null || css.border.horizontal > 0f || css.border.vertical > 0f
            css.display == CssDisplay.Block && (child.isImage() || decorated) || child.needsNestedLayout()
        }
    }

    private suspend fun measuredCell(item: FlexItem, rect: Rect, row: Int, column: Int, width: Float): MeasuredTableCell {
        val origin = rect.topLeft + Offset(item.inset.left, item.inset.top)
        val lines = measureItem(item, width).lines.map { it.translated(origin) }
        return MeasuredTableCell(
            row, column, 1, 1, rect, item.element.style, lines, item.content.startOffset, item.content.endOffset,
            item.content.paragraphs.isEmpty(), nestedFlex = item.page?.let { NestedFlex(it, origin) },
        )
    }

    /** 直接作为弹性子项的图片按分配后的宽度缩小，避免行内占位超出格宽而消失。 */
    private fun TableCellContent.fitImage(width: Float): TableCellContent {
        val block = paragraphs.singleOrNull() ?: return this
        val inline = block.paragraph.images.single()
        val image = inline.image
        if (image.size.width <= width) return this
        val resized = image.copy(size = image.size * (width / image.size.width))
        val paragraph = block.paragraph.copy(images = listOf(inline.copy(image = resized)))
        return copy(paragraphs = listOf(block.copy(paragraph = paragraph)))
    }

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

internal class NestedFlex(val page: ReaderPage, val origin: Offset)

private data class FlexInset(val left: Float, val right: Float, val top: Float, val bottom: Float)

private data class FlexItem(
    val element: StyledElement,
    val content: TableCellContent,
    val maxWidth: Float,
    val inset: FlexInset,
    val containerWidth: Float,
    val containerHeight: Float,
) {
    var measured: TableCellContentLayout? = null
    var page: ReaderPage? = null
    var nestedUnsupported = false
    val autoLeft = element.style.margin.left == autoMargin
    val autoSides = (if (autoLeft) 1 else 0) + (if (element.style.margin.right == autoMargin) 1 else 0)
    val marginLeft: Float get() = element.style.margin.left.resolve(containerWidth)
    val marginRight: Float get() = element.style.margin.right.resolve(containerWidth)
    val marginTop: Float get() = element.style.margin.top.resolve(containerWidth)
    val marginBottom: Float get() = element.style.margin.bottom.resolve(containerWidth)
}
