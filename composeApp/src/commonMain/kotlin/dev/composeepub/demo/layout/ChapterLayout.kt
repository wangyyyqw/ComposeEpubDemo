package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.firstStopColor
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextDecorationLine
import dev.composeepub.demo.css.CssVerticalAlign
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.resolveBoxHeight
import dev.composeepub.demo.css.resolveBoxWidth
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.position.ChapterCfiIndex

/** 测量和分页均使用 CSS 像素。视口或字体变化时重新调用。 */
fun paginateChapter(
    chapter: EpubChapter,
    styledRoot: StyledElement,
    viewportWidth: Int,
    viewportHeight: Int,
    textMeasurer: TextMeasurer,
    imageFor: (String) -> ImageBitmap?,
): List<ReaderPage> = paginateChapter(
    chapter, styledRoot, viewportWidth, viewportHeight, textMeasurer, imageFor = imageFor, fontFamilyFor = { null },
)

/**
 * [fontFamilyFor] 接收按作者声明排列的字体族列表。
 * [trimTextEdges] 回收页边普通文字的行距留白及页首正段距。
 */
fun paginateChapter(
    chapter: EpubChapter,
    styledRoot: StyledElement,
    viewportWidth: Int,
    viewportHeight: Int,
    textMeasurer: TextMeasurer,
    fontFamilyFor: (List<String>) -> FontFamily? = { null },
    trimTextEdges: Boolean = true,
    imageFor: (String) -> ImageBitmap? = { null },
): List<ReaderPage> = paginateChapterWithCancellation(
    chapter, styledRoot, viewportWidth, viewportHeight, textMeasurer, fontFamilyFor, trimTextEdges,
    checkCancellation = {}, imageFor = imageFor,
)

/**
 * 同步分页的协作取消入口；可选观察者只接收不会回退的新增封页及最终完成事件。
 * 单次原生测量仍需完成；段落、自然框、CJK 重测与注音在测量间及字符框遍历中协作取消。
 */
internal fun paginateChapterWithCancellation(
    chapter: EpubChapter,
    styledRoot: StyledElement,
    viewportWidth: Int,
    viewportHeight: Int,
    textMeasurer: TextMeasurer,
    fontFamilyFor: (List<String>) -> FontFamily? = { null },
    trimTextEdges: Boolean = true,
    checkCancellation: () -> Unit,
    onStablePages: ((List<ReaderPage>, Boolean) -> Unit)? = null,
    onPreparedFlowUsage: ((PreparedFlowUsage) -> Unit)? = null,
    imageFor: (String) -> ImageBitmap? = { null },
): List<ReaderPage> {
    checkCancellation()
    if (viewportWidth <= 0 || viewportHeight <= 0) return emptyList()
    val cfi = ChapterCfiIndex(chapter)
    checkCancellation()
    val backgroundRoot = styledRoot.authorPageBackgroundRoot(checkCancellation)
    val images = ChapterImages(chapter.path, viewportHeight.toFloat(), imageFor)
    val backgroundImage = backgroundRoot?.style?.takeIf { it.visibility == CssVisibility.Visible }
        ?.let { images.backgroundImage(it) }
    val pages = PageComposer(chapter, viewportWidth, viewportHeight, cfi, trimTextEdges,
        backgroundRoot?.style?.backgroundColor?.let { Color(it.toInt()) },
        backgroundRoot?.style?.backgroundGradient, backgroundImage, backgroundRoot?.style?.opacity ?: 1f,
        checkCancellation, onStablePages)
    val rootBox = FlowBox(0f, viewportWidth.toFloat(), viewportHeight.toFloat(), trimTextEdges)
    val prepared = PreparedChapterFlow(styledRoot, pages, checkCancellation, onPreparedFlowUsage)
    var failure: Throwable? = null
    try {
        ChapterFlow(prepared, ParagraphLayout(textMeasurer, cfi, fontFamilyFor, checkCancellation), images, checkCancellation, backgroundRoot)
            .block(styledRoot, rootBox)
        prepared.finish()
        return pages.finish()
    } catch (error: Throwable) {
        failure = error
        throw error
    } finally {
        try { prepared.clear() } catch (error: Throwable) { if (failure == null) throw error }
    }
}

