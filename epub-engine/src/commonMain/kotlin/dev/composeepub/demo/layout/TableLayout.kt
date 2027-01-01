package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.css.CssBorderCollapse
import dev.composeepub.demo.css.CssBoxAxis
import dev.composeepub.demo.css.CssBoxSizing
import dev.composeepub.demo.css.CssCaptionSide
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssLengthUnit
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTableLayout
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.CssVerticalAlign
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.CssWhiteSpace
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.isPercentBased
import dev.composeepub.demo.css.resolveBoxHeight
import kotlin.math.ceil
import kotlin.math.max

internal data class MeasuredTableRow(
    val style: CssStyle,
    val top: Float,
    val height: Float,
    val insetX: Float = 0f,
    val flexBaseline: Float? = null,
    val flexSource: String? = null,
    val continuation: Boolean = false,
)

internal data class MeasuredTableCell(
    val row: Int,
    val cellIndex: Int,
    val colspan: Int,
    val rowspan: Int,
    val rect: Rect,
    val style: CssStyle,
    val lines: List<TableCellLine>,
    val startOffset: Int,
    val endOffset: Int,
    val empty: Boolean,
    val sourcePath: List<Int>? = null,
    val contentTop: Float = 0f,
    val verticalInset: Float = 0f,
    val nestedFlex: NestedFlex? = null,
    val continues: Boolean = false,
    val nested: List<NestedTablePart> = emptyList(),
    val column: Int = 0,
) {
    val parts: List<CellPart> = if (nested.isEmpty()) lines else (lines + nested).sortedBy { it.rect.top }
}

internal data class MeasuredTable(
    val element: StyledElement,
    val width: Float,
    val height: Float,
    val columnXs: List<Float>,
    val rowYs: List<Float>,
    val rowHeights: List<Float>,
    val rows: List<MeasuredTableRow>,
    val cells: List<MeasuredTableCell>,
    val caption: MeasuredTableCaption? = null,
    val headerRowCount: Int,
    val headerHeight: Float,
    val startOffset: Int,
    val endOffset: Int,
    val flexBackdrop: CssStyle? = null,
    // 格位的视觉次序与原文不一致时，分页器只能在完整行组之间切分。
    val keepRows: Boolean = element.style.display == CssDisplay.Grid,
) {
    // 网格的 row 已经合并跨行和逆序项目。分页点只能放在完整行组之间，不能把同一行拆开。
    val gridBreaks: Set<Int> = if (element.style.display != CssDisplay.Grid) emptySet() else buildSet {
        for (cell in cells) {
            if (cell.style.breakBefore) add(cell.row)
            if (cell.style.breakAfter) add(cell.row + 1)
        }
    }
}

internal data class MeasuredTableCaption(
    val style: CssStyle,
    val rect: Rect,
    val lines: List<TableCellLine>,
    val bottom: Boolean,
    val empty: Boolean,
    val marginTop: Float = 0f,
    val marginBottom: Float = 0f,
) {
    /** 外边距只参与构流；rect 仍是背景与边框实际绘制的盒。 */
    val flowHeight: Float get() = marginTop + rect.height + marginBottom
}

