package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssVerticalAlign
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText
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
): List<ReaderPage> {
    if (viewportWidth <= 0 || viewportHeight <= 0) return emptyList()
    val cfi = ChapterCfiIndex(chapter)
    val pages = PageComposer(chapter, viewportWidth, viewportHeight, cfi, trimTextEdges)
    val images = ChapterImages(chapter.path, viewportHeight.toFloat(), imageFor)
    val rootBox = FlowBox(0f, viewportWidth.toFloat(), viewportHeight.toFloat(), trimTextEdges)
    ChapterFlow(pages, ParagraphLayout(textMeasurer, cfi, fontFamilyFor), images).block(styledRoot, rootBox)
    return pages.finish()
}

internal data class FlowBox(val left: Float, val width: Float, val height: Float, val trimTextEdges: Boolean)

private class ChapterFlow(
    private val pages: PageComposer,
    private val paragraphs: ParagraphLayout,
    private val images: ChapterImages,
) {
    fun block(node: StyledElement, parent: FlowBox) {
        val style = node.style
        if (style.display == CssDisplay.None) return
        if (style.breakBefore) pages.breakPage()
        pages.margin(style.margin.top.resolve(parent.width))
        val box = BlockBox(node, parent)
        val background = style.backgroundColor?.takeIf { style.visibility == dev.composeepub.demo.css.CssVisibility.Visible }?.let { color ->
            PageBand(Color(color.toInt()), box.borderLeft, box.borderWidth)
        }
        val start = pages.position
        pages.beginBlock(background, box.paddingTop)
        if (node.isImage()) {
            pages.image(node, images.resolve(node, parent, box.content.width), box.content)
        } else {
            val flow = BlockContent(node, box.content)
            node.children.forEach { flow.visit(it, node, null) }
            flow.flush()
        }
        pages.endBlock(background, start, box.minimumHeight, box.paddingBottom)
        pages.margin(style.margin.bottom.resolve(parent.width))
        if (style.breakAfter) pages.breakPage()
    }

    private inner class BlockContent(private val block: StyledElement, private val box: FlowBox) {
        private var content: InlineContent? = null

        fun visit(node: StyledNode, owner: StyledElement, background: UInt?) {
            when (node) {
                is StyledText -> inline().addText(
                    node.text, paragraphs.span(owner.style, background), owner.style.whiteSpace, node.sourcePath,
                )
                is StyledElement -> visitElement(node, owner.style, background)
            }
        }

        fun flush() {
            val paragraph = content?.takeUnless(InlineContent::isEmpty)?.finish()
            content = null
            if (paragraph != null) paragraphs.measure(paragraph, block.style, box).forEach { pages.line(it, box.left) }
        }

        private fun visitElement(node: StyledElement, parent: CssStyle, inheritedBackground: UInt?) {
            val style = node.style
            if (style.display == CssDisplay.None) return
            val background = style.backgroundColor ?: inheritedBackground
            when {
                node.tag == "br" -> inline().addBreak(paragraphs.span(style, background), node.sourcePath)
                style.display != CssDisplay.Inline && style.display != CssDisplay.InlineBlock -> {
                    flush()
                    block(node, box)
                }
                node.isImage() -> {
                    val image = images.resolve(node, box)
                    if (image.size.width > 0f && image.size.height > 0f) {
                        inline().addImage(image, paragraphs.span(style, background), node.sourcePath, style.imageAlignment(parent))
                    }
                }
                else -> node.children.forEach { visit(it, node, background) }
            }
        }

        private fun inline(): InlineContent = content ?: InlineContent(pages.offset).also { content = it }
    }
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

private class BlockBox(node: StyledElement, parent: FlowBox) {
    private val style = node.style
    private val marginLeft = style.margin.left.resolve(parent.width)
    private val marginRight = style.margin.right.resolve(parent.width)
    private val paddingLeft = style.padding.left.resolve(parent.width).coerceAtLeast(0f)
    private val paddingRight = style.padding.right.resolve(parent.width).coerceAtLeast(0f)
    private val availableWidth = (parent.width - marginLeft - marginRight - paddingLeft - paddingRight).coerceAtLeast(1f)
    private val contentWidth = style.width?.resolve(parent.width)?.coerceIn(1f, availableWidth) ?: availableWidth
    private val specifiedHeight = style.height?.resolve(parent.height)?.coerceAtLeast(0f)

    val paddingTop = style.padding.top.resolve(parent.width).coerceAtLeast(0f)
    val paddingBottom = style.padding.bottom.resolve(parent.width).coerceAtLeast(0f)
    val borderLeft = parent.left + marginLeft
    val borderWidth = paddingLeft + contentWidth + paddingRight
    val minimumHeight = if (node.isImage()) 0f else specifiedHeight ?: 0f
    val content = FlowBox(
        borderLeft + paddingLeft, contentWidth, specifiedHeight ?: parent.height,
        parent.trimTextEdges && style.allowsTextEdgeTrim(),
    )
}
