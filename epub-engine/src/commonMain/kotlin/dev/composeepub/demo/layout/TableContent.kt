package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.AnnotatedString
import dev.composeepub.demo.css.BLOCK_TREE_HIDDEN_TAGS
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssLengthUnit
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssVerticalAlign
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.CssWhiteSpace
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.canGrowForReaderText
import dev.composeepub.demo.css.resolveBlockMargins
import dev.composeepub.demo.css.resolveBoxWidth

internal data class TableCellParagraph(
    val paragraph: InlineParagraph,
    val style: CssStyle,
    val marginTop: CssLength = CssLength(0f),
    val marginBottom: CssLength = CssLength(0f),
    val startsNestedCell: Boolean = false,
    val innerContainer: StyledElement? = null,
    val innerParagraphs: Int = 0,
    val flexChild: StyledElement? = null,
    val frame: FlowBox? = null,
    val insetTop: Float = 0f,
    val insetBottom: Float = 0f,
)

internal data class TableCellContent(
    val cell: StyledElement,
    val paragraphs: List<TableCellParagraph>,
    val startOffset: Int,
    val endOffset: Int,
    val fixedImageWidth: Float,
    val relativeImages: Boolean,
    val parentBackground: UInt? = null,
) {
    /** 表格与弹性布局共用格位，纯图片和显式裁剪的格位沿用作者尺寸。 */
    fun readerMinHeight(measured: Float): Float =
        if (cell.style.canGrowForReaderText && paragraphs.any { it.paragraph.hasTextContent() }) measured else 0f
}

/** 行内坐标仍相对单元格内容盒左上角；表格测量完成后再平移到最终格位。 */
internal sealed interface CellPart {
    val rect: Rect
    val sourceText: String
}

internal data class TableCellLine(
    val line: ReaderLine,
    val images: List<ReaderImage>,
    override val sourceText: String,
    val inlineBackgrounds: List<InlineBackgroundRun> = emptyList(),
    val boxes: List<MeasuredInlineBox> = emptyList(),
) : CellPart {
    override val rect get() = line.rect
    fun translated(delta: Offset) = copy(
        line = line.translated(delta),
        images = images.map { it.withGeometry(rect = it.rect.translate(delta), drawRect = it.drawRect?.translate(delta)) },
        boxes = boxes.map { it.copy(rect = it.rect.translate(delta)) },
    )
}