/** 表格结构、两遍列宽、单元格行高与最终格位；分页和绘制只消费结果。 */
internal class TableLayout(
    private val paragraphs: ParagraphLayout,
    private val images: ChapterImages,
    private val checkCancellation: () -> Unit,
    private val viewportHeight: Int,
) {
    fun measure(table: StyledElement, box: FlowBox, startOffset: Int, fittedPanel: Boolean = false): MeasuredTable {
        var offset = startOffset
        val captionNode = table.children.filterIsInstance<StyledElement>().firstOrNull {
            it.tag == "caption" || it.style.display == CssDisplay.TableCaption
        }
        val captionContent = captionNode?.let {
            TableCellContentBuilder(offset, images, paragraphs, checkCancellation).build(it, box).also { content ->
                offset = content.endOffset
            }
        }
        val rows = table.tableRows()
        if (rows.isEmpty()) return emptyTable(table, startOffset, captionContent)
        val fitLabels = fittedPanel && rows.all { it.isLabelRow() }
        val slotInputs = rows.map { row -> row.cells.map { TableSlotInput(it.colspan, it.rowspan) } }
        val occupancyColumns = max(1, rows.sumOf { row -> row.cells.sumOf { max(1, it.colspan) } })
        val provisional = tableSlots(rows.size, occupancyColumns, slotInputs, checkCancellation)
        val columnCount = provisional.flatten().maxOfOrNull { it.endColumn } ?: 0
        if (columnCount == 0) return emptyTable(table, startOffset, captionContent)
        val slots = tableSlots(rows.size, columnCount, slotInputs, checkCancellation)
        val cellBuilders = mutableMapOf<Pair<Int, Int>, TableCellPrepared>()
        for ((rowIndex, row) in rows.withIndex()) {
            // 跨行格使用起始行的背景，和分页绘制保持一致。终宽重排也要沿用这层底色。
            val color = row.node.style.backgroundColor.takeIf { row.node.style.visibility == CssVisibility.Visible }
            val rowBox = if (color == null) box else box.copy(paintBackground = readerPaintBackground(box.paintBackground, color))
            for ((cellIndex, cell) in row.cells.withIndex()) {
                checkCancellation()
                val content = TableCellContentBuilder(offset, images, paragraphs, checkCancellation).build(cell.node, rowBox)
                offset = content.endOffset
                val style = cell.node.style
                val inset = cellInsets(style, table.style.borderCollapse == CssBorderCollapse.Collapse, box.width)
                val refit = imageLayout(content, rowBox)
                val limit = viewportHeight - inset.vertical - 2 * table.spacingY(box.width)
                val vertical = verticalCell(content, box.width, limit)
                val intrinsic = vertical?.intrinsic ?: cellIntrinsicWidths(content)
                val natural = vertical?.width ?: content.imageNaturalWidth() ?: intrinsic.maximum
                // 仅百分比图片需要窄宽探测。探测不能把同格定宽图或自然尺寸图的最小宽也压成 8px。
                val minimum = if (content.relativeImages && refit != null && table.style.tableLayout != CssTableLayout.Fixed)
                    max(content.fixedImageWidth, cellIntrinsicWidths(refit(8f)).minimum) else intrinsic.minimum
                val declared = style.minWidth?.takeUnless {
                    table.style.tableLayout == CssTableLayout.Fixed || fitLabels && cellIndex == 0 && cell.colspan == 1
                }
                    ?.let { CssBoxAxis(box.width, inset.horizontal, style.boxSizing).bound(it) } ?: 0f
                cellBuilders[rowIndex to cellIndex] = TableCellPrepared(
                    content, max(natural, declared) + inset.horizontal, max(minimum, declared) + inset.horizontal,
                    inset.horizontal, inset.vertical, inset.left, inset.top, inset.paintVertical, refit,
                    limit, images, vertical,
                )
            }
        }
        val gridRows = rows.mapIndexed { rowIndex, row ->
            row.cells.mapIndexed { cellIndex, cell ->
                val prepared = cellBuilders.getValue(rowIndex to cellIndex)
                TableCellInput(
                    naturalWidth = prepared.naturalWidth,
                    minWidth = prepared.minWidth,
                    preferredWidth = prepared.preferredWidth(),
                    colspan = cell.colspan,
                    rowspan = cell.rowspan,
                ) { width -> prepared.cellHeight(width, paragraphs, checkCancellation) }
            }
        }
        // ChapterLayout 传入已由 resolveBoxWidth 按真实父盒求值的内容宽；不能再次解算百分比或读取 calc 的占位 value。
        val tableWidthPx = box.width.takeIf { table.style.width != null }
        val spacingX = table.spacingX(box.width)
        val available = (box.width - spacingX * (columnCount + 1)).coerceAtLeast(0f)
        val reference = if (table.style.tableLayout == CssTableLayout.Fixed) box.width else available
        val columnDeclared = columnWidthDeclarations(table, rows.first().cells, columnCount, reference)
        val fixedColumns = if (table.style.tableLayout == CssTableLayout.Fixed) {
            measureFixedTableColumns(
                columnCount = columnCount,
                columnSpecified = columnDeclared,
                firstRow = rows.first().cells.mapIndexed { cellIndex, cell ->
                    FixedTableCellWidth(
                        cell.colspan,
                        cell.node.fixedWidth(box.width),
                        if (cell.node.style.boxSizing == CssBoxSizing.BorderBox) 0f
                        else cellBuilders.getValue(0 to cellIndex).horizontalInset,
                    )
                },
                tableWidthPx = tableWidthPx,
                containerWidth = box.width,
                borderSpacingX = spacingX,
                checkCancellation = checkCancellation,
            )
        } else {
            null
        }
        val spacingY = table.spacingY(box.width)
        val grid = measureTableGrid(
            rows = gridRows,
            columnSpecified = columnDeclared.map { it?.value },
            tableWidthPx = tableWidthPx,
            containerWidth = box.width,
            borderSpacingX = spacingX,
            borderSpacingY = spacingY,
            fixedColumns = fixedColumns,
            adjustRowHeights = { heights ->
                val height = box.definiteHeight ?: table.style.resolveBoxHeight(box.width, 0f)
                rows.fitHeights(heights, height, spacingY, checkCancellation)
            },
            checkCancellation = checkCancellation,
        )
        val measuredCells = mutableListOf<MeasuredTableCell>()
        for ((rowIndex, rowSlots) in grid.slots.withIndex()) {
            for (slot in rowSlots) {
                checkCancellation()
                val prepared = cellBuilders.getValue(slot.row to slot.cellIndex)
                val contentWidth = (slot.width - prepared.horizontalInset).coerceAtLeast(1f)
                val content = prepared.layout(contentWidth, paragraphs, checkCancellation)
                val style = rows[slot.row].cells[slot.cellIndex].node.style
                val align = style.cellAlignment(slot.height - prepared.paintVerticalInset - content.height)
                // 列声明、跨行占位和原文都按逻辑顺序处理，仅在放置时从右沿量起。
                val rect = if (table.style.direction == CssDirection.Rtl) {
                    slot.rect.copy(left = grid.tableWidth - slot.rect.right, right = grid.tableWidth - slot.rect.left)
                } else slot.rect
                val delta = Offset(rect.left + prepared.contentLeft, rect.top + prepared.contentTop + align)
                measuredCells += MeasuredTableCell(
                    slot.row, slot.cellIndex, slot.colspan, slot.rowspan, rect,
                    style,
                    content.lines.map { it.translated(delta) },
                    prepared.content.startOffset, prepared.content.endOffset,
                    prepared.content.paragraphs.isEmpty(), prepared.content.cell.sourcePath,
                    prepared.contentTop, prepared.verticalInset,
                    nested = content.nested.map { it.translated(delta) },
                    column = slot.startColumn,
                )
            }
        }
        val caption = captionContent?.let { content ->
            val inset = cellInsets(content.cell.style, table.style.borderCollapse == CssBorderCollapse.Collapse, box.width)
            val contentWidth = (grid.tableWidth - inset.horizontal).coerceAtLeast(1f)
            val fitted = imageLayout(content, box)?.invoke(contentWidth) ?: content
            val layout = measureTableCellContent(fitted, contentWidth, paragraphs, checkCancellation)
            val delta = Offset(inset.left, inset.top)
            MeasuredTableCaption(
                content.cell.style,
                Rect(0f, 0f, grid.tableWidth, layout.height + inset.vertical),
                layout.lines.map { it.translated(delta) },
                content.cell.style.captionSide == CssCaptionSide.Bottom,
                content.paragraphs.isEmpty(),
                content.cell.style.margin.top.resolve(grid.tableWidth),
                content.cell.style.margin.bottom.resolve(grid.tableWidth),
            )
        }
        val headerRows = rows.takeWhile { it.header }.size
        val headerHeight = grid.rowYs.getOrNull(headerRows) ?: 0f
        return MeasuredTable(
            table, grid.tableWidth, (grid.rowYs.lastOrNull() ?: 0f) + (caption?.flowHeight ?: 0f),
            grid.columnXs, grid.rowYs, grid.rowHeights,
            rows.mapIndexed { index, row ->
                MeasuredTableRow(row.node.style, grid.rowYs[index] + spacingY, grid.rowHeights[index], spacingX)
            },
            measuredCells, caption, headerRows, headerHeight, startOffset, offset,
        )
    }

    private fun emptyTable(
        table: StyledElement,
        startOffset: Int,
        caption: TableCellContent?,
    ) = MeasuredTable(
        table, 0f, 0f, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(),
        caption = caption?.let {
            MeasuredTableCaption(
                it.cell.style, Rect.Zero, emptyList(),
                it.cell.style.captionSide == CssCaptionSide.Bottom, it.paragraphs.isEmpty(),
            )
        },
        headerRowCount = 0, headerHeight = 0f, startOffset = startOffset, endOffset = caption?.endOffset ?: startOffset,
    )

    /** 有图片或行内盒的格按终宽重算，宽度相关的盒内换行仍以真实单元格内容宽为准。 */
    private fun imageLayout(content: TableCellContent, box: FlowBox): ((Float) -> TableCellContent)? {
        if (content.paragraphs.none { it.paragraph.images.isNotEmpty() || it.paragraph.boxes.isNotEmpty() }) return null
        return { width ->
            val builder = TableCellContentBuilder(content.startOffset, images, paragraphs, checkCancellation)
            val fitted = builder.build(content.cell, box.copy(left = 0f, width = width), fitImageBlocks = true)
            fitted.takeIf { it.endOffset == content.endOffset } ?: content
        }
    }

    // 百分比图独占单元格时，预排宽度来自整表，不能用它反推列宽。分列后仍按实际格宽等比排图。
    private fun TableCellContent.imageNaturalWidth(): Float? {
        if (!relativeImages) return null
        val paragraph = paragraphs.singleOrNull()?.paragraph ?: return null
        val item = paragraph.images.singleOrNull() ?: return null
        if (paragraph.text.text.any { it != '\uFFFC' && !it.isWhitespace() } || paragraph.boxes.isNotEmpty()) return null
        val width = item.image.intrinsicSize?.width ?: return null
        return width + item.margins.left + item.margins.right
    }

    /** 竖排格的行高决定每列横向占宽，文字沿确定格高或本页净高换列。 */
    private fun verticalCell(content: TableCellContent, reference: Float, limit: Float): VerticalCell? {
        val style = content.cell.style
        if (style.writingMode == CssWritingMode.HorizontalTb || content.paragraphs.isEmpty() ||
            content.paragraphs.any { it.innerContainer != null || it.style.writingMode != style.writingMode }
        ) return null
        val length = style.resolveBoxHeight(reference, limit).coerceAtMost(limit).coerceAtLeast(1f)
        val box = FlowBox(0f, reference, length, false, content.parentBackground)
        val columns = content.paragraphs.flatMap { block ->
            paragraphs.vertical(block.paragraph, block.style, box, length).initialColumns
        }
        if (columns.isEmpty()) return null
        return VerticalCell(columns, style.writingMode == CssWritingMode.VerticalRl)
    }

    private fun cellIntrinsicWidths(content: TableCellContent): IntrinsicWidths {
        var minimum = 0f
        var maximum = 0f
        for (paragraph in content.paragraphs) {
            checkCancellation()
            // 纯换行没有字形宽度，沿用单元格测高的最小宽度，避免零宽表格被整块跳过。
            if (paragraph.paragraph.text.text.let { it.isNotEmpty() && it.all { ch -> ch == '\n' } }) {
                minimum = max(minimum, 1f)
                maximum = max(maximum, 1f)
                continue
            }
            val widths = paragraphs.intrinsicWidths(paragraph.paragraph,
                paragraph.style.copy(textTransform = content.cell.style.textTransform, hyphens = content.cell.style.hyphens), table = true)
            minimum = max(minimum, widths.minimum)
            maximum = max(maximum, widths.maximum)
        }
        return IntrinsicWidths(minimum, maximum)
    }
}

