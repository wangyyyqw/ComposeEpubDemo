package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssBorders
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
    val paragraph: TableCellParagraph,
    val lines: List<MeasuredLine>,
    val marginTop: Float,
    val marginBottom: Float,
    /** 仅子段落自有边图占位；容器自身内缩已由 BlockBox 消费。 */
    val imageBorder: CssBorders? = null,
)

internal data class MeasuredMulticol(
    val element: StyledElement,
    val geometry: MulticolGeometry,
    val items: List<MulticolParagraphItem>,
    val startOffset: Int,
    val endOffset: Int,
)

/**
 * 多栏首版：只接受横向、无浮动/表格/flex/嵌套多栏的文本子流。
 * 不支持的子树返回 null，由普通块流完整排版，避免静默丢原文。
 */
internal class MulticolLayout(
    private val paragraphs: ParagraphLayout,
    private val images: ChapterImages,
    private val checkCancellation: () -> Unit,
) {
    fun measure(element: StyledElement, box: FlowBox, startOffset: Int): MeasuredMulticol? {
        val geometry = MulticolGeometry.fromStyle(element.style, box.width) ?: return null
        if (element.style.writingMode != CssWritingMode.HorizontalTb) return null
        if (hasUnsupportedDescendant(element)) return null
        val columnBox = FlowBox(0f, geometry.columnWidth, Float.MAX_VALUE, trimTextEdges = false)
        val content = TableCellContentBuilder(
            startOffset, images, paragraphs, checkCancellation, blockAtRoot = false,
        ).build(element, columnBox)
        val items = content.paragraphs.mapNotNull { paragraph ->
            checkCancellation()
            val imageBorder = paragraph.style.border.takeIf {
                paragraph.style !== element.style && paragraph.style.borderImage != null
            }
            val contentWidth = geometry.columnWidth - (imageBorder?.horizontal ?: 0f)
            if (contentWidth <= 0f) return null
            val lines = paragraphs.measure(paragraph.paragraph, paragraph.style, columnBox.copy(width = contentWidth))
            if (lines.isEmpty()) null
            else MulticolParagraphItem(
                paragraph,
                lines,
                paragraph.marginTop.resolve(geometry.columnWidth),
                paragraph.marginBottom.resolve(geometry.columnWidth),
                imageBorder,
            )
        }
        if (items.isEmpty()) return null
        return MeasuredMulticol(element, geometry, items, startOffset, content.endOffset)
    }

    private fun hasUnsupportedDescendant(element: StyledElement, insideImageBorder: Boolean = false): Boolean {
        for (child in element.children) {
            if (child !is StyledElement) continue
            checkCancellation()
            if (child.style.display == CssDisplay.None) continue
            if (child.source != StyledElementSource.Document) return true
            if (child.style.float != CssFloat.None) return true
            if (child.style.writingMode != CssWritingMode.HorizontalTb) return true
            if (child.style.display == CssDisplay.Table || child.style.display == CssDisplay.Flex) return true
            if (child.isImage() && child.style.display == CssDisplay.Block) return true
            if (child.tag == "hr") return true
            if ((child.style.columnCount ?: 0) >= 2 || child.style.columnWidth != null) return true
            val block = child.style.display in setOf(
                CssDisplay.Block, CssDisplay.ListItem, CssDisplay.InlineBlock,
            )
            if (insideImageBorder && (child.style.display != CssDisplay.Inline || child.isImage())) return true
            val hasBorder = child.style.border.horizontal + child.style.border.vertical > 0f
            val imageBorderBlock = hasBorder && child.style.borderImage != null &&
                child.style.display == CssDisplay.Block
            if (block) {
                if (child.children.isEmpty()) return true
                if (child.style.display == CssDisplay.ListItem) return true
                if (child.style.height != null || child.style.minHeight != null || child.style.maxHeight != null) return true
                if (child.style.width != null || child.style.backgroundColor != null) return true
                // 只新增可直接生成段落载荷的边图文本块，普通边框及复杂后代仍回退。
                if (hasBorder && !imageBorderBlock) return true
                if (imageBorderBlock) {
                    if (child.style.position !in setOf(CssPosition.Static, CssPosition.Relative)) return true
                    if (child.style.minWidth != null || child.style.maxWidth != null) return true
                    if (child.style.breakBefore || child.style.breakAfter || child.style.breakInsideAvoid) return true
                    if (!hasBorderImageText(child)) return true
                }
                if (child.style.padding.anyNonZero()) return true
                if (child.style.margin.left.value != 0f || child.style.margin.right.value != 0f) return true
            }
            if (hasUnsupportedDescendant(child, insideImageBorder || imageBorderBlock)) return true
        }
        return false
    }

    private fun hasBorderImageText(element: StyledElement): Boolean = element.children.any { child ->
        checkCancellation()
        when (child) {
            is StyledText -> child.text.isNotBlank()
            is StyledElement -> child.style.display != CssDisplay.None &&
                child.source == StyledElementSource.Document && child.tag !in setOf("rt", "rtc", "rp") &&
                hasBorderImageText(child)
        }
    }
}

private fun dev.composeepub.demo.css.CssInsets.anyNonZero(): Boolean =
    listOf(top, right, bottom, left).any(CssLength::nonZero)

private fun CssLength.nonZero(): Boolean = value != 0f