internal data class TableCellContentLayout(
    val height: Float,
    val lines: List<TableCellLine>,
    val nested: List<NestedTablePart> = emptyList(),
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
    private var cellSource = false
    private var cellBackground: UInt? = null
    private var scope: InlineScope? = null
    private var decorations: InlineDecoration? = null
    private var contentWidth = 0f

    private var measuredBoxes: Map<List<Int>, InlineBox> = emptyMap()
    private var columnFlow = false
    private var fitImageBlocks = false
    private var fixedImageWidth = 0f
    private var relativeImages = false

    fun build(
        cell: StyledElement, box: FlowBox, fitImageBlocks: Boolean = false, columnFlow: Boolean = false,
        measuredBoxes: Map<List<Int>, InlineBox> = emptyMap(),
    ): TableCellContent {
        this.measuredBoxes = measuredBoxes
        this.columnFlow = columnFlow
        this.fitImageBlocks = fitImageBlocks
        contentWidth = box.width
        cellSource = cell.tag in setOf("td", "th", "caption") ||
            cell.style.display in setOf(CssDisplay.TableCell, CssDisplay.TableCaption)
        // 单元格、弹性项和多栏容器已独立绘制底色，文字只用它计算主题对比度。
        val separateBackground = !blockAtRoot || cell.style.display == CssDisplay.TableCell
        val parentBackground = box.paintBackground.takeIf { cellSource }
        val own = cell.style.backgroundColor.takeIf { separateBackground && cell.style.visibility == CssVisibility.Visible }
        cellBackground = readerPaintBackground(parentBackground, own)
        val inlineBackground = cell.style.backgroundColor.takeUnless { separateBackground }
        decorations = layout.decorations(cell.style)
        if (cell.isImage()) addImage(cell, cell.style, inlineBackground, box, null)
        else visitChildren(cell, cell.style, inlineBackground, 0, box, cell.style)
        flush()
        if (cellSource) includeCellSeparators()
        return TableCellContent(cell, paragraphs.toList(), startOffset, offset, fixedImageWidth, relativeImages, parentBackground)
    }

    /** 格内分隔占章节锚点码元，不生成 DOM 来源、字形或独立 CFI。 */
    private fun includeCellSeparators() {
        var shift = 0
        for (index in paragraphs.indices) {
            checkCancellation()
            val block = paragraphs[index]
            val paragraph = block.paragraph
            // 纯图段只提供插入点。与章节坐标一致，仅两段有原文的格内文字之间产生分隔符。
            val following = paragraphs.getOrNull(index + 1)
            val separator = following != null && !following.startsNestedCell &&
                following.paragraph.sourceText.isNotEmpty() &&
                paragraph.firstOffset + paragraph.sourceText.length > startOffset && !paragraph.text.text.endsWith('\n')
            val next = if (separator) paragraphs[index + 1].style else null
            val boundaryStyle = next?.let { span(it, it.backgroundColor) }
            val boundary = AnnotatedString.Builder().apply {
                append("\n")
                boundaryStyle?.let { addStyle(it.span, 0, 1) }
            }.toAnnotatedString()
            val end = paragraph.firstOffset + shift + paragraph.sourceText.length
            paragraphs[index] = block.copy(paragraph = paragraph.copy(
                text = if (separator) paragraph.text + boundary else paragraph.text,
                firstOffset = paragraph.firstOffset + shift,
                sourceText = paragraph.sourceText + if (separator) "\n" else "",
                sourceRuns = paragraph.sourceRuns.map { it.copy(firstOffset = it.firstOffset + shift, endOffset = it.endOffset + shift) },
                sourceMarkers = paragraph.sourceMarkers.map { it.copy(firstOffset = it.firstOffset + shift, endOffset = it.endOffset + shift) } +
                    if (separator) listOf(ReaderSourceMarker(ReaderSourceMarkerKind.HardBreak, paragraph.text.length, end, end + 1, null)) else emptyList(),
                images = paragraph.images.map { it.copy(anchorOffset = it.anchorOffset + shift) },
                boxes = paragraph.boxes.map { it.copy(anchorOffset = it.anchorOffset + shift) },
                styles = paragraph.styles + if (boundaryStyle != null) listOf(
                    AnnotatedString.Range(boundaryStyle, paragraph.text.length, paragraph.text.length + 1),
                ) else emptyList(),
            ))
            if (separator) shift++
        }
        offset += shift
    }

    private fun visitChildren(
        owner: StyledElement,
        spanStyle: CssStyle,
        background: UInt?,
        inlineDepth: Int,
        box: FlowBox,
        paragraphStyle: CssStyle,
    ) {
        // 弹性格内浮图交给局部分页器。图片直接充当弹性项时仍按普通图片测量。
        val wrap = !blockAtRoot && !columnFlow && owner.style.display != CssDisplay.Flex && owner.style.display != CssDisplay.Grid
        for (child in owner.children) {
            val first = paragraphs.size
            if (wrap && child is StyledElement && child.style.display != CssDisplay.None &&
                child.style.float != CssFloat.None && child.isImage()
            ) flush() else visit(child, spanStyle, background, inlineDepth, box, paragraphStyle)
            if (cellSource && (owner.style.display == CssDisplay.Flex || owner.style.display == CssDisplay.Grid) && child is StyledElement &&
                child.style.display == CssDisplay.Block && paragraphs.size > first
            ) paragraphs[first] = paragraphs[first].copy(flexChild = child)
        }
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
            is StyledText -> inline(paragraphStyle).addText(node, spanStyle, node.sourcePath, scope) {
                span(it, background)
            }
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
        if (style.display == CssDisplay.None) return
        val background = style.backgroundColor ?: inheritedBackground
        val inlineBox = style.display == CssDisplay.InlineBlock && style.visibility == CssVisibility.Visible
        val atomicBox = style.display == CssDisplay.InlineBlock && style.writingMode == CssWritingMode.HorizontalTb &&
            run {
                val empty = node.hasEmptyInlineBoxContent()
                inlineBox && empty ||
                    paragraphStyle.writingMode == CssWritingMode.HorizontalTb && !empty && node.supportsInlineBoxContent(checkCancellation)
            }
        val previousScope = scope
        val previousDecorations = decorations
        val current = if (style.display.inlineForTable(inlineDepth, blockAtRoot))
            InlineScope(node, previousScope, paragraphStyle, layout, decorations) else null
        decorations = if (current == null) layout.decorations(style, decorations) else current.decorations
        scope = current
        when {
            node.tag == "wbr" -> inline(paragraphStyle).addWordBreak(style.whiteSpace)
            node.tag == "br" -> inline(paragraphStyle).addBreak(span(style, background), node.sourcePath)
            // 与正文聚合一致：显式块先提升，标签自身不再拦截其正文。
            style.display == CssDisplay.Block &&
                (node.tag in setOf("rt", "rtc", "rp") || cellSource && !node.isImage()) ->
                visitBlock(node, style, background, box)
            node.tag in setOf("rt", "rtc", "rp") -> visitRuby(
                node, style, background, inlineDepth, box, paragraphStyle,
            )
            current == null -> {
                flush()
                visitBlock(node, style, background, box)
            }
            node.isImage() -> addImage(node, paragraphStyle, background, box, current)
            atomicBox -> addAtomicInlineBox(node, paragraphStyle, box, inlineBox, current)
            else -> if (!visitRuby(node, style, background, inlineDepth, box, paragraphStyle)) {
                visitChildren(node, style, background, inlineDepth + 1, box, paragraphStyle)
            }
        }
        scope = previousScope
        decorations = previousDecorations
    }

    /** 表格单元格内的行内盒走与正文一致的原子盒测量与来源边界。 */
    private fun addAtomicInlineBox(node: StyledElement, paragraphStyle: CssStyle, box: FlowBox, inlineBox: Boolean, current: InlineScope) {
        val style = node.style
        val outer = inline(paragraphStyle)
        if (inlineBox) outer.openInlineMark()
        val alignment = current.objectAlignment { span(it, null).span }
        val containing = box.copy(paintBackground = cellBackground)
        val measured = measuredBoxes[node.sourcePath] ?: if (node.hasEmptyInlineBoxContent()) {
            node.measureEmptyInlineBox(containing, alignment, outer.sourceOffset)
        } else {
            measureTableCellInlineBox(node, containing, alignment, outer, images, layout, checkCancellation)
        }
        outer.addBox(if (inlineBox) measured else measured.copy(domPath = null), span(style, null), sourceBoundary = inlineBox)
        if (inlineBox) outer.endInlineBox()
    }

    private fun addImage(node: StyledElement, paragraphStyle: CssStyle, background: UInt?, box: FlowBox, scope: InlineScope?) {
        val current = scope ?: InlineScope(node, null, node.style, layout, decorations)
        if (paragraphStyle.writingMode == CssWritingMode.HorizontalTb && node.isInlineNoteImage()) {
            inline(paragraphStyle).addNoteImage(images.noteImage(node), span(node.style, background), node.sourcePath,
                current.noteFontSize())
            return
        }
        val image = images.resolve(node, box)
        if (image.size.width <= 0f || image.size.height <= 0f) return
        val width = node.style.width
        // 直接作为弹性子项的图片由格位分配外边距，只有行内图片在占位时计入。
        val margins = if (scope == null) InlineImageMargins() else node.style.inlineImageMargins(box.width)
        if (width?.unit == CssLengthUnit.Percent || width?.calculation != null ||
            width == null && node.attributes["width"]?.trim()?.endsWith('%') == true
        ) relativeImages = true
        else fixedImageWidth = maxOf(fixedImageWidth, image.size.width + margins.left + margins.right)
        // 独占弹性或网格格位的图片已按自身尺寸对齐，再沿文字基线下移会裁掉图底。
        val alignment = if (scope == null) InlineImageAlignment(CssVerticalAlign.Top)
            else current.objectAlignment(image.size.height) { span(it, null).span }
        inline(paragraphStyle).addImage(image, span(node.style, background), node.sourcePath, alignment, margins)
    }

    /** 块级子元素各自成段；首段顶部和末段底部消费该块外边距。 */
    private fun visitBlock(node: StyledElement, style: CssStyle, background: UInt?, box: FlowBox) {
        flush()
        val first = paragraphs.size
        val frame = if (fitImageBlocks && style.display == CssDisplay.Block) style.imageFrame(box) else null
        contentWidth = frame?.width ?: box.width
        // 多栏段落由分页器逐片画底色，文字只继承对比度，避免半透明底色在字形下叠画。
        val previous = cellBackground
        if (columnFlow) cellBackground = readerPaintBackground(previous, background)
        visitChildren(node, style, background.takeUnless { columnFlow }, 0, frame ?: box, style)
        flush()
        cellBackground = previous
        contentWidth = box.width
        if (paragraphs.size == first) return
        if (frame != null) {
            for (i in first..paragraphs.lastIndex) {
                checkCancellation()
                val block = paragraphs[i]
                paragraphs[i] = block.copy(
                    frame = block.frame ?: frame,
                    insetTop = block.insetTop + if (i == first) style.padding.top.resolve(box.width) +
                        style.border.top.effectiveWidth else 0f,
                    insetBottom = block.insetBottom + if (i == paragraphs.lastIndex)
                        style.padding.bottom.resolve(box.width) + style.border.bottom.effectiveWidth else 0f,
                )
            }
        }
        // 初测仍收集格内原文与固有宽度。外表列宽确定后再用实际净宽排内表和弹性栏。
        if (cellSource && (style.display == CssDisplay.Table || style.display == CssDisplay.Flex || style.display == CssDisplay.Grid)) {
            paragraphs[first] = paragraphs[first].copy(innerContainer = node, innerParagraphs = paragraphs.size - first)
        }
        // 相邻内格之间不在章节锚点串中插入段落分隔。
        val nested = node.tag == "td" || node.tag == "th" || node.tag == "caption"
        paragraphs[first] = paragraphs[first].copy(marginTop = style.margin.top,
            startsNestedCell = nested || paragraphs[first].startsNestedCell)
        val last = paragraphs.lastIndex
        paragraphs[last] = paragraphs[last].copy(marginBottom = style.margin.bottom)
    }

    private fun CssStyle.imageFrame(parent: FlowBox): FlowBox {
        val content = resolveBoxWidth(parent.width)
        val left = padding.left.resolve(parent.width) + border.left.effectiveWidth
        val width = left + content + padding.right.resolve(parent.width) + border.right.effectiveWidth
        val margins = resolveBlockMargins(parent.width, width, replaced = false)
        return parent.copy(left = parent.left + left + margins.left.resolve(parent.width), width = content)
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
        val paragraph = cellParagraph(content.finish()) ?: return
        paragraphs += TableCellParagraph(paragraph, requireNotNull(currentStyleSnapshot))
        offset += paragraph.sourceText.length
    }

    /** 格内 trim 保留真实 DOM 码元；段间锚点分隔在全部片段收口后统一加入。 */
    private fun cellParagraph(paragraph: InlineParagraph): InlineParagraph? {
        if (!cellSource) return paragraph
        val text = paragraph.text.text
        val first = text.indexOfFirst { !it.isWhitespace() }
        if (first < 0) return paragraph.takeIf {
            it.boxes.isNotEmpty() || it.sourceText.isEmpty() && it.sourceMarkers.any { marker ->
                marker.kind == ReaderSourceMarkerKind.HardBreak
            }
        }
        val last = text.indexOfLast { !it.isWhitespace() } + 1
        // 格首 br 只占行高，不占原文偏移。保留它，仍裁掉普通首尾空白。
        val start = paragraph.sourceMarkers.firstOrNull {
            it.layoutOffset < first && it.kind == ReaderSourceMarkerKind.HardBreak && it.firstOffset == it.endOffset
        }?.layoutOffset ?: first
        val trimmed = if (paragraph.boxes.isEmpty()) paragraph.slice(start, last) else paragraph
        return trimmed.alignCellSource()
    }

    /** 伪元素可以让格首尾空白可见。保留显示字符，原文仍按章节坐标裁掉两端空白。 */
    private fun InlineParagraph.alignCellSource(): InlineParagraph {
        val start = firstOffset + sourceText.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
        val end = firstOffset + sourceText.indexOfLast { !it.isWhitespace() } + 1
        if (start == offset && end == offset + sourceText.length) return this
        fun anchor(value: Int) = offset + (value.coerceIn(start, end) - start)
        return copy(
            firstOffset = offset,
            sourceText = sourceText.substring(start - firstOffset, end - firstOffset),
            sourceRuns = sourceRuns.mapNotNull { run ->
                val from = run.layoutStart + (start - run.firstOffset).coerceAtLeast(0)
                val until = run.layoutEnd - (run.endOffset - end).coerceAtLeast(0)
                run.intersectLayout(from, until)?.let {
                    it.copy(firstOffset = anchor(it.firstOffset), endOffset = anchor(it.endOffset))
                }
            },
            sourceMarkers = sourceMarkers.map { it.copy(firstOffset = anchor(it.firstOffset), endOffset = anchor(it.endOffset)) },
            images = images.map { it.copy(anchorOffset = anchor(it.anchorOffset)) },
            boxes = boxes.map { it.copy(anchorOffset = anchor(it.anchorOffset)) },
        )
    }

    private var currentStyleSnapshot: CssStyle? = null

    private fun inline(style: CssStyle): InlineContent {
        val existing = current
        if (existing != null) return existing
        currentStyleSnapshot = style
        return InlineContent(offset).also {
            it.setParagraphStyle(style, contentWidth)
            current = it
        }
    }

    private fun span(style: CssStyle, background: UInt?): InlineStyle =
        layout.span(style, background, cellBackground, decorations = decorations).copy(trimTextEdges = false)
}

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