private data class TableRowSource(val node: StyledElement, val cells: List<TableCellSource>, val header: Boolean)
private data class TableCellSource(
    val node: StyledElement,
    val colspan: Int,
    val rowspan: Int,
)

/** 被版心压窄的双栏说明表以不换行标签的自然宽度为下限，保留跨栏标题和右栏约束。 */
private fun TableRowSource.isLabelRow(): Boolean {
    if (cells.singleOrNull()?.colspan == 2) return true
    if (cells.size != 2 || cells.any { it.colspan != 1 || it.rowspan != 1 }) return false
    val label = cells.first().node.style
    return label.whiteSpace == CssWhiteSpace.NoWrap && label.width == null && label.minWidth != null
}

/** 跨行格已参与自然高度计算，不能再把它的声明高度算给起始行。 */
private fun List<TableRowSource>.fitHeights(
    heights: MutableList<Float>, target: Float, spacing: Float, checkCancellation: () -> Unit,
) {
    for ((i, row) in withIndex()) {
        val height = row.node.style.height ?: continue
        if (!height.isPercentBased()) heights[i] = max(heights[i], height.resolve(0f))
    }
    val extra = target - spacing * (size + 1) - heights.sum()
    if (extra <= 0f) return
    // 百分比以两端间距之间的整行组为基准，分配时还要扣除内部的行间距。
    val basis = target - 2 * spacing
    val preferred = FloatArray(size)
    val auto = mutableListOf<Int>()
    var remaining = basis
    for ((i, row) in withIndex()) {
        checkCancellation()
        val percent = row.percentageHeight(basis)
        if (percent == null) {
            auto += i
            continue
        }
        val wanted = percent.coerceIn(0f, remaining)
        remaining -= wanted
        preferred[i] = max(0f, wanted - heights[i])
    }
    val demand = preferred.sum()
    if (demand > 0f) {
        val scale = minOf(1f, extra / demand)
        for (i in indices) heights[i] += preferred[i] * scale
    }
    if (extra > demand) heights.shareRowSpace(auto.ifEmpty { indices.toList() }, extra - demand)
}

