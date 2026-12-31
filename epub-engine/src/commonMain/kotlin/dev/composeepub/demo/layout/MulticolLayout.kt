package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssPosition
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledText
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** 与冻结引擎相同的列数上限与 normal gap=1em 语义。 */
internal data class MulticolGeometry(val count: Int, val columnWidth: Float, val gap: Float) {
    fun leftOf(index: Int): Float = index * (columnWidth + gap)

    companion object {
        const val MAX_COLUMNS = 8

        fun fromStyle(style: CssStyle, availableWidth: Float): MulticolGeometry? {
            if (availableWidth <= 0f) return null
            val declaredCount = style.columnCount ?: 0
            val specWidth = style.columnWidth?.resolve(availableWidth)
            if (declaredCount < 2 && (specWidth == null || specWidth <= 0f)) return null
            val gap = if (style.columnGapNormal) style.fontSize else max(0f, style.columnGap)
            var count = declaredCount
            if (specWidth != null && specWidth > 0f) {
                val byWidth = floor((availableWidth + gap) / (specWidth + gap)).toInt()
                    .coerceIn(1, MAX_COLUMNS)
                count = if (declaredCount >= 2) min(declaredCount, max(1, byWidth)) else max(1, byWidth)
            }
            if (count < 2) return null
            val width = (availableWidth - gap * (count - 1)) / count
            if (width <= 0f) return null
            return MulticolGeometry(count, width, gap)
        }
    }
}

internal data class MulticolParagraphItem(
    val style: CssStyle,
    val lines: List<MeasuredLine>,
    val marginTop: Float,
    val marginBottom: Float,
    /** 子段落的边框与内边距。容器自身内缩已由 BlockBox 消费。 */
    val insetLeft: Float = 0f,
    val insetTop: Float = 0f,
    val insetBottom: Float = 0f,
    val nested: ReaderPage? = null,
) {
    val lineCount get() = if (nested == null) lines.size else 1
    fun extent(index: Int): Float = nested?.flowExtent ?: lines[index].box.height
}

internal data class MeasuredMulticol(
    val element: StyledElement,
    val geometry: MulticolGeometry,
    val items: List<MulticolParagraphItem>,
    val startOffset: Int,
    val endOffset: Int,
)

/**
 * 普通段落按行续排，嵌套多栏与图文卡片按单列宽独立构流。
 * 不支持的子树返回 null，由普通块流完整排版，避免静默丢原文。
 */