/** 单元格内行内盒按正文原子盒规则测量；内容以块背景为基色，宽高仍由原盒样式决定。 */
private fun measureTableCellInlineBox(
    node: StyledElement,
    containing: FlowBox,
    alignment: InlineImageAlignment,
    outer: InlineContent,
    images: ChapterImages,
    paragraphs: ParagraphLayout,
    checkCancellation: () -> Unit,
): InlineBox {
    checkCancellation()
    val offset = outer.sourceOffset
    val flex = if (node.needsFlexItems) FlexLayout(paragraphs, images, checkCancellation, containing.height.toInt()) else null
    val empty = node.measureEmptyInlineBox(containing, alignment, offset)
    return node.measureTextInlineBox(containing, empty, paragraphs, flex) { root, box ->
        TableInlineBoxContentBuilder(root, box, offset, outer.hasPrecedingSource,
            outer.allowsLeadingSourceSpace, images, paragraphs, checkCancellation).build()
    }
}

/** 与正文原子盒同口径的行内构流：仅覆盖横排文字、图片、注音与嵌套行内盒。 */
private class TableInlineBoxContentBuilder(
    private val root: StyledElement,
    private val box: FlowBox,
    private val firstOffset: Int,
    private val precedingSource: Boolean,
    private val leadingSourceSpace: Boolean,
    private val images: ChapterImages,
    private val paragraphs: ParagraphLayout,
    private val checkCancellation: () -> Unit,
) {
    private val content = InlineContent(firstOffset, atomicSources = true,
        precedingSource = precedingSource, leadingSourceSpace = leadingSourceSpace).also {
        it.setParagraphStyle(root.style, box.width)
    }
    private var scope: InlineScope? = null
    private val rootDecorations = paragraphs.decorations(root.style)

    fun build(): InlineParagraph {
        root.children.forEach { visit(it, root, null, 0) }
        if (!content.isEmpty) return content.finish(preserveObjectSources = true)
        return InlineContent(firstOffset).also { it.setParagraphStyle(root.style, box.width) }.finish()
    }

    private fun visit(node: StyledNode, owner: StyledElement, background: UInt?, inlineDepth: Int) {
        checkCancellation()
        when (node) {
            is StyledText -> content.addText(
                node, owner.style, node.sourcePath.takeIf { owner.style.visibility == CssVisibility.Visible }, scope,
            ) { span(it, background) }
            is StyledElement -> visitElement(node, background, inlineDepth)
        }
        checkCancellation()
    }

    private fun visitElement(node: StyledElement, inheritedBackground: UInt?, inlineDepth: Int) {
        val style = node.style
        if (style.display == CssDisplay.None || node.tag in BLOCK_TREE_HIDDEN_TAGS) return
        val previousScope = scope
        val current = InlineScope(node, previousScope, root.style, paragraphs, decorations)
        scope = current
        val inlineBox = style.display == CssDisplay.InlineBlock && style.visibility == CssVisibility.Visible
        if (inlineBox) content.openInlineMark()
        val background = style.backgroundColor ?: inheritedBackground
        val atomicBox = style.display == CssDisplay.InlineBlock && style.writingMode == CssWritingMode.HorizontalTb &&
            run {
                val empty = node.hasEmptyInlineBoxContent()
                inlineBox && empty ||
                    root.style.writingMode == CssWritingMode.HorizontalTb && !empty && node.supportsInlineBoxContent(checkCancellation)
            }
        when {
            root.style.writingMode == CssWritingMode.HorizontalTb && node.isInlineNoteImage() ->
                content.addNoteImage(images.noteImage(node), span(style, background), node.sourcePath, current.noteFontSize())
            node.tag == "wbr" -> content.addWordBreak(style.whiteSpace)
            node.tag == "br" -> content.addBreak(span(style, background), node.sourcePath)
            node.isImage() -> addImageNode(node, current, background)
            atomicBox -> {
                val alignment = current.objectAlignment { span(it, null).span }
                val measured = if (node.hasEmptyInlineBoxContent()) {
                    node.measureEmptyInlineBox(box, alignment, content.sourceOffset)
                } else {
                    measureTableCellInlineBox(node, box, alignment, content, images, paragraphs, checkCancellation)
                }
                content.addBox(if (inlineBox) measured else measured.copy(domPath = null),
                    span(style, null), sourceBoundary = inlineBox)
            }
            else -> if (!visitRuby(node, style, background, inlineDepth)) visitChildren(node, background, inlineDepth)
        }
        if (inlineBox) content.endInlineBox()
        scope = previousScope
    }

    private fun addImageNode(node: StyledElement, current: InlineScope, background: UInt?) {
        val style = node.style
        val image = images.resolve(node, box)
        if (image.size.width <= 0f || image.size.height <= 0f) return
        val margins = style.inlineImageMargins(box.width)
        if (style.visibility != CssVisibility.Visible) {
            content.addBox(InlineBox(0, content.sourceOffset, null, style, image.size.width, image.size.height,
                margins.left, margins.right, margins.top, margins.bottom, current.objectAlignment { span(it, null).span }),
                span(style, null), sourceBoundary = false)
            return
        }
        content.addImage(image, span(style, background), node.sourcePath, current.objectAlignment(image.size.height) { span(it, null).span }, margins)
    }

    private fun visitChildren(node: StyledElement, background: UInt?, inlineDepth: Int) {
        node.children.forEach { visit(it, node, background, inlineDepth + 1) }
    }

    private fun visitRuby(node: StyledElement, style: CssStyle, background: UInt?, inlineDepth: Int): Boolean {
        when (node.tag) {
            "rp" -> Unit
            "rt", "rtc" -> content.captureRubyText(node.rubyText(checkCancellation), RubyStyle(
                span(style, background), style.rubyPosition, style.rubyAlign, style.direction,
            ))
            "ruby" -> {
                content.openRuby()
                visitChildren(node, background, inlineDepth)
                content.closeRuby()
            }
            else -> return false
        }
        return true
    }

    private val decorations get() = if (scope == null) rootDecorations else scope?.decorations

    private fun span(style: CssStyle, background: UInt?): InlineStyle =
        paragraphs.span(style.listTextEdgeStyle(), background, box.paintBackground, decorations = decorations)
}

