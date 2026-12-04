package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssVerticalAlign
import dev.composeepub.demo.css.firstStopColor
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText

internal data class TableCellParagraph(
    val paragraph: InlineParagraph,
    val style: CssStyle,
    val marginTop: CssLength = CssLength(0f),
    val marginBottom: CssLength = CssLength(0f),
)

internal data class TableCellContent(
    val cell: StyledElement,
    val paragraphs: List<TableCellParagraph>,
    val startOffset: Int,
    val endOffset: Int,
)

/** 行内坐标仍相对单元格内容盒左上角；表格测量完成后再平移到最终格位。 */
internal data class TableCellLine(
    val line: ReaderLine,
    val images: List<ReaderImage>,
    val sourceText: String,
)

internal data class TableCellContentLayout(
    val height: Float,
    val lines: List<TableCellLine>,
)

/**
 * 单元格构流：块边界拆段，行内节点合并为一段；源偏移按 DOM 顺序推进。
 * 表格网格测量需要先得到段落文本，再按列宽二次排版。
 */
internal class TableCellContentBuilder(
    private val startOffset: Int,
    private val images: ChapterImages,
    private val layout: ParagraphLayout,
    private val checkCancellation: () -> Unit,
    private val blockAtRoot: Boolean = true,
) {
    private val paragraphs = mutableListOf<TableCellParagraph>()
    private var current: InlineContent? = null
    private var offset = startOffset

    fun build(cell: StyledElement, box: FlowBox): TableCellContent {
        visitChildren(cell, cell.style, null, 0, box, cell.style)
        flush()
        return TableCellContent(cell, paragraphs.toList(), startOffset, offset)
    }

    private fun visitChildren(
        owner: StyledElement,
        spanStyle: CssStyle,
        background: UInt?,
        inlineDepth: Int,
        box: FlowBox,
        paragraphStyle: CssStyle,
    ) {
        owner.children.forEach { visit(it, spanStyle, background, inlineDepth, box, paragraphStyle) }
    }

    private fun visit(
        node: StyledNode,
        spanStyle: CssStyle,
        background: UInt?,
        inlineDepth: Int,
        box: FlowBox,
        paragraphStyle: CssStyle,
    ) {
        checkCancellation()
        when (node) {
            is StyledText -> inline(paragraphStyle).addText(
                node.text, span(spanStyle, background), spanStyle.whiteSpace, node.sourcePath,
            )
            is StyledElement -> visitElement(node, paragraphStyle, background, inlineDepth, box)
        }
    }

    private fun visitElement(
        node: StyledElement,
        paragraphStyle: CssStyle,
        inheritedBackground: UInt?,
        inlineDepth: Int,
        box: FlowBox,
    ) {
        val style = node.style
        if (style.display == CssDisplay.None || node.source != StyledElementSource.Document) return
        val background = style.backgroundColor ?: style.backgroundGradient?.firstStopColor() ?: inheritedBackground
        when {
            node.tag == "br" -> inline(paragraphStyle).addBreak(span(style, background), node.sourcePath)
            node.tag in setOf("rt", "rtc", "rp") -> visitRuby(
                node, style, background, inlineDepth, box, paragraphStyle,
            )
            !style.display.inlineForTable(inlineDepth, blockAtRoot) -> {
                flush()
                visitBlock(node, style, box)
            }
            node.isImage() -> {
                val image = images.resolve(node, box)
                if (image.size.width > 0f && image.size.height > 0f) {
                    inline(paragraphStyle).addImage(
                        image, span(style, background), node.sourcePath, style.tableImageAlignment(paragraphStyle),
                    )
                }
            }
            else -> if (!visitRuby(node, style, background, inlineDepth, box, paragraphStyle)) {
                visitChildren(node, style, background, inlineDepth + 1, box, paragraphStyle)
            }
        }
    }

    /** 块级子元素各自成段；首段顶部和末段底部消费该块外边距。 */
    private fun visitBlock(node: StyledElement, style: CssStyle, box: FlowBox) {
        flush()
        val first = paragraphs.size
        visitChildren(node, style, style.backgroundColor ?: style.backgroundGradient?.firstStopColor(), 0, box, style)
        flush()
        if (paragraphs.size == first) return
        paragraphs[first] = paragraphs[first].copy(marginTop = style.margin.top)
        val last = paragraphs.lastIndex
        paragraphs[last] = paragraphs[last].copy(marginBottom = style.margin.bottom)
    }

    private fun visitRuby(
        node: StyledElement,
        style: CssStyle,
        background: UInt?,
        inlineDepth: Int,
        box: FlowBox,
        paragraphStyle: CssStyle,
    ): Boolean {
        when (node.tag) {
            "rp" -> Unit
            "rt", "rtc" -> inline(paragraphStyle).captureRubyText(node.rubyText(checkCancellation), RubyStyle(
                span(style, background), style.rubyPosition, style.rubyAlign, style.direction,
            ))
            "ruby" -> {
                val capture = inline(paragraphStyle)
                capture.openRuby()
                visitChildren(node, style, background, inlineDepth + 1, box, paragraphStyle)
                capture.closeRuby()
            }
            else -> return false
        }
        return true
    }

    private fun flush() {
        val content = current ?: return
        current = null
        if (content.isEmpty) return
        checkCancellation()
        val paragraph = content.finish()
        paragraphs += TableCellParagraph(paragraph, requireNotNull(currentStyleSnapshot))
        offset += paragraph.sourceText.length
    }

    private var currentStyleSnapshot: CssStyle? = null

    private fun inline(style: CssStyle): InlineContent {
        val existing = current
        if (existing != null) return existing
        currentStyleSnapshot = style
        return InlineContent(offset).also { current = it }
    }

    private fun span(style: CssStyle, background: UInt?): InlineStyle =
        layout.span(style, background).copy(trimTextEdges = false)

    private fun StyledElement.rubyText(checkCancellation: () -> Unit): String = buildString {
        fun appendNode(node: StyledNode) {
            checkCancellation()
            when (node) {
                is StyledText -> append(node.text)
                is StyledElement -> if (node.style.display != CssDisplay.None &&
                    node.source == StyledElementSource.Document
                ) node.children.forEach(::appendNode)
            }
        }
        appendNode(this@rubyText)
    }
}

