package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssVerticalAlign
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.CssWhiteSpace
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
    imageFor: (String) -> ImageBitmap? = { null },
): List<ReaderPage> {
    checkCancellation()
    if (viewportWidth <= 0 || viewportHeight <= 0) return emptyList()
    val cfi = ChapterCfiIndex(chapter)
    checkCancellation()
    val backgroundRoot = styledRoot.authorPageBackgroundRoot(checkCancellation)
    val pages = PageComposer(chapter, viewportWidth, viewportHeight, cfi, trimTextEdges,
        backgroundRoot?.style?.backgroundColor?.let { Color(it.toInt()) }, checkCancellation, onStablePages)
    val images = ChapterImages(chapter.path, viewportHeight.toFloat(), imageFor)
    val rootBox = FlowBox(0f, viewportWidth.toFloat(), viewportHeight.toFloat(), trimTextEdges)
    ChapterFlow(pages, ParagraphLayout(textMeasurer, cfi, fontFamilyFor, checkCancellation), images, checkCancellation, backgroundRoot)
        .block(styledRoot, rootBox)
    return pages.finish()
}

internal data class FlowBox(val left: Float, val width: Float, val height: Float, val trimTextEdges: Boolean,
    val paintBackground: UInt? = null)

private class ChapterFlow(
    private val pages: PageComposer,
    private val paragraphs: ParagraphLayout,
    private val images: ChapterImages,
    private val checkCancellation: () -> Unit,
    private val backgroundRoot: StyledElement?,
) {
    fun block(node: StyledElement, parent: FlowBox, trailing: Float = 0f) {
        checkCancellation()
        val style = node.style
        if (style.display == CssDisplay.None) return
        if (style.breakBefore) pages.breakPage()
        pages.keepTogether(style.breakInsideAvoid) { placeBlock(node, parent, trailing) }
        if (style.breakAfter) pages.breakPage()
    }

    private fun placeBlock(node: StyledElement, parent: FlowBox, trailing: Float) {
        val style = node.style
        pages.margin(style.margin.top.resolve(parent.width))
        val image = if (node.isImage()) images.resolve(node, parent) else null
        val box = BlockBox(node, parent, image, node === backgroundRoot)
        val visible = style.visibility == CssVisibility.Visible
        val band = PageBand(
            style.backgroundColor?.takeIf { visible && node !== backgroundRoot }?.let { Color(it.toInt()) },
            box.borderLeft, box.borderWidth, style.border.takeIf { visible },
        )
        val start = pages.beginBlock(band, box.insetTop)
        if (image != null) {
            pages.image(node, image, box.content, box.insetBottom + trailing)
        } else {
            val flow = BlockContent(node, box.content, box.insetBottom + trailing)
            val last = node.lastFlowChild(checkCancellation)
            node.children.forEachIndexed { index, child -> flow.visit(child, node, null, index == last) }
            flow.flush(box.insetBottom + trailing)
        }
        pages.endBlock(band, start, box::resolveHeight, box.insetBottom)
        pages.margin(style.margin.bottom.resolve(parent.width))
    }

    private inner class BlockContent(private val block: StyledElement, private val box: FlowBox, private val trailing: Float) {
        private var content: InlineContent? = null

        fun visit(node: StyledNode, owner: StyledElement, background: UInt?, last: Boolean) {
            checkCancellation()
            when (node) {
                is StyledText -> inline().addText(
                    node.text, paragraphs.span(owner.style, background, box.paintBackground, owner === backgroundRoot),
                    owner.style.whiteSpace, node.sourcePath,
                )
                is StyledElement -> visitElement(node, owner.style, background, last)
            }
            checkCancellation()
        }

        fun flush(trailing: Float = 0f) {
            checkCancellation()
            val paragraph = content?.takeUnless(InlineContent::isEmpty)?.finish()
            content = null
            if (paragraph != null) {
                checkCancellation()
                val lines = paragraphs.measure(paragraph, block.style, box)
                checkCancellation()
                lines.forEachIndexed { index, line ->
                    checkCancellation()
                    pages.line(line, box.left, if (index == lines.lastIndex) trailing else 0f)
                }
            }
        }

        private fun visitElement(node: StyledElement, parent: CssStyle, inheritedBackground: UInt?, last: Boolean) {
            val style = node.style
            if (style.display == CssDisplay.None) return
            val background = style.backgroundColor ?: inheritedBackground
            when {
                node.tag == "br" -> inline().addBreak(paragraphs.span(style, background, box.paintBackground), node.sourcePath)
                // 注音标签从不成为正文；与独立原文坐标的忽略规则保持一致。
                node.tag in setOf("rt", "rtc", "rp") -> visitRuby(node, background, last)
                style.display != CssDisplay.Inline && style.display != CssDisplay.InlineBlock -> {
                    flush()
                    block(node, box, if (last) trailing else 0f)
                }
                node.isImage() -> {
                    val image = images.resolve(node, box)
                    if (image.size.width > 0f && image.size.height > 0f) {
                        inline().addImage(image, paragraphs.span(style, background, box.paintBackground), node.sourcePath, style.imageAlignment(parent))
                    }
                }
                else -> if (!visitRuby(node, background, last)) visitChildren(node, background, last)
            }
        }

        private fun visitRuby(node: StyledElement, background: UInt?, last: Boolean): Boolean {
            val style = node.style
            when (node.tag) {
                "rp" -> Unit
                "rt", "rtc" -> inline().captureRubyText(node.rubyText(checkCancellation), RubyStyle(
                    paragraphs.span(style, background, box.paintBackground), style.rubyPosition, style.rubyAlign, style.direction,
                ))
                "ruby" -> {
                    val capture = inline()
                    capture.openRuby()
                    visitChildren(node, background, last)
                    capture.closeRuby()
                }
                else -> return false
            }
            return true
        }

        private fun visitChildren(node: StyledElement, background: UInt?, last: Boolean) {
            val end = node.lastFlowChild(checkCancellation)
            node.children.forEachIndexed { index, child -> visit(child, node, background, last && index == end) }
        }

        private fun inline(): InlineContent = content ?: InlineContent(pages.offset).also { content = it }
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

private fun StyledElement.lastFlowChild(checkCancellation: () -> Unit): Int = children.indexOfLast { child ->
    checkCancellation()
    when (child) {
        is StyledElement -> child.style.display != CssDisplay.None
        is StyledText -> style.whiteSpace != CssWhiteSpace.Normal && style.whiteSpace != CssWhiteSpace.NoWrap ||
            child.text.any { it != ' ' && it != '\t' && it != '\n' && it != '\r' && it != '\u000C' }
    }
}

private fun StyledElement.authorPageBackgroundRoot(checkCancellation: () -> Unit): StyledElement? {
    checkCancellation()
    if (style.display == CssDisplay.None) return null
    if (tag == "body" && source == dev.composeepub.demo.css.StyledElementSource.Document) {
        return takeIf { (style.backgroundColor?.shr(24) ?: 0u) != 0u && style.visibility == CssVisibility.Visible }
    }
    return children.filterIsInstance<StyledElement>().firstNotNullOfOrNull { it.authorPageBackgroundRoot(checkCancellation) }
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

private class BlockBox(node: StyledElement, parent: FlowBox, image: ResolvedImage?, pageBackground: Boolean) {
    private val style = node.style
    private val containingWidth = parent.width
    private val containingHeight = parent.height
    private val replaced = image != null
    private val marginLeft = style.margin.left.resolve(parent.width)
    private val paddingLeft = style.padding.left.resolve(parent.width)
    private val paddingRight = style.padding.right.resolve(parent.width)
    private val contentWidth = image?.size?.width ?: style.resolveBoxWidth(parent.width)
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
        readerPaintBackground(parent.paintBackground, style.backgroundColor.takeIf { style.visibility == CssVisibility.Visible }),
    )

    fun resolveHeight(measured: Float): Float = if (replaced) measured else
        style.resolveBoxHeight(containingWidth, measured, containingHeight)
}