private fun CssDisplay.inlineForTable(inlineDepth: Int, blockAtRoot: Boolean): Boolean = when (this) {
    CssDisplay.Inline, CssDisplay.InlineBlock -> true
    CssDisplay.Block -> blockAtRoot && inlineDepth == 0
    else -> false
}

/** 单元格段落排版并保留逐行源映射；坐标原点为内容盒左上角。 */
internal fun measureTableCellContent(
    content: TableCellContent,
    width: Float,
    paragraphs: ParagraphLayout,
    checkCancellation: () -> Unit,
    nativeWidth: Int? = null,
    maxLineHeight: Float = Float.MAX_VALUE,
    images: ChapterImages? = null,
    blockAtRoot: Boolean = true,
): TableCellContentLayout {
    var y = 0f
    var previousBottomMargin = 0f
    val lines = mutableListOf<TableCellLine>()
    content.paragraphs.forEachIndexed { index, block ->
        checkCancellation()
        val topMargin = block.marginTop.resolve(width)
        y += if (index == 0) topMargin else maxOf(previousBottomMargin, topMargin)
        y += block.insetTop
        val measured = content.measureBlock(index, width, paragraphs, nativeWidth, maxLineHeight.takeUnless { blockAtRoot })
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
            val boxDelta = Offset(measuredLine.line.layoutOrigin.x, imageDelta.y)
            val local = TableCellLine(
                line,
                measuredLine.images.map { it.withGeometry(rect = it.rect.translate(imageDelta)) },
                measuredLine.sourceText, measuredLine.inlineBackgrounds,
                measuredLine.boxes.map { it.copy(rect = it.rect.translate(boxDelta)) },
            )
            lines += block.frame?.let { local.translated(Offset(it.left, 0f)) } ?: local
            y += extent
        }
        y += block.insetBottom
        previousBottomMargin = block.marginBottom.resolve(width)
    }
    y += previousBottomMargin
    // 只有单行超过整页净高时才缩排。重新生成行框与字形布局，保留各行真实的来源与命中坐标。
    if (images != null && maxLineHeight > 1f && y > maxLineHeight) {
        val tallest = lines.maxOfOrNull { it.line.rect.height } ?: 0f
        if (tallest > maxLineHeight && lines.none { it.images.isNotEmpty() }) {
            val scale = (maxLineHeight - 1f) / tallest
            val smaller = TableCellContentBuilder(content.startOffset, images, paragraphs, checkCancellation, blockAtRoot)
                .build(content.cell.scaleCellText(scale), FlowBox(0f, width, maxLineHeight, false, content.parentBackground))
            if (smaller.endOffset == content.endOffset) {
                return measureTableCellContent(smaller, width, paragraphs, checkCancellation, nativeWidth)
            }
        }
    }
    return TableCellContentLayout(y.coerceAtLeast(0f), lines)
}