/** 无声明时返回空值，固定高度已计入自然高度，无需再分配百分比。 */
private fun TableRowSource.percentageHeight(basis: Float): Float? {
    fun CssLength.request() = if (isPercentBased()) resolve(basis) else 0f
    var percent = node.style.height?.request()
    for (cell in cells) {
        if (cell.rowspan != 1) continue
        val length = cell.node.style.height ?: continue
        percent = max(percent ?: 0f, length.request())
    }
    return percent
}

/** 优先加高无声明的行。所有行都有高度时，按现有行高比例扩展。 */
private fun MutableList<Float>.shareRowSpace(rows: List<Int>, extra: Float) {
    val total = rows.sumOf { this[it].toDouble() }.toFloat()
    for (i in rows) this[i] += extra * if (total > 0f) this[i] / total else 1f / rows.size
}

private data class CellInset(
    val horizontal: Float,
    val vertical: Float,
    val left: Float,
    val top: Float,
    val paintVertical: Float,
)

private class VerticalCell(private val columns: List<MeasuredLine>, private val rtl: Boolean) {
    val width = columns.sumOf { it.line.rect.width.toDouble() }.toFloat()
    val intrinsic = IntrinsicWidths(width, width)

    fun layout(available: Float): TableCellContentLayout {
        var x = if (rtl) available else 0f
        val lines = columns.map { column ->
            if (rtl) x -= column.line.rect.width
            val line = TableCellLine(column.line, column.images, column.sourceText).translated(Offset(x, 0f))
            if (!rtl) x += column.line.rect.width
            line
        }
        return TableCellContentLayout(lines.maxOf { it.rect.height }, lines)
    }
}