private fun CssDisplay.inlineForTable(inlineDepth: Int, blockAtRoot: Boolean): Boolean = when (this) {
    CssDisplay.Inline, CssDisplay.InlineBlock -> true
    CssDisplay.Block -> blockAtRoot && inlineDepth == 0
    else -> false
}

private fun CssStyle.tableImageAlignment(parent: CssStyle): InlineImageAlignment {
    val align = if (verticalAlignOffset != null) CssVerticalAlign.Baseline else verticalAlign
    val shift = if (align == CssVerticalAlign.Middle) -parent.fontSize / 4f
    else verticalAlignShift(parent.fontSize, lineHeight ?: fontSize)
    return InlineImageAlignment(align, shift)
}

/** 单元格段落排版并保留逐行源映射；坐标原点为内容盒左上角。 */
internal fun measureTableCellContent(
    content: TableCellContent,
    width: Float,
    paragraphs: ParagraphLayout,
    checkCancellation: () -> Unit,
): TableCellContentLayout {
    var y = 0f
    var previousBottomMargin = 0f
    val lines = mutableListOf<TableCellLine>()
    content.paragraphs.forEachIndexed { index, block ->
        checkCancellation()
        val topMargin = block.marginTop.resolve(width)
        y += if (index == 0) topMargin else maxOf(previousBottomMargin, topMargin)
        val measured = paragraphs.measure(
            block.paragraph, block.style, FlowBox(0f, width, Float.MAX_VALUE, trimTextEdges = false),
        )
        measured.forEachIndexed { lineIndex, measuredLine ->
            checkCancellation()
            val trimTop = if (lineIndex == 0) measuredLine.box.trimTop else 0f
            val lineTop = y
            val extent = (measuredLine.box.height - trimTop).coerceAtLeast(1f)
            val baseline = lineTop + measuredLine.box.ascent - trimTop
            val line = measuredLine.line.copy(
                rect = Rect(
                    measuredLine.line.rect.left, lineTop,
                    measuredLine.line.rect.right, lineTop + extent,
                ),
                baseline = baseline,
                layoutOrigin = measuredLine.line.layoutOrigin + Offset(0f, baseline - measuredLine.line.baseline),
            )
            val imageDelta = Offset(0f, baseline - measuredLine.line.baseline)
            lines += TableCellLine(line, measuredLine.images.map { it.copy(rect = it.rect.translate(imageDelta)) },
                measuredLine.sourceText)
            y += extent
        }
        previousBottomMargin = block.marginBottom.resolve(width)
    }
    y += previousBottomMargin
    return TableCellContentLayout(y.coerceAtLeast(0f), lines)
}