internal data class FlowBox(val left: Float, val width: Float, val height: Float, val trimTextEdges: Boolean,
    val paintBackground: UInt? = null)

private class ChapterFlow(
    private val prepared: PreparedChapterFlow,
    private val paragraphs: ParagraphLayout,
    private val images: ChapterImages,
    private val checkCancellation: () -> Unit,
    private val backgroundRoot: StyledElement?,
) {
    private var textDecorationLines = emptySet<CssTextDecorationLine>()
    private val tables = TableLayout(paragraphs, images, checkCancellation)
    private val flexes = FlexLayout(paragraphs, images, checkCancellation)
    private val multicols = MulticolLayout(paragraphs, images, checkCancellation)

    fun block(node: StyledElement, parent: FlowBox, promoted: Boolean = false) {
        checkCancellation()
        val style = node.style
        if (style.display == CssDisplay.None) return
        val previousDecorations = textDecorationLines
        textDecorationLines = previousDecorations + style.textDecorationLines
        if (style.breakBefore) prepared.breakPage()
        placeBlock(node, parent, promoted)
        if (style.breakAfter) prepared.breakPage()
        textDecorationLines = previousDecorations
    }

    private fun placeBlock(node: StyledElement, parent: FlowBox, promoted: Boolean) {
        val style = node.style
        if (style.float != CssFloat.None && node.isImage()) {
            val image = images.resolve(node, parent)
            if (image.size.width > 0f && image.size.height > 0f) {
                prepared.floatImage(node, image, parent)
                return
            }
        }
        val image = if (node.isImage()) images.resolve(node, parent) else null
        val box = BlockBox(node, parent, image, node === backgroundRoot)
        val multicol = when (style.display) {
            CssDisplay.Table, CssDisplay.Flex -> null
            else -> multicols.measure(node, box.content, prepared.offset)
        }
        val table = when (style.display) {
            CssDisplay.Table -> tables.measure(node, box.content, prepared.offset)
            CssDisplay.Flex -> flexes.measure(node, box.content, prepared.offset)
            else -> null
        }
        val activeBox = if (table != null) {
            BlockBox(node, parent, image, node === backgroundRoot,
                table.width + style.padding.left.resolve(parent.width) + style.padding.right.resolve(parent.width))
        } else {
            box
        }
        val visible = style.visibility == CssVisibility.Visible
        val band = PageBand(
            style.backgroundColor?.takeIf { visible && node !== backgroundRoot }?.let { Color(it.toInt()) },
            style.backgroundGradient?.takeIf { visible && node !== backgroundRoot },
            images.backgroundImage(style)?.takeIf { visible && node !== backgroundRoot },
            activeBox.borderLeft, activeBox.borderWidth, style.border.takeIf { visible },
            images.borderImage(style)?.takeIf { visible }, style.opacity, style.clipPath,
            style.filters, style.transforms, style.transformOriginX, style.transformOriginY,
            Rect(activeBox.borderLeft, 0f, activeBox.borderLeft + activeBox.borderWidth, 0f),
            style.padding, style.margin,
            backdropFilters = style.backdropFilters,
            mixBlendMode = style.mixBlendMode,
        )
        prepared.block(PreparedBox(node, band, activeBox.insetTop, activeBox.insetBottom, activeBox::resolveHeight, promoted,
            style.margin.top.resolve(parent.width), style.margin.bottom.resolve(parent.width))) {
            if (multicol != null) {
                prepared.multicol(multicol, activeBox.content)
            } else if (table != null) {
                prepared.table(table, activeBox.content)
            } else if (image != null) {
                prepared.image(node, image, activeBox.content)
            } else {
                val flow = BlockContent(node, activeBox.content)
                node.children.forEach { child -> flow.visit(child, node, null) }
                flow.flush()
            }
        }
    }

    private inner class BlockContent(private val block: StyledElement, private val box: FlowBox) {
        private var content: InlineContent? = null
        private var firstParagraph = true

        fun visit(node: StyledNode, owner: StyledElement, background: UInt?, inlineDepth: Int = 0) {
            checkCancellation()
            when (node) {
                is StyledText -> inline().addText(
                    node.text, span(owner.style, background, owner === backgroundRoot),
                    owner.style.whiteSpace, node.sourcePath,
                )
                is StyledElement -> visitElement(node, owner.style, background, inlineDepth)
            }
            checkCancellation()
        }

        fun flush() {
            checkCancellation()
            val paragraph = content?.takeUnless(InlineContent::isEmpty)?.finish()
            content = null
            if (paragraph != null) {
                checkCancellation()
                val applyInitialLetter = firstParagraph
                firstParagraph = false
                if (block.style.writingMode != CssWritingMode.HorizontalTb) {
                    prepared.vertical(paragraphs.vertical(paragraph, block.style, box), box,
                        box.height.takeIf { block.style.height != null })
                    return
                }
                if (applyInitialLetter && block.style.initialLetterLines != null) {
                    val dropCap = paragraphs.measureWithDropCap(paragraph, block.style, box)
                    if (dropCap != null) {
                        prepared.dropCap(dropCap, box)
                        dropCap.rest.forEach { line -> prepared.line(line, box.left) }
                        return
                    }
                }
                val lines = paragraphs.measure(paragraph, block.style, box)
                checkCancellation()
                prepared.paragraph(paragraph, block.style, box, lines) { start, width ->
                    paragraphs.measureFrom(paragraph, block.style, box.copy(width = width), start)
                }
            }
        }

        private fun visitElement(node: StyledElement, parent: CssStyle, inheritedBackground: UInt?, inlineDepth: Int) {
            val style = node.style
            if (style.display == CssDisplay.None) return
            if (style.float != CssFloat.None) {
                flush()
                block(node, box)
                return
            }
            val previousDecorations = textDecorationLines
            textDecorationLines = if (style.display == CssDisplay.InlineBlock) style.textDecorationLines
                else previousDecorations + style.textDecorationLines
            val background = style.backgroundColor ?: style.backgroundGradient?.firstStopColor() ?: inheritedBackground
            when {
                node.tag == "br" -> inline().addBreak(span(style, background), node.sourcePath)
                // 注音标签从不成为正文；与独立原文坐标的忽略规则保持一致。
                node.tag in setOf("rt", "rtc", "rp") -> visitRuby(node, background, inlineDepth)
                node.flowRole(inlineDepth) != FlowRole.Inline -> {
                    flush()
                    block(node, box, node.flowRole(inlineDepth) == FlowRole.PromotedBlock)
                }
                node.isImage() -> {
                    val image = images.resolve(node, box)
                    if (image.size.width > 0f && image.size.height > 0f) {
                        inline().addImage(image, span(style, background), node.sourcePath, style.imageAlignment(parent))
                    }
                }
                else -> if (!visitRuby(node, background, inlineDepth)) visitChildren(node, background, inlineDepth)
            }
            textDecorationLines = previousDecorations
        }

        private fun visitRuby(node: StyledElement, background: UInt?, inlineDepth: Int): Boolean {
            val style = node.style
            when (node.tag) {
                "rp" -> Unit
                "rt", "rtc" -> inline().captureRubyText(node.rubyText(checkCancellation), RubyStyle(
                    span(style, background), style.rubyPosition, style.rubyAlign, style.direction,
                ))
                "ruby" -> {
                    val capture = inline()
                    capture.openRuby()
                    visitChildren(node, background, inlineDepth)
                    capture.closeRuby()
                }
                else -> return false
            }
            return true
        }

        private fun visitChildren(node: StyledElement, background: UInt?, inlineDepth: Int) {
            node.children.forEach { child -> visit(child, node, background, inlineDepth + 1) }
        }

        // 只合并绘制样式；CSS 计算值仍保留每个元素自己发起的装饰，none 不撤销祖先的线。
        private fun span(style: CssStyle, background: UInt?, pageBackground: Boolean = false): InlineStyle =
            paragraphs.span(style.copy(textDecorationLines = textDecorationLines), background, box.paintBackground, pageBackground)

        private fun inline(): InlineContent = content ?: InlineContent(prepared.offset).also { content = it }
    }
}

