package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.css.CssAlignContent
import dev.composeepub.demo.css.CssAlignItems
import dev.composeepub.demo.css.CssBackgroundPosition
import dev.composeepub.demo.css.CssBorders
import dev.composeepub.demo.css.CssBoxAxis
import dev.composeepub.demo.css.CssBoxSizing
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFlexDirection
import dev.composeepub.demo.css.CssFlexWrap
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssInsets
import dev.composeepub.demo.css.CssJustifyContent
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssLengthUnit
import dev.composeepub.demo.css.CssPosition
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssWhiteSpace
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.alignSelf
import dev.composeepub.demo.css.grid
import dev.composeepub.demo.css.autoMargin
import dev.composeepub.demo.css.isPercentBased
import dev.composeepub.demo.css.overflow
import dev.composeepub.demo.css.positionOffsets
import dev.composeepub.demo.css.zIndex
import dev.composeepub.demo.css.resolveContentWidth
import dev.composeepub.demo.css.resolveBoxHeight
import kotlin.math.ceil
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
    private val nestedContent: (suspend (StyledElement, FlowBox, Int, Int, BoxInsets?) -> List<ReaderPage>)? = null,
) {
    suspend fun measure(
        element: StyledElement, box: FlowBox, startOffset: Int, containingWidth: Float = box.width,
    ): MeasuredTable? {
        val style = element.style
        val backdrop = element.flexBackdrop()
        val flow = if (backdrop == null) element else element.copy(children = element.children.drop(1))
        val source = flow.mixedImageSource(box, startOffset)
        val items = measureItems(flow, box, startOffset, source?.let { InlineItems(it) })
        items.forEach { it.needsPages = it.element.needsNestedLayout() }
        val nested = items.any { it.needsPages }
        val table = if (style.display == CssDisplay.Grid) {
            measureGrid(flow, box, items) { item, width -> if (nested) prepareNested(item, width) }
        } else when (style.flexDirection) {
            CssFlexDirection.Row, CssFlexDirection.RowReverse -> measureRow(flow, box, items, containingWidth) { item, width ->
                if (nested) prepareNested(item, width)
            }
            CssFlexDirection.Column, CssFlexDirection.ColumnReverse ->
                measureColumn(flow, box, items, containingWidth) { item, width ->
                    if (nested) prepareNested(item, width)
                }
        }
        val result = when {
            table == null -> return null
            items.any { it.pages.size > 1 } -> {
                if (style.height != null || style.flexWrap == CssFlexWrap.WrapReverse) return null
                table.fragmentFlexRows(items, checkCancellation)
            }
            source != null -> table.withInlineSource(source)
            else -> table
        }
        return if (backdrop == null) result else result.copy(flexBackdrop = backdrop)
    }

    /** 复用外格已经分配的段间换行和图文锚点，伸缩后仍由内表分页器按真实余高逐行拆分。 */
    fun measureCell(
        element: StyledElement, box: FlowBox, blocks: List<TableCellParagraph>, limit: Int, containingWidth: Float,
    ): MeasuredTable? {
        val starts = blocks.indices.filter { blocks[it].flexChild != null }
        val visible = element.children.count {
            it is StyledElement && it.style.display != CssDisplay.None || it is StyledText && it.text.isNotBlank()
        }
        if (starts.firstOrNull() != 0 || starts.size != visible) return null
        val items = starts.mapIndexed { index, first ->
            checkCancellation()
            val child = checkNotNull(blocks[first].flexChild)
            val end = starts.getOrNull(index + 1) ?: blocks.size
            val parts = blocks.subList(first, end)
            val content = TableCellContent(child, parts, parts.first().paragraph.firstOffset,
                blocks.getOrNull(end)?.paragraph?.firstOffset ?: limit, 0f, false)
            val intrinsic = parts.maxOf { it.flexContentWidth() }
            FlexItem(content, intrinsic, BoxInsets(child.style, box.width), box, child.style)
        }
        if (element.style.display == CssDisplay.Grid) return measureGrid(element, box, items) { _, _ -> }
        return when (element.style.flexDirection) {
            CssFlexDirection.Row, CssFlexDirection.RowReverse -> measureRow(element, box, items, containingWidth) { _, _ -> }
            CssFlexDirection.Column, CssFlexDirection.ColumnReverse ->
                measureColumn(element, box, items, containingWidth) { _, _ -> }
        }
    }

    /** 纯图子项单测时不占原文，和文字同段时图片却占一个码元。按整段确定来源再分配格位。 */
    private fun StyledElement.mixedImageSource(box: FlowBox, offset: Int): InlineParagraph? {
        if (children.none { it is StyledElement && it.isImage() && it.style.display == CssDisplay.Inline }) return null
        if (!supportsInlineBoxContent(checkCancellation)) return null
        val content = TableCellContentBuilder(offset, images, paragraphs, checkCancellation, blockAtRoot = false)
            .build(this, box)
        return content.paragraphs.singleOrNull()?.paragraph?.takeIf { it.sourceText.isNotEmpty() }
    }

    /** 宿主只消费一次原文。子项用同一段落的 DOM 偏移，保留项目之间的折叠空白和图片锚点。 */
    fun measureInline(element: StyledElement, parent: FlowBox, inner: FlowBox, source: InlineParagraph): MeasuredTable? {
        val style = element.style
        val column = style.isColumn
        val offsets = InlineItems(source)
        var box = inner
        var items = measureItems(element, box, source.firstOffset, offsets)
        if (items.isEmpty()) return null
        if (style.width == null) {
            val preferred = if (column) {
                items.maxOf { it.maxWidth + it.horizontalExtras }
            } else {
                items.sumOf { item ->
                    val size = FlexSize(item, vertical = false)
                    val auto = if (size.style.flexGrow > 0f && size.style.width == null) item.maxWidth else 0f
                    (maxOf(size.target, minOf(auto, size.maximum)) + size.fixed).toDouble()
                }.toFloat() + style.columnGap * (items.size - 1)
            }
            val inset = BoxInsets(style, parent.width)
            val width = style.resolveContentWidth(parent.width, inset.left + inset.right, minOf(preferred, inner.width))
            if (width != box.width) {
                box = box.copy(width = width)
                items = measureItems(element, box, source.firstOffset, offsets)
            }
        }
        // 样式阶段只放行无需嵌套块分页的子项。
        return if (column) {
            measureColumn(element, box, items, parent.width) { _, _ -> }
        } else measureRow(element, box, items, parent.width) { _, _ -> }
    }

    /** 子项可能以多层标签开头，按首个真实来源定位。复用宿主的盒，避免每层重新测量整棵子树。 */
    private inner class InlineItems(private val source: InlineParagraph) {
        val boxes = buildMap {
            for (box in source.boxes) box.domPath?.let { put(it, box) }
        }
        private val offsets = buildMap {
            for (run in source.sourceRuns) {
                checkCancellation()
                getOrPut(run.domPath) { run.firstOffset }
            }
            for (marker in source.sourceMarkers) marker.domPath?.let { put(it, marker.firstOffset) }
        }

        private fun firstOffset(node: StyledNode): Int? = when (node) {
            is StyledText -> offsets[node.sourcePath]
            is StyledElement -> offsets[node.sourcePath] ?: node.children.firstNotNullOfOrNull { firstOffset(it) }
        }

        fun start(item: StyledElement): Int? {
            val start = firstOffset(item) ?: return null
            val space = source.sourceText.getOrNull(start - source.firstOffset) == ' '
            val preserve = item.style.whiteSpace in setOf(CssWhiteSpace.Pre, CssWhiteSpace.PreWrap)
            // 子项单独构流时会去掉首个折叠空格，其码元仍属于宿主段落。
            return if (space && !preserve) start + 1 else start
        }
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
    private fun measureItems(
        element: StyledElement, box: FlowBox, startOffset: Int, inline: InlineItems? = null,
    ): List<FlexItem> {
        var offset = startOffset
        return element.children.mapNotNull { child ->
            checkCancellation()
            val item = when (child) {
                is StyledElement -> when {
                    child.style.display == CssDisplay.None -> return@mapNotNull null
                    child.style.isInlineFlex -> child.wrapInlineFlex(inline?.boxes?.get(child.sourcePath), box.width, element.style.isColumn)
                    else -> child
                }
                is StyledText -> {
                    if (child.text.isBlank()) return@mapNotNull null
                    StyledElement("reader-anonymous", emptyMap(), element.style.anonymousStyle(), listOf(child))
                }
            }
            offset = inline?.start(item) ?: offset
            val content = TableCellContentBuilder(offset, images, paragraphs, checkCancellation, blockAtRoot = false)
                .build(item, box, measuredBoxes = inline?.boxes.orEmpty())
            offset = content.endOffset
            val width = content.paragraphs.maxOfOrNull { it.flexContentWidth(element.style.isInlineFlex) } ?: 0f
            val imageWidth = if (item.style.width == null) item.blockImageWidth(box) else 0f
            FlexItem(content, maxOf(width, imageWidth), BoxInsets(item.style, box.width), box,
                (child as? StyledElement)?.style ?: item.style)
        }
    }

    private fun CssStyle.anonymousStyle() = copy(
        display = CssDisplay.Block, margin = CssInsets(), padding = CssInsets(), border = CssBorders(),
        width = null, height = null, maxWidth = null, minWidth = null, maxHeight = null, minHeight = null,
        flexGrow = 0f, flexShrink = 1f, flexBasis = null, backgroundColor = null,
        backgroundGradient = null, backgroundImageUrl = null, borderImage = null,
        backgroundPosition = CssBackgroundPosition(), opacity = 1f, transforms = emptyList(),
        filters = emptyList(), backdropFilters = emptyList(), clipPath = null,
    )

    /** 格位只负责分配空间，嵌套的行内盒自行绘制边框、背景和内容。 */
    private fun StyledElement.wrapInlineFlex(box: InlineBox?, reference: Float, column: Boolean): StyledElement {
        val extras = style.inlineFlexExtras(reference)
        fun outer(length: CssLength?) = length?.resolveOrNull(reference)?.let { CssLength(it + extras) }
        val wrapper = style.anonymousStyle().copy(
            flexGrow = style.flexGrow, flexShrink = style.flexShrink,
            flexBasis = if (column) style.flexBasis else outer(style.flexBasis),
            width = outer(style.width), maxWidth = outer(style.maxWidth),
            minWidth = outer(style.minWidth) ?: box?.let { CssLength(it.outerWidth) },
        )
        return StyledElement("reader-anonymous", emptyMap(), wrapper, listOf(this))
    }

    private fun CssStyle.inlineFlexExtras(reference: Float): Float {
        val margins = margin.left.resolve(reference) + margin.right.resolve(reference)
        return if (boxSizing == CssBoxSizing.BorderBox) margins
            else margins + padding.left.resolve(reference) + padding.right.resolve(reference) + border.horizontal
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

    /** 网格复用格内图文测量与命中，轨道和分页组独立于弹性分配。 */
    private inline fun measureGrid(
        element: StyledElement, box: FlowBox, items: List<FlexItem>, prepare: (FlexItem, Float) -> Unit,
    ): MeasuredTable? {
        if (items.isEmpty() || element.style.grid == null) return null
        val layout = GridLayout(element.style, box)
        if (!layout.place(items, checkCancellation)) return null
        val fitted = items.mapIndexed { index, item -> layout.fit(item, index) }
        val widths = fitted.map { layout.width(it) }
        val heights = fitted.mapIndexed { index, item ->
            checkCancellation()
            val width = widths[index]
            if (width <= 0f && item.content.paragraphs.isNotEmpty()) return null
            prepare(item, width)
            if (item.nestedUnsupported || item.pages.size > 1) return null
            measureOuterHeight(item, width)
        }
        layout.measureRows(heights)
        val groups = layout.groups()
        if (groups.any { it.height > viewportHeight - box.pageInsets + .01f }) return null
        var row = 0
        val cells = fitted.mapIndexed { index, item ->
            val band = layout.band(index)
            // 格位裁剪会丢失换行后的文字，交给普通块流重新分页。
            if (heights[index] > band.height + .01f && item.content.paragraphs.isNotEmpty()) return null
            while (row < groups.lastIndex && groups[row + 1].top <= band.top) row++
            val width = widths[index]
            item.heightBasis = band.height
            val rect = rowRect(item, band, layout.left(item, index, width), width)
            val contentHeight = (rect.height - item.topInset - item.bottomInset).coerceAtLeast(0f)
            if (item.element.hasRelativeHeightChild()) {
                item.refitHeight(width, contentHeight, prepare)
                if (item.nestedUnsupported || item.pages.size > 1) return null
            }
            measuredCell(item, rect, row, index, width)
        }
        val height = maxOf(groups.last().top + groups.last().height, box.definiteHeight ?: 0f)
        val painted = element.forFlexCells()
        return MeasuredTable(painted, box.width, height, listOf(0f), groups.map { it.top } + height,
            groups.map { it.height }, groups, cells, null, 0, 0f, items.first().content.startOffset, items.last().content.endOffset)
    }

    private inline fun measureRow(
        element: StyledElement, box: FlowBox, items: List<FlexItem>, containingWidth: Float,
        prepare: (FlexItem, Float) -> Unit,
    ): MeasuredTable? {
        val style = element.style
        if (items.isEmpty()) return null
        val gap = style.columnGap.coerceAtLeast(0f)
        val rowGap = style.rowGap.coerceAtLeast(0f)
        val rows = flexLines(items.map { FlexSize(it, vertical = false) }, style, box.width, gap)
        val painted = element.forFlexCells()
        val bands = rows.map { row ->
            distribute(row, box.width - gap * (row.size - 1))
            for (size in row) {
                if (style.height != null && style.flexWrap == CssFlexWrap.NoWrap) size.item.stretchHeight(style)
                prepare(size.item, size.target)
            }
            measureBand(row, painted.style)
        }
        // 不可拆分的格位仍需整体落页。
        if (items.any { it.nestedUnsupported }) return null
        if (items.any { it.page != null } && bands.any { it.height > box.height + .01f }) return null
        val natural = bands.sumOf { it.height.toDouble() }.toFloat() + rowGap * (rows.size - 1)
        val height = maxOf(natural, if (style.height != null) box.height else style.resolveBoxHeight(containingWidth, natural, box.height))
        val measured = positionRows(painted.style, bands, height - natural, rowGap)
        // 只反向定位整行。倒置行列表会让尾行先消费原文，超页时尤其会破坏页间偏移。
        val reverse = !style.isInlineFlex && style.flexWrap == CssFlexWrap.WrapReverse &&
            height <= viewportHeight - box.pageInsets + .01f
        val cells = rows.flatMapIndexed { index, row ->
            val band = if (reverse) measured[index].mirrored(height) else measured[index]
            rowCells(row, band, if (reverse) 0 else index, box.width)
        }
        val groups = if (reverse) listOf(MeasuredTableRow(painted.style, 0f, height)) else measured
        val end = groups.last().top + groups.last().height
        return MeasuredTable(
            painted, box.width, height, listOf(0f), listOf(0f) + groups.drop(1).map { it.top } + end,
            groups.map { it.height }, groups, cells, null, 0, 0f, cells.first().startOffset, cells.last().endOffset,
            keepRows = reverse,
        )
    }

    private fun MeasuredTableRow.mirrored(container: Float) = copy(top = container - top - height)

    private fun StyledElement.forFlexCells() = copy(style = style.copy(
        display = if (style.display == CssDisplay.Grid) CssDisplay.Grid else CssDisplay.Flex,
        backgroundColor = null, backgroundGradient = null, border = CssBorders(), margin = CssInsets(),
    ))

    /** 同行基线两侧分别取最大外沿距离，避免上方大字和下方留白相互挤压。 */
    private fun measureBand(row: List<FlexSize>, style: CssStyle): MeasuredTableRow {
        var height = 0f
        var ascent: Float? = null
        var descent = 0f
        for (size in row) {
            val item = size.item
            val outer = measureOuterHeight(item, size.target)
            height = maxOf(height, outer)
            if (item.autoVerticalSides > 0 || item.alignment(style) != CssAlignItems.Baseline) continue
            val baseline = item.firstBaseline(outer)
            item.baseline = baseline
            ascent = maxOf(ascent ?: baseline, baseline)
            descent = maxOf(descent, outer - baseline)
        }
        return MeasuredTableRow(style, 0f, maxOf(height, (ascent ?: 0f) + descent), flexBaseline = ascent)
    }

    private fun FlexItem.firstBaseline(outer: Float): Float {
        // 独立图片的占位行没有文字基线，直接取图片盒底部。
        if (element.isImage()) return outer - marginBottom
        val nested = page
        val line = if (nested == null) measured?.lines?.firstOrNull()?.line else
            listOfNotNull(nested.lines.firstOrNull(), nested.tableLines.firstOrNull()).minByOrNull { it.rect.top }
        // 无文字行的替换盒以底部边框合成基线。
        return if (line == null) outer - marginBottom else marginTop + topInset + line.baseline
    }

    private fun positionRows(style: CssStyle, bands: List<MeasuredTableRow>, free: Float, gap: Float): List<MeasuredTableRow> {
        val (start, extraGap, stretch) = if (bands.size == 1) Triple(0f, 0f, free)
            else crossDistribution(style.alignContent, free, bands.size)
        val shift = if (style.flexWrap == CssFlexWrap.WrapReverse) stretch else 0f
        var top = start
        return bands.map { band ->
            val row = band.copy(top = top, height = band.height + stretch, flexBaseline = band.flexBaseline?.plus(shift))
            top += row.height + gap + extraGap
            row
        }
    }

    private fun rowCells(
        row: List<FlexSize>, band: MeasuredTableRow, index: Int, container: Float,
    ): List<MeasuredTableCell> {
        val positions = rowPositions(row, band.style, container)
        return row.mapIndexed { column, size ->
            checkCancellation()
            val item = size.item
            val width = size.target
            val rect = rowRect(item, band, positions[column], width)
            measuredCell(item, rect, index, column, width)
        }
    }

    private fun rowRect(item: FlexItem, band: MeasuredTableRow, left: Float, width: Float): Rect {
        val css = item.element.style
        val align = item.alignment(band.style)
        val outer = measureOuterHeight(item, width)
        val available = band.height - item.marginTop - item.marginBottom
        var height = outer - item.marginTop - item.marginBottom
        if (align == CssAlignItems.Stretch && css.height == null && item.autoVerticalSides == 0) {
            val inset = item.topInset + item.bottomInset
            val stretched = css.resolveBoxHeight(item.containerWidth, available - inset, item.heightBasis)
            height = maxOf(height, stretched + inset)
        }
        val free = (available - height).coerceAtLeast(0f)
        val reverse = band.style.flexWrap == CssFlexWrap.WrapReverse
        val baseline = item.baseline
        val offset = when {
            baseline != null -> checkNotNull(band.flexBaseline) - baseline
            item.autoTop -> free / item.autoVerticalSides
            item.autoVerticalSides > 0 -> 0f
            align == CssAlignItems.Center -> free / 2f
            (align == CssAlignItems.FlexEnd) != reverse -> free
            else -> 0f
        }
        val top = band.top + item.marginTop + offset
        return Rect(left, top, left + width + item.inset.left + item.inset.right, top + height)
    }

    private inline fun measureColumn(
        element: StyledElement, box: FlowBox, items: List<FlexItem>, containingWidth: Float,
        prepare: (FlexItem, Float) -> Unit,
    ): MeasuredTable? {
        val style = element.style
        if (items.isEmpty()) return null
        val gap = style.rowGap.coerceAtLeast(0f)
        val wrap = !style.isInlineFlex && style.flexWrap != CssFlexWrap.NoWrap && style.height != null
        val widths = items.map { item -> columnItemWidth(item, style, box.width, stretch = !wrap) }
        val sizes = items.mapIndexed { index, item ->
            prepare(item, widths[index])
            measureItem(item, widths[index])
            FlexSize(item, vertical = true)
        }
        if (items.any { it.nestedUnsupported }) return null
        if (wrap) {
            val columns = flexLines(sizes, style, box.height, gap)
            return wrappedColumns(element, box, columns, prepare)
        }
        val gaps = gap * (items.size - 1)
        val naturalHeight = sizes.sumOf { it.outer.toDouble() }.toFloat() + gaps
        val target = element.columnHeight(box, containingWidth, naturalHeight)
        distribute(sizes, target - gaps)
        if (style.height != null) refitColumnHeights(sizes, widths, prepare)
        if (items.any { it.nestedUnsupported }) return null
        if (items.any { it.page != null } && sizes.any { it.outer > box.height + .01f }) return null
        return columnTable(element, box, sizes, widths, target)
    }

    /** 定高纵列按自然宽度分配横向空间，各列独立伸缩。容不下一页时交回普通流分页。 */
    private inline fun wrappedColumns(
        element: StyledElement, box: FlowBox, columns: List<List<FlexSize>>, prepare: (FlexItem, Float) -> Unit,
    ): MeasuredTable? {
        if (box.height > viewportHeight - box.pageInsets + .01f) return null
        val painted = element.forFlexCells()
        val style = painted.style
        val gap = style.columnGap.coerceAtLeast(0f)
        val spans = columns.map { column ->
            column.maxOf { columnItemWidth(it.item, style, box.width, stretch = false) + it.item.horizontalExtras }
        }
        val free = box.width - spans.sum() - gap * (columns.size - 1)
        if (free < -.01f) return null
        val (start, spacing, stretch) = crossDistribution(style.alignContent, free.coerceAtLeast(0f), columns.size)
        val reverse = (style.direction == CssDirection.Rtl) != (style.flexWrap == CssFlexWrap.WrapReverse)
        val cells = mutableListOf<MeasuredTableCell>()
        var cursor = start
        for ((index, column) in columns.withIndex()) {
            val width = spans[index] + stretch
            val left = if (reverse) box.width - cursor - width else cursor
            val area = Rect(left, 0f, left + width, box.height)
            cells += wrappedColumnCells(column, style, area, prepare) ?: return null
            cursor += width + spacing + gap
        }
        val row = MeasuredTableRow(style, 0f, box.height)
        return MeasuredTable(painted, box.width, box.height, listOf(0f), listOf(0f, box.height),
            listOf(box.height), listOf(row), cells, null, 0, 0f, cells.first().startOffset, cells.last().endOffset,
            keepRows = true)
    }

    private inline fun wrappedColumnCells(
        column: List<FlexSize>, style: CssStyle, area: Rect, prepare: (FlexItem, Float) -> Unit,
    ): List<MeasuredTableCell>? {
        val gap = style.rowGap.coerceAtLeast(0f)
        val widths = column.map { columnItemWidth(it.item, style, area.width) }
        val sizes = column.mapIndexed { i, size ->
            val item = size.item
            if (widths[i] == columnItemWidth(item, style, item.containerWidth, stretch = false)) return@mapIndexed size
            item.measured = null
            prepare(item, widths[i])
            measureItem(item, widths[i])
            FlexSize(item, vertical = true)
        }
        val room = area.height - gap * (sizes.size - 1)
        distribute(sizes, room)
        refitColumnHeights(sizes, widths, prepare)
        if (sizes.any { it.item.nestedUnsupported || it.item.pages.size > 1 }) return null
        val free = room - sizes.sumOf { it.outer.toDouble() }.toFloat()
        if (free < -.01f) return null
        val bands = positionColumn(style, sizes, free.coerceAtLeast(0f), gap)
        return sizes.mapIndexed { i, size ->
            checkCancellation()
            val band = if (style.flexDirection == CssFlexDirection.ColumnReverse) bands[i].mirrored(area.height) else bands[i]
            val rect = columnRect(size.item, widths[i], band, area.width).translate(area.left, 0f)
            measuredCell(size.item, rect, 0, i, widths[i])
        }
    }

    private fun columnTable(
        element: StyledElement, box: FlowBox, sizes: List<FlexSize>, widths: List<Float>, target: Float,
    ): MeasuredTable? {
        val painted = element.forFlexCells()
        val gap = painted.style.rowGap.coerceAtLeast(0f)
        val used = sizes.sumOf { it.outer.toDouble() }.toFloat() + gap * (sizes.size - 1)
        val height = maxOf(used, target)
        // 反向列只在单页内移动格位，原文和命中仍按文档顺序。行内盒另由宿主处理反向。
        val reverse = element.style.flexDirection == CssFlexDirection.ColumnReverse && !element.style.isInlineFlex
        if (reverse && (height > viewportHeight - box.pageInsets + .01f || sizes.any { it.item.pages.size > 1 })) return null
        val bands = positionColumn(painted.style, sizes, height - used, gap)
        val rows = if (reverse) listOf(MeasuredTableRow(painted.style, 0f, height)) else bands
        val cells = sizes.mapIndexed { index, size ->
            checkCancellation()
            val band = bands[index]
            val row = if (reverse) band.mirrored(height) else band
            val rect = columnRect(size.item, widths[index], row, box.width)
            measuredCell(size.item, rect, if (reverse) 0 else index, if (reverse) index else 0, widths[index])
        }
        return MeasuredTable(
            painted, box.width, height, listOf(0f), listOf(0f) + rows.drop(1).map { it.top } + height,
            rows.map { it.height }, rows, cells, null, 0, 0f, cells.first().startOffset, cells.last().endOffset,
            keepRows = reverse,
        )
    }

    private fun positionColumn(style: CssStyle, sizes: List<FlexSize>, free: Float, gap: Float): List<MeasuredTableRow> {
        // 与横向主轴一致，伸缩后的余量先均分给每条自动边，行高仍只包含固定外距。
        val sides = sizes.sumOf { it.item.autoVerticalSides }
        val share = if (sides == 0) 0f else free / sides
        val (start, spacing) = mainDistribution(style.justifyContent, if (sides == 0) free else 0f, sizes.size)
        var cursor = start
        return sizes.map { size ->
            val autoStart = if (style.flexDirection == CssFlexDirection.ColumnReverse) size.item.autoBottom else size.item.autoTop
            val top = if (autoStart) cursor + share else cursor
            cursor += size.outer + share * size.item.autoVerticalSides + gap + spacing
            MeasuredTableRow(style, top, size.outer)
        }
    }

    /** 纵向伸缩先求自然高。仅依赖父高且基准发生变化的子树需要按最终内容高重排。 */
    private inline fun refitColumnHeights(
        sizes: List<FlexSize>, widths: List<Float>, prepare: (FlexItem, Float) -> Unit,
    ) {
        sizes.forEachIndexed { index, size ->
            val item = size.item
            if (!item.element.hasRelativeHeightChild() || item.contentBox(widths[index]).height == size.target) {
                return@forEachIndexed
            }
            item.refitHeight(widths[index], size.target, prepare)
        }
    }

    private inline fun FlexItem.refitHeight(width: Float, target: Float, prepare: (FlexItem, Float) -> Unit) {
        allocatedHeight = target
        measured = null
        if (page != null) prepare(this, width)
    }

    private fun StyledElement.hasRelativeHeightChild(): Boolean = children.any { child ->
        checkCancellation()
        if (child !is StyledElement || child.style.display == CssDisplay.None) return@any false
        val css = child.style
        css.height.isPercentBased() || css.minHeight.isPercentBased() || css.maxHeight.isPercentBased() ||
            css.display == CssDisplay.Inline && child.hasRelativeHeightChild()
    }

    /** 百分比缩进依赖分配后的宽度，不参与弹性项的自然宽计算。 */
    private fun TableCellParagraph.flexContentWidth(inlineFlex: Boolean = false): Float {
        val indent = style.textIndentLength
        val fixed = if (indent.isPercentBased()) 0f else indent.resolve(0f)
        return paragraphs.intrinsicWidths(paragraph, style, firstLineIndent = fixed, inlineFlex = inlineFlex).maximum
    }

    /** 显式高度已扣除内边距。未定高的页面根允许长正文自然跨页。 */
    private fun StyledElement.columnHeight(box: FlowBox, containingWidth: Float, natural: Float): Float = when {
        style.height != null -> box.height
        (tag == "body" || tag == "html") && style.minHeight == null && style.maxHeight == null -> maxOf(box.height, natural)
        else -> style.resolveBoxHeight(containingWidth, natural, box.height)
    }

    private fun columnRect(item: FlexItem, width: Float, row: MeasuredTableRow, container: Float): Rect {
        val free = (container - width - item.horizontalExtras).coerceAtLeast(0f)
        val align = item.alignment(row.style)
        val reverse = (row.style.direction == CssDirection.Rtl) != (row.style.flexWrap == CssFlexWrap.WrapReverse)
        val left = when {
            item.autoLeft -> free / item.autoSides
            item.autoSides > 0 -> item.marginLeft
            align == CssAlignItems.Center -> free / 2f + item.marginLeft
            (align == CssAlignItems.FlexEnd) != reverse -> free + item.marginLeft
            else -> item.marginLeft
        }.coerceAtLeast(0f)
        return Rect(left, row.top + item.marginTop, left + width + item.inset.left + item.inset.right,
            row.top + row.height - item.marginBottom)
    }

    /** 每条弹性行先按伸缩后的宽度均分自动边距，剩余空间才交给主轴对齐。 */
    private fun rowPositions(row: List<FlexSize>, style: CssStyle, container: Float): FloatArray {
        val gap = style.columnGap.coerceAtLeast(0f)
        val outer = FloatArray(row.size) { row[it].outer }
        val free = (container - outer.sum() - gap * (row.size - 1)).coerceAtLeast(0f)
        val sides = row.sumOf { it.item.autoSides }
        val share = if (sides == 0) 0f else free / sides
        val (start, extraGap) = mainDistribution(style.justifyContent, if (sides == 0) free else 0f, row.size)
        var cursor = start
        val positions = FloatArray(row.size)
        val reversed = (style.flexDirection == CssFlexDirection.RowReverse) != (style.direction == CssDirection.Rtl)
        for (index in row.indices) {
            checkCancellation()
            val item = row[index].item
            val extent = outer[index] + share * item.autoSides
            val left = if (reversed) container - cursor - extent else cursor
            positions[index] = left + if (item.autoLeft) share else item.marginLeft
            cursor += extent + gap + extraGap
        }
        return positions
    }

    private fun columnItemWidth(item: FlexItem, style: CssStyle, container: Float, stretch: Boolean = true): Float {
        val css = item.element.style
        val available = (container - item.horizontalExtras).coerceAtLeast(0f)
        val auto = if (stretch && item.alignment(style) == CssAlignItems.Stretch && item.autoSides == 0) available
            else minOf(item.maxWidth, available)
        return css.resolveContentWidth(item.containerWidth, item.inset.left + item.inset.right, auto)
    }

    private fun flexLines(
        items: List<FlexSize>,
        style: CssStyle,
        container: Float,
        gap: Float,
    ): List<List<FlexSize>> {
        if (style.flexWrap == CssFlexWrap.NoWrap) return listOf(items)
        val rows = mutableListOf<MutableList<FlexSize>>()
        var row = mutableListOf<FlexSize>()
        var width = 0f
        for (item in items) {
            val outer = item.outer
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
        return rows
    }

    /** 整行共用一次分配。每轮固定越界的子项，仅在其余子项间重新分配空间。 */
    private fun distribute(sizes: List<FlexSize>, available: Float) {
        val grow = sizes.sumOf { it.outer.toDouble() } < available
        var remaining = available
        val active = sizes.filterTo(mutableListOf()) { size ->
            size.factor = if (grow) size.style.flexGrow else size.style.flexShrink
            val fixed = size.factor == 0f || if (grow) size.base > size.target else size.base < size.target
            remaining -= size.fixed + if (fixed) size.target else size.base
            !fixed
        }
        val initial = remaining
        while (active.isNotEmpty()) {
            checkCancellation()
            val violation = assignTargets(active, grow, initial, remaining)
            if (violation == 0f) return
            active.removeAll { size ->
                val freeze = if (violation > 0f) size.delta > 0f else size.delta < 0f
                if (freeze) remaining -= size.target - size.base
                freeze
            }
        }
    }

    private fun assignTargets(active: List<FlexSize>, grow: Boolean, initial: Float, remaining: Float): Float {
        val factors = active.sumOf { it.factor.toDouble() }.toFloat()
        val weight = if (grow) factors else active.sumOf { (it.factor * it.base).toDouble() }.toFloat()
        val partial = initial * factors
        val free = if (factors < 1f && kotlin.math.abs(partial) < kotlin.math.abs(remaining)) partial else remaining
        var violation = 0f
        for (size in active) {
            val share = if (grow) size.factor else size.factor * size.base
            val proposed = size.base + if (weight > 0f) free * (share / weight) else 0f
            size.target = proposed.coerceIn(size.minimum, size.maximum)
            size.delta = size.target - proposed
            violation += size.delta
        }
        return violation
    }

    private fun measureOuterHeight(item: FlexItem, width: Float): Float {
        val measured = measureItem(item, width).height
        val resolved = item.element.style.resolveBoxHeight(item.containerWidth, measured, item.heightBasis)
        return maxOf(resolved, item.content.readerMinHeight(measured)) +
            item.verticalExtras
    }

    /** 嵌套排版使用独立页面，只有原文边界一致时才接入父流。 */
    private suspend fun prepareNested(item: FlexItem, width: Float) {
        if (width <= 0) return
        val room = viewportHeight - item.container.pageInsets - item.marginTop - item.marginBottom
        val inner = room - item.inset.top - item.inset.bottom
        // 与嵌套格同行时不能再从整行中间切字，只把确实超页的普通长文也交给局部分页器。
        if (!item.needsPages && measureItem(item, width).height <= inner) return
        val content = item.content
        val box = item.contentBox(width)
        val style = item.element.style
        val fixed = style.height != null || style.maxHeight != null || style.overflow.clipsY || style.clipPath != null
        var available = inner.toInt()
        var pages = if (available > 0) nestedContent?.invoke(item.element, box, content.startOffset, available, null).orEmpty()
            else emptyList()
        // 单页保留伸缩和百分比高度的原始计算。跨页时只在首片和末片计入非克隆留白。
        item.sliced = pages.size > 1 && !fixed && room > inner && !style.clonesDecoration()
        if (item.sliced) {
            available = room.toInt()
            pages = checkNotNull(nestedContent)(item.element, box, content.startOffset, available, item.inset)
        }
        if (pages.lastOrNull()?.endOffset != content.endOffset || pages.size > 1 && fixed ||
            pages.any { it.flowExtent > available + .01f }
        ) {
            item.nestedUnsupported = true
            return
        }
        item.measured = null
        item.pages = pages
    }

    private fun measureItem(item: FlexItem, width: Float): TableCellContentLayout {
        item.measured?.let { return it }
        // 未收窄的子项须容纳完整字形，只有原生文字约束使用整数宽度。
        val nativeWidth = if (width == item.maxWidth && width % 1f != 0f) ceil(width).toInt() else null
        val result = item.page?.let { TableCellContentLayout(it.flowExtent, emptyList()) }
            ?: measureTableCellContent(item.fittedContent(width), width, paragraphs, checkCancellation, nativeWidth,
                maxLineHeight = viewportHeight - item.inset.top - item.inset.bottom, images = images, blockAtRoot = false)
        item.measured = result
        return result
    }

    /** 定高单行的交叉轴尺寸在子项排版前就已确定。 */
    private fun FlexItem.stretchHeight(parent: CssStyle) {
        if (element.style.height != null || autoVerticalSides > 0 || alignment(parent) != CssAlignItems.Stretch) return
        val available = containerHeight - inset.top - inset.bottom - marginTop - marginBottom
        allocatedHeight = element.style.resolveBoxHeight(containerWidth, available, containerHeight)
    }

    /** 子项本身的百分比取父盒尺寸，后代的百分比取扣除边框与内边距后的格位尺寸。 */
    private fun FlexItem.contentBox(width: Float): FlowBox {
        val height = allocatedHeight ?: element.style.height?.takeUnless { heightBasis == null && it.isPercentBased() }?.let {
            element.style.resolveBoxHeight(containerWidth, 0f, heightBasis)
        }
        return FlowBox(0f, width, height ?: containerHeight, false, definiteHeight = height)
    }

    private fun FlexItem.fittedContent(width: Float): TableCellContent {
        if (element.isImage()) return content.fitImage(width)
        if (sourceStyle.isInlineFlex) return resizeInlineFlex(width)
        if (content.paragraphs.none { it.paragraph.images.isNotEmpty() || it.paragraph.boxes.isNotEmpty() }) return content
        val box = contentBox(width)
        if (width == containerWidth && box.height == containerHeight) return content
        val fitted = TableCellContentBuilder(content.startOffset, images, paragraphs, checkCancellation, blockAtRoot = false)
            .build(element, box)
        if (content.paragraphs.firstOrNull()?.flexChild != null) return content.refitCellImages(fitted)
        return fitted.takeIf { it.endOffset == content.endOffset } ?: content
    }

    /** 单元格段间换行归外表所有，只取按弹性栏终宽重测的图片尺寸，不替换原文区间。 */
    private fun TableCellContent.refitCellImages(fitted: TableCellContent): TableCellContent {
        val resized = fitted.paragraphs.flatMap { it.paragraph.images }.associateBy { it.domPath }
        return copy(paragraphs = paragraphs.map { block ->
            val paragraph = block.paragraph
            val images = paragraph.images.map { image ->
                val match = image.domPath?.let(resized::get)
                if (match == null) image else image.copy(image = match.image, margins = match.margins)
            }
            block.copy(paragraph = paragraph.copy(images = images), frame = null)
        })
    }

    /** 伸缩改变整盒宽度时复用已收集的原文，仅重排内部格位，保留原始图片和文字锚点。 */
    private fun FlexItem.resizeInlineFlex(width: Float): TableCellContent {
        val block = content.paragraphs.singleOrNull() ?: return content
        val box = block.paragraph.boxes.singleOrNull() ?: return content
        val source = box.content?.paragraph ?: return content
        if (width == box.outerWidth) return content
        val declared = (width - sourceStyle.inlineFlexExtras(containerWidth)).coerceAtLeast(0f)
        val child = element.children.single() as StyledElement
        val node = child.copy(style = sourceStyle.copy(width = CssLength(declared)))
        val flex = this@FlexLayout.takeIf { node.needsFlexItems }
        val resized = node.measureTextInlineBox(container, box, paragraphs, flex) { _, _ -> source }
        val paragraph = block.paragraph.copy(boxes = listOf(resized))
        return content.copy(paragraphs = listOf(block.copy(paragraph = paragraph)))
    }

    private fun StyledElement.needsNestedLayout(): Boolean {
        checkCancellation()
        if (style.display == CssDisplay.Flex || style.display == CssDisplay.Grid) return true
        if (style.display == CssDisplay.Block && source != StyledElementSource.Document && !isImage()) return true
        // 子块的背景和边框需要完整盒子，按文字行测量会把背景拆成逐行色块。
        return children.any { child ->
            if (child !is StyledElement || child.style.display == CssDisplay.None) return@any false
            val css = child.style
            val decorated = css.backgroundColor != null || css.border.horizontal > 0f || css.border.vertical > 0f
            css.float != CssFloat.None || css.display == CssDisplay.Block && (child.isImage() || decorated) ||
                child.needsNestedLayout()
        }
    }

    private fun measuredCell(item: FlexItem, rect: Rect, row: Int, column: Int, width: Float): MeasuredTableCell {
        val origin = rect.topLeft + Offset(item.inset.left, item.topInset)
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

/** 行内反向排列只移动整行，不反转文字、图片与来源。超页后仍由正序格位分页。 */
internal fun MeasuredTable.inlineRowShift(cell: MeasuredTableCell): Float {
    val style = element.style
    val reverse = when (style.flexDirection) {
        CssFlexDirection.ColumnReverse -> true
        CssFlexDirection.Column -> false
        else -> style.flexWrap == CssFlexWrap.WrapReverse
    }
    if (!reverse) return 0f
    val band = rows[cell.row]
    return height - band.height - 2f * band.top
}

/** 跨页时改由格位推进原文，把折叠空白和图片占位按宿主段落的边界交还各行。 */
internal fun MeasuredTable.withInlineSource(source: InlineParagraph): MeasuredTable {
    val first = source.firstOffset
    val end = first + source.sourceText.length
    var cursor = first
    val items = cells.map { cell ->
        val lines = cell.lines.map { part ->
            val start = cursor
            val imageEnd = part.images.maxOfOrNull { it.anchorOffset + 1 } ?: start
            cursor = maxOf(start, part.line.endOffset, imageEnd).coerceAtMost(end)
            part.copy(line = part.line.copy(firstOffset = start, endOffset = cursor),
                sourceText = source.sourceText.substring(start - first, cursor - first))
        }
        cell.copy(lines = lines)
    }
    return copy(cells = items, startOffset = first, endOffset = end)
}

/** 子页沿原格位纵向续排，外层仍按完整行选取分页点，不重复排版内部图文。 */
private fun MeasuredTable.fragmentFlexRows(items: List<FlexItem>, checkCancellation: () -> Unit): MeasuredTable {
    val bands = mutableListOf<MeasuredTableRow>()
    val parts = mutableListOf<MeasuredTableCell>()
    val groups = cells.indices.groupBy { cells[it].row }
    var extra = 0f
    for ((index, band) in rows.withIndex()) {
        val indices = groups.getValue(index)
        val count = indices.maxOf { items[it].pages.size }.coerceAtLeast(1)
        val sources = flexSources(indices, items, count)
        for (part in 0 until count) {
            checkCancellation()
            val extent = if (part == 0) band.height else indices.maxOf { i ->
                val item = items[i]
                item.pages.getOrNull(part)?.let { it.flowExtent + item.verticalExtras } ?: 0f
            }
            val top = band.top + extra + if (part == 0) 0f else band.height
            val slice = band.copy(top = top, height = extent, flexSource = sources[part].toString(), continuation = part > 0)
            for (i in indices) {
                val item = items[i]
                val stretch = item.stretchesAcrossPages(band.style)
                val continues = part + 1 < item.pages.size || stretch && part + 1 < count
                val cell = if (continues) cells[i].copy(continues = true) else cells[i]
                if (part == 0) parts += cell.shifted(bands.size, extra)
                else item.continuedCell(cell, slice, bands.size, part, stretch)?.let(parts::add)
            }
            bands += slice
            if (part > 0) extra += extent
        }
    }
    val edges = listOf(0f) + bands.drop(1).map { it.top } + (rowYs.last() + extra)
    return copy(height = height + extra, rowYs = edges, rowHeights = bands.map { it.height }, rows = bands, cells = parts)
}

/** 并排格的阅读顺序按文档排列。前一格尚未结束时，右侧格的原文暂存到可连续交付的那一页。 */
private fun MeasuredTable.flexSources(indices: List<Int>, items: List<FlexItem>, count: Int): List<StringBuilder> {
    val sources = List(count) { StringBuilder() }
    var available = 0
    for (index in indices) {
        val pages = items[index].pages
        if (pages.isEmpty()) cells[index].lines.forEach { sources[available].append(it.sourceText) }
        pages.forEachIndexed { part, page ->
            available = maxOf(available, part)
            sources[available].append(page.sourceText)
        }
    }
    return sources
}

private fun MeasuredTableCell.shifted(index: Int, distance: Float): MeasuredTableCell {
    if (row == index && distance == 0f) return this
    val delta = Offset(0f, distance)
    return copy(row = index, rect = rect.translate(delta), lines = lines.map { it.translated(delta) },
        nestedFlex = nestedFlex?.let { NestedFlex(it.page, it.origin + delta) })
}

private val CssStyle.isColumn get() = flexDirection == CssFlexDirection.Column || flexDirection == CssFlexDirection.ColumnReverse

private fun FlexItem.stretchesAcrossPages(style: CssStyle) =
    !style.isColumn && alignment(style) == CssAlignItems.Stretch && element.style.height == null &&
        element.style.maxHeight == null && autoVerticalSides == 0

private fun FlexItem.continuedCell(
    cell: MeasuredTableCell, band: MeasuredTableRow, row: Int, part: Int, stretch: Boolean,
): MeasuredTableCell? {
    val page = pages.getOrNull(part)
    if (page == null && !stretch) return null
    val top = band.top + marginTop
    val bottom = if (stretch) band.top + band.height - marginBottom
        else top + topInset + checkNotNull(page).flowExtent + bottomInset
    val rect = cell.rect.copy(top = top, bottom = bottom)
    val nested = page?.let { NestedFlex(it, rect.topLeft + Offset(inset.left, topInset)) }
    return cell.copy(row = row, rect = rect, lines = emptyList(), nestedFlex = nested)
}

internal class NestedFlex(val page: ReaderPage, val origin: Offset)

internal data class FlexItem(
    val content: TableCellContent,
    val maxWidth: Float,
    val inset: BoxInsets,
    val container: FlowBox,
    val sourceStyle: CssStyle,
) {
    val element get() = content.cell
    val containerWidth get() = container.width
    val containerHeight get() = container.height
    var heightBasis: Float? = container.height
    var measured: TableCellContentLayout? = null
    var needsPages = false
    var pages: List<ReaderPage> = emptyList()
    val page get() = pages.firstOrNull()
    var sliced = false
    val topInset get() = if (sliced) 0f else inset.top
    val bottomInset get() = if (sliced) 0f else inset.bottom
    val verticalExtras get() = topInset + bottomInset + marginTop + marginBottom
    var nestedUnsupported = false
    var baseline: Float? = null
    var allocatedHeight: Float? = null
    fun alignment(parent: CssStyle) = sourceStyle.alignSelf ?: parent.alignItems
    val horizontalExtras get() = inset.left + inset.right + marginLeft + marginRight
    // 固定边距已包含在嵌套盒内，自动边距在外层分配时仍需读取原始子项。
    val autoTop = sourceStyle.margin.top == autoMargin
    val autoBottom = sourceStyle.margin.bottom == autoMargin
    val autoVerticalSides = (if (autoTop) 1 else 0) + (if (autoBottom) 1 else 0)
    val autoLeft = sourceStyle.margin.left == autoMargin
    val autoSides = (if (autoLeft) 1 else 0) + (if (sourceStyle.margin.right == autoMargin) 1 else 0)
    val marginLeft: Float get() = element.style.margin.left.resolve(containerWidth)
    val marginRight: Float get() = element.style.margin.right.resolve(containerWidth)
    val marginTop: Float get() = element.style.margin.top.resolve(containerWidth)
    val marginBottom: Float get() = element.style.margin.bottom.resolve(containerWidth)
}

/** 主轴只伸缩内容，内边距、边框和外边距始终按原尺寸占位。 */
private class FlexSize(val item: FlexItem, vertical: Boolean) {
    val style = item.element.style
    val fixed = if (vertical) item.verticalExtras
        else item.horizontalExtras
    val base: Float
    val minimum: Float
    val maximum: Float
    var target: Float
    var factor = 0f
    var delta = 0f
    val outer get() = target + fixed

    init {
        val reference = if (vertical) item.containerHeight else item.containerWidth
        val inset = if (vertical) item.topInset + item.bottomInset else item.inset.left + item.inset.right
        val axis = CssBoxAxis(reference, inset, style.boxSizing)
        val intrinsic = if (vertical) checkNotNull(item.measured).height else item.maxWidth
        val declared = (if (vertical) style.height else style.width)?.let(axis::bound)
        base = style.flexBasis?.let(axis::bound) ?: if (style.flexBasisContent) intrinsic else declared ?: intrinsic
        // 纵向未声明最小高度时保留正文所需行高，避免收缩后裁掉下一行。
        val autoMin = if (vertical) minOf(intrinsic, declared ?: intrinsic) else 0f
        val limit = (if (vertical) style.maxHeight else style.maxWidth)?.let(axis::bound) ?: Float.MAX_VALUE
        val minSize = (if (vertical) style.minHeight else style.minWidth)?.let(axis::bound) ?: minOf(autoMin, limit)
        minimum = if (vertical) maxOf(minSize, item.content.readerMinHeight(intrinsic)) else minSize
        maximum = maxOf(minimum, limit)
        target = base.coerceIn(minimum, maximum)
    }
}