private class TableCellPrepared(
    val content: TableCellContent,
    val naturalWidth: Float,
    val minWidth: Float,
    val horizontalInset: Float,
    val verticalInset: Float,
    val contentLeft: Float,
    val contentTop: Float,
    val paintVerticalInset: Float,
    private val imageLayout: ((Float) -> TableCellContent)?,
    private val maxLineHeight: Float,
    private val images: ChapterImages,
    private val vertical: VerticalCell?,
) {
    private var lastWidth = Float.NaN
    private var lastLayout: TableCellContentLayout? = null

    fun layout(width: Float, paragraphs: ParagraphLayout, checkCancellation: () -> Unit): TableCellContentLayout {
        if (width == lastWidth) return requireNotNull(lastLayout)
        // 窄列的原生行框不足一字时会退回左对齐。只放宽文字测量，让字形在原内容盒中心换行。
        val minimum = minWidth - horizontalInset
        val style = content.cell.style
        val nativeWidth = when {
            width.toInt() < minimum && width + .001f >= minimum -> ceil(minimum).toInt()
            style.textAlign == CssTextAlign.Center && imageLayout == null && width < minOf(minimum, style.fontSize) ->
                ceil(minOf(minimum, style.fontSize)).toInt()
            else -> null
        }
        val fitted = imageLayout?.invoke(width) ?: content
        val result = if (fitted.paragraphs.any { it.innerContainer != null }) {
            NestedTableLayout(paragraphs, images, checkCancellation, maxLineHeight, width).measure(fitted)
        } else null
        val layout = vertical?.layout(width) ?: result ?: measureTableCellContent(fitted, width, paragraphs, checkCancellation, nativeWidth,
            maxLineHeight, images)
        lastWidth = width
        lastLayout = layout
        return layout
    }

    fun preferredWidth(): CssLength? {
        val style = content.cell.style
        val width = style.width ?: return null
        // 自动布局的百分比约束整列，定长内容盒才另加两侧内距和边框。
        if (style.boxSizing == CssBoxSizing.BorderBox || width.unit == CssLengthUnit.Percent ||
            width.calculation != null || width.value <= 0f) return width
        return CssLength(width.value + horizontalInset)
    }

    fun cellHeight(width: Float, paragraphs: ParagraphLayout, checkCancellation: () -> Unit): Float {
        val contentWidth = (width - horizontalInset).coerceAtLeast(1f)
        val measured = layout(contentWidth, paragraphs, checkCancellation).height
        val resolved = content.cell.style.resolveBoxHeight(width, measured)
        return maxOf(resolved, content.readerMinHeight(measured)) + verticalInset
    }
}