/** rtc 作为整体捕获，内部 rt 直接连接；独立 rt 之间的空格由 InlineContent 添加。 */
private fun StyledElement.rubyText(checkCancellation: () -> Unit): String = buildString {
    fun appendNode(node: StyledNode) {
        checkCancellation()
        when (node) {
            is StyledText -> append(node.text)
            is StyledElement -> if (node.style.display != CssDisplay.None &&
                node.source == dev.composeepub.demo.css.StyledElementSource.Document) node.children.forEach(::appendNode)
        }
    }
    appendNode(this@rubyText)
}

private fun StyledElement.authorPageBackgroundRoot(checkCancellation: () -> Unit): StyledElement? {
    checkCancellation()
    if (style.display == CssDisplay.None) return null
    if (tag == "body" && source == dev.composeepub.demo.css.StyledElementSource.Document) {
        return takeIf {
            style.visibility == CssVisibility.Visible &&
                ((style.backgroundColor?.shr(24) ?: 0u) != 0u || style.backgroundGradient != null ||
                    style.backgroundImageUrl != null)
        }
    }
    return children.filterIsInstance<StyledElement>().firstNotNullOfOrNull { it.authorPageBackgroundRoot(checkCancellation) }
}

private fun ChapterImages.backgroundImage(style: CssStyle): ReaderBackgroundImage? {
    val url = style.backgroundImageUrl ?: return null
    val bitmap = background(url) ?: return null
    return ReaderBackgroundImage(bitmap, style.backgroundRepeat, style.backgroundSize, style.backgroundPosition)
}