internal class MulticolLayout(
    private val paragraphs: ParagraphLayout,
    private val images: ChapterImages,
    private val checkCancellation: () -> Unit,
    private val subPages: suspend (StyledElement, FlowBox, Int) -> List<ReaderPage>,
) {
    suspend fun measure(element: StyledElement, box: FlowBox, startOffset: Int): MeasuredMulticol? {
        val geometry = MulticolGeometry.fromStyle(element.style, box.width) ?: return null
        if (element.style.writingMode != CssWritingMode.HorizontalTb) return null
        if (hasUnsupportedDescendant(element)) return nestedColumns(element, geometry, box, startOffset)
        val columnBox = FlowBox(0f, geometry.columnWidth, Float.MAX_VALUE, trimTextEdges = false)
        val content = TableCellContentBuilder(
            startOffset, images, paragraphs, checkCancellation, blockAtRoot = false,
        ).build(element, columnBox, columnFlow = true)
        val items = content.paragraphs.mapNotNull { paragraph ->
            checkCancellation()
            val style = paragraph.style
            val width = geometry.columnWidth
            val child = style !== element.style
            val left = if (child) style.border.left.effectiveWidth + style.padding.left.resolve(width) else 0f
            val right = if (child) style.border.right.effectiveWidth + style.padding.right.resolve(width) else 0f
            val contentWidth = width - left - right
            if (contentWidth <= 0f) return null
            val lines = paragraphs.measure(paragraph.paragraph, style, columnBox.copy(width = contentWidth))
            if (lines.isEmpty()) null
            else MulticolParagraphItem(
                style, lines, paragraph.marginTop.resolve(width), paragraph.marginBottom.resolve(width), left,
                if (child) style.border.top.effectiveWidth + style.padding.top.resolve(width) else 0f,
                if (child) style.border.bottom.effectiveWidth + style.padding.bottom.resolve(width) else 0f,
            )
        }
        if (items.isEmpty()) return null
        return MeasuredMulticol(element, geometry, items, startOffset, content.endOffset)
    }

    /** 每一片局部页只出现一次，列平衡探测只读已测量的高度和原文区间。 */
    private suspend fun nestedColumns(
        element: StyledElement, geometry: MulticolGeometry, box: FlowBox, startOffset: Int,
    ): MeasuredMulticol? {
        if (element.children.any { it is StyledText && it.text.isNotBlank() }) return null
        val blocks = element.children.filterIsInstance<StyledElement>().filter { it.style.display != CssDisplay.None }
        if (blocks.any { !it.isColumnBlock() || it.style.float != CssFloat.None ||
                it.style.outOfFlowPosition || it.style.writingMode != CssWritingMode.HorizontalTb }) return null
        if (blocks.none { it.needsColumnPage() }) return null
        val column = box.copy(left = 0f, width = geometry.columnWidth, trimTextEdges = false)
        val items = mutableListOf<MulticolParagraphItem>()
        var offset = startOffset
        for (block in blocks) {
            checkCancellation()
            for (page in subPages(block, column, offset)) {
                // 子页已有表格原文和绘制顺序。超宽表格回退完整块流，避免盖住相邻栏。
                if (page.tableFlowLines.any { flow ->
                        flow.cells.any { it.rect.left < -.01f || it.rect.right > column.width + .01f }
                    }) return null
                if (page.flowExtent <= 0f && page.sourceText.isEmpty() && page.images.isEmpty()) continue
                items += MulticolParagraphItem(block.style, emptyList(), 0f, 0f, nested = page)
                offset = page.endOffset
            }
        }
        if (items.isEmpty()) return null
        return MeasuredMulticol(element, geometry, items, startOffset, offset)
    }

    // 带浮图的段落需要独立的绕排区域，图片百分比和清除位置都按本栏计算。
    private fun StyledElement.needsColumnPage(): Boolean {
        if (style.display == CssDisplay.Table || style.columnCount != null || style.columnWidth != null) return true
        return children.any { child ->
            child is StyledElement && child.style.display != CssDisplay.None &&
                (child.style.float != CssFloat.None && child.isImage() || style.borderImage == null && child.isColumnBlock())
        }
    }

    private fun StyledElement.isColumnBlock() = style.display == CssDisplay.Block || style.display == CssDisplay.Table

    private fun hasUnsupportedDescendant(element: StyledElement, insideTextBox: Boolean = false): Boolean {
        for (child in element.children) {
            if (child !is StyledElement) continue
            checkCancellation()
            if (child.style.display == CssDisplay.None) continue
            if (child.source != StyledElementSource.Document && child.style.display != CssDisplay.Inline) return true
            if (child.style.float != CssFloat.None) return true
            if (child.style.writingMode != CssWritingMode.HorizontalTb) return true
            if (child.style.display == CssDisplay.Table || child.style.display == CssDisplay.Flex || child.style.display == CssDisplay.Grid) return true
            if (child.isImage() && child.style.display == CssDisplay.Block) return true
            if (child.tag == "hr") return true
            if ((child.style.columnCount ?: 0) >= 2 || child.style.columnWidth != null) return true
            val block = child.style.display in setOf(
                CssDisplay.Block, CssDisplay.ListItem, CssDisplay.InlineBlock,
            )
            if (insideTextBox && (child.style.display != CssDisplay.Inline || child.isImage())) return true
            val css = child.style
            val padding = css.padding
            val horizontal = padding.left.nonZero() || padding.right.nonZero()
            val vertical = padding.top.nonZero() || padding.bottom.nonZero()
            val decorated = css.border.horizontal + css.border.vertical > 0f || css.backgroundColor != null || horizontal
            if (block) {
                if (child.children.isEmpty() || css.display == CssDisplay.ListItem) return true
                if (css.height != null || css.minHeight != null || css.maxHeight != null || css.width != null) return true
                if (css.margin.left.value != 0f || css.margin.right.value != 0f) return true
                if (vertical && child.children.any { it is StyledElement && it.style.display == CssDisplay.Block }) return true
                if (decorated && !child.canSplitTextBox(horizontal || vertical)) return true
            }
            if (hasUnsupportedDescendant(child, insideTextBox || block && decorated)) return true
        }
        return false
    }

    /** 只拆分文字盒，复杂子树仍交给整块排版。边图保留原有内缩和背景限制。 */
    private fun StyledElement.canSplitTextBox(padded: Boolean): Boolean {
        if (style.display != CssDisplay.Block || style.position !in setOf(CssPosition.Static, CssPosition.Relative)) return false
        if (style.borderImage != null && (padded || style.backgroundColor != null)) return false
        if (style.minWidth != null || style.maxWidth != null) return false
        if (style.breakBefore || style.breakAfter || style.breakInsideAvoid) return false
        return hasColumnText(this)
    }

    private fun hasColumnText(element: StyledElement): Boolean = element.children.any { child ->
        checkCancellation()
        when (child) {
            is StyledText -> child.text.isNotBlank()
            is StyledElement -> child.style.display != CssDisplay.None &&
                child.source == StyledElementSource.Document && child.tag !in setOf("rt", "rtc", "rp") &&
                hasColumnText(child)
        }
    }
}

private fun CssLength.nonZero(): Boolean = value != 0f || calculation != null