private fun StyledElement.tableRows(): List<TableRowSource> = buildList {
    for (child in children.filterIsInstance<StyledElement>()) {
        if (child.style.display == CssDisplay.None) continue
        when {
            child.tag == "caption" || child.style.display == CssDisplay.TableCaption -> Unit
            child.tag == "tr" || child.style.display == CssDisplay.TableRow -> add(row(child, header = false))
            child.tag in setOf("thead", "tbody", "tfoot") ||
                child.style.display in setOf(
                    CssDisplay.TableRowGroup, CssDisplay.TableHeaderGroup, CssDisplay.TableFooterGroup,
                ) -> {
                val header = child.tag == "thead" || child.style.display == CssDisplay.TableHeaderGroup
                for (row in child.children.filterIsInstance<StyledElement>()) {
                    if (row.style.display == CssDisplay.None) continue
                    if (row.tag == "tr" || row.style.display == CssDisplay.TableRow) add(row(row, header))
                }
            }
        }
    }
}

private fun row(node: StyledElement, header: Boolean): TableRowSource = TableRowSource(
    node,
    node.children.filterIsInstance<StyledElement>().mapNotNull { cell ->
        if (cell.style.display == CssDisplay.None) return@mapNotNull null
        if (cell.tag !in setOf("td", "th") && cell.style.display != CssDisplay.TableCell) return@mapNotNull null
        TableCellSource(cell, cell.spanAttribute("colspan"), cell.spanAttribute("rowspan"))
    },
    header,
)