private fun CssStyle.imageAlignment(parent: CssStyle): InlineImageAlignment {
    val align = if (verticalAlignOffset != null) CssVerticalAlign.Baseline else verticalAlign
    val shift = if (align == CssVerticalAlign.Middle) {
        // 缺少引擎的 x-height 时，使用父字号的一半估算 x-height。
        -parent.fontSize / 4f
    } else {
        verticalAlignShift(parent.fontSize, lineHeight ?: fontSize)
    }
    return InlineImageAlignment(align, shift)
}

private class BlockBox(
    node: StyledElement,
    parent: FlowBox,
    image: ResolvedImage?,
    pageBackground: Boolean,
    forcedContentWidth: Float? = null,
) {
    private val style = node.style
    private val containingWidth = parent.width
    private val containingHeight = parent.height
    private val replaced = image != null
    private val marginLeft = style.margin.left.resolve(parent.width)
    private val paddingLeft = style.padding.left.resolve(parent.width)
    private val paddingRight = style.padding.right.resolve(parent.width)
    private val contentWidth = forcedContentWidth ?: image?.size?.width ?: style.resolveBoxWidth(parent.width)
    private val specifiedHeight = style.height?.let { style.resolveBoxHeight(parent.width, 0f, parent.height) }

    val insetTop = style.padding.top.resolve(parent.width) + style.border.top.effectiveWidth
    val insetBottom = style.padding.bottom.resolve(parent.width) + style.border.bottom.effectiveWidth
    val borderLeft = parent.left + marginLeft
    val borderWidth = paddingLeft + contentWidth + paddingRight + style.border.horizontal
    val content = FlowBox(
        borderLeft + paddingLeft + style.border.left.effectiveWidth, contentWidth, specifiedHeight ?: parent.height,
        parent.trimTextEdges && style.allowsTextEdgeTrim(ignoreBackground = pageBackground) &&
            style.border.horizontal + style.border.vertical == 0f &&
            style.minHeight == null && style.maxHeight == null,
        readerPaintBackground(
            parent.paintBackground,
            (style.backgroundColor ?: style.backgroundGradient?.firstStopColor()).takeIf { style.visibility == CssVisibility.Visible },
        ),
    )

    fun resolveHeight(measured: Float, verticalHeightResolved: Boolean): Float {
        if (replaced) return measured
        val heightStyle = if (verticalHeightResolved) style.copy(height = null) else style
        return heightStyle.resolveBoxHeight(containingWidth, measured, containingHeight)
    }
}