internal fun StyledElement.scaleCellText(scale: Float): StyledElement = copy(
    style = style.copy(fontSize = style.fontSize * scale, lineHeight = style.lineHeight?.times(scale)),
    children = children.map { if (it is StyledElement) it.scaleCellText(scale) else it },
)

/** 格内块保留行内样式，根 strut 与下一块分隔的字体盒共同决定真实行框。 */
private fun TableCellContent.measureBlock(
    index: Int, width: Float, layout: ParagraphLayout, nativeWidth: Int?, flexHeight: Float?,
): List<MeasuredLine> {
    val block = paragraphs[index]
    val cellFlow = cell.tag in setOf("td", "th", "caption") ||
        cell.style.display in setOf(CssDisplay.TableCell, CssDisplay.TableCaption)
    // 固定行高相同的格内文字共享格根基线。倍数行高和独立行高用子块自身的字体盒。
    val sharedHeight = block.style.unitlessLineHeight == null && block.style.lineHeight == cell.style.lineHeight
    val style = if (cellFlow && block.frame == null && sharedHeight) cell.style else block.style
    // 纯文字 Flex 项按实际可用区对齐缩进后的首行，表格和图文占位仍使用格内坐标。
    val height = flexHeight?.takeIf { block.paragraph.images.isEmpty() && block.paragraph.boxes.isEmpty() &&
        style.textIndentLength.resolve(width) != 0f } ?: Float.MAX_VALUE
    val box = FlowBox(0f, block.frame?.width ?: width, height, trimTextEdges = false)
    val constraint = nativeWidth.takeIf { block.frame == null }
    val measured = layout.measure(block.paragraph, style, box, constraint).closeCellBreak(block.paragraph)
    val boundaryStyle = block.paragraph.styles.lastOrNull()?.takeIf { range ->
        cellFlow && range.start == block.paragraph.text.lastIndex &&
            block.paragraph.sourceMarkers.any { it.domPath == null && it.layoutOffset == range.start }
    }?.item ?: return measured
    // 分隔字体以同一正式入口测量；探针不进入原文、绘制或命中载荷。
    val probe = InlineContent(0).apply {
        addText(layout.metricSample(boundaryStyle.span), boundaryStyle,
            dev.composeepub.demo.css.CssWhiteSpace.Normal, null)
    }.finish()
    val boundary = layout.measure(probe, style, box).first().box
    val last = measured.lastOrNull() ?: return measured
    val ascent = maxOf(last.box.ascent, boundary.ascent)
    val descent = maxOf(last.box.height - last.box.ascent, boundary.height - boundary.ascent)
    return measured.dropLast(1) + last.copy(box = last.box.copy(ascent = ascent, height = ascent + descent))
}

/** 桌面 TLR 将尾换行报成独立空行；格内分段把该边界附回上一真实行，不增加流高。 */
private fun List<MeasuredLine>.closeCellBreak(paragraph: InlineParagraph): List<MeasuredLine> {
    val marker = paragraph.sourceMarkers.lastOrNull()?.takeIf {
        it.kind == ReaderSourceMarkerKind.HardBreak && it.domPath == null
    } ?: return this
    if (size < 2 || last().line.layoutStart != marker.layoutOffset) return this
    val previous = this[lastIndex - 1]
    val boundary = last()
    return dropLast(2) + previous.copy(
        line = previous.line.copy(
            layoutEnd = boundary.line.layoutEnd, hardBreak = true, endOffset = boundary.line.endOffset,
            sourceMarkers = previous.line.sourceMarkers + boundary.line.sourceMarkers,
        ),
        sourceText = previous.sourceText + boundary.sourceText,
        flowEnd = boundary.flowEnd,
    )
}