private fun StyledElement.spanAttribute(name: String): Int =
    attributes[name]?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: 1

internal fun CssStyle.cellAlignment(free: Float): Float = when (verticalAlign) {
    CssVerticalAlign.Middle -> free.coerceAtLeast(0f) / 2f
    CssVerticalAlign.Bottom -> free.coerceAtLeast(0f)
    else -> 0f
}

private fun cellInsets(style: CssStyle, collapse: Boolean, reference: Float): CellInset {
    fun side(width: Float) = if (collapse) width / 2f else width
    val left = style.padding.left.resolve(reference) + side(style.border.left.effectiveWidth)
    val right = style.padding.right.resolve(reference) + side(style.border.right.effectiveWidth)
    val top = style.padding.top.resolve(reference) + side(style.border.top.effectiveWidth)
    val bottom = style.padding.bottom.resolve(reference) + side(style.border.bottom.effectiveWidth)
    // 冻结网格按半条合并边框测量，文字原点和垂直对齐仍消费完整边框。
    val paintBorder = if (collapse) .5f else 0f
    return CellInset(left + right, top + bottom,
        left + style.border.left.effectiveWidth * paintBorder,
        top + style.border.top.effectiveWidth * paintBorder,
        top + bottom + style.border.vertical * paintBorder)
}

private fun StyledElement.spacingX(reference: Float): Float =
    if (style.borderCollapse == CssBorderCollapse.Collapse) 0f
    else style.borderSpacing.horizontal.resolve(reference).coerceAtLeast(0f)

private fun StyledElement.spacingY(reference: Float): Float =
    if (style.borderCollapse == CssBorderCollapse.Collapse) 0f
    else style.borderSpacing.vertical.resolve(reference).coerceAtLeast(0f)

private fun columnWidthDeclarations(
    table: StyledElement,
    firstRow: List<TableCellSource>,
    columnCount: Int,
    reference: Float,
): List<FixedTableColumnWidth?> {
    val widths = MutableList<FixedTableColumnWidth?>(columnCount) { null }
    var column = 0
    for (child in table.children.filterIsInstance<StyledElement>()) {
        if (child.tag !in setOf("col", "colgroup")) continue
        val cols = if (child.tag == "col") listOf(child) else child.children.filterIsInstance<StyledElement>()
            .filter { it.tag == "col" }.ifEmpty { listOf(child) }
        for (col in cols) {
            val span = col.attributes["span"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1
            val width = col.fixedWidth(reference)
            repeat(minOf(span, columnCount - column)) { widths[column++] = width }
        }
    }
    if (table.style.tableLayout == CssTableLayout.Fixed) return widths
    column = 0
    for (cell in firstRow) {
        // 自动布局保留首行 calc 起始列契约，其余宽度按实际网格汇总。
        if (column < columnCount && widths[column] == null && cell.node.style.width?.calculation != null) {
            widths[column] = cell.node.fixedWidth(reference)
        }
        column += cell.colspan
    }
    return widths
}

private fun StyledElement.fixedWidth(reference: Float): FixedTableColumnWidth? =
    style.width?.let { width ->
        // Chrome 不用混合百分比和长度的比较函数分配列宽。纯百分比及视口已确定的长度仍可用。
        if (width.calculation?.mixedComparison == true) return null
        width.resolveOrNull(reference)?.let { value ->
            FixedTableColumnWidth(value, width.unit == CssLengthUnit.Percent, width.takeIf { it.calculation != null })
        }
    } ?: attributeWidth(attributes["width"], reference)

private fun attributeWidth(raw: String?, reference: Float): FixedTableColumnWidth? {
    val text = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val percent = text.endsWith("%")
    val value = text.removeSuffix("%").removeSuffix("px").toFloatOrNull() ?: return null
    return FixedTableColumnWidth(if (percent) reference * value / 100f else value, percent)
}
