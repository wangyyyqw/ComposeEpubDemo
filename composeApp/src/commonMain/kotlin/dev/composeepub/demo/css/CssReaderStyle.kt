package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubElement

/** 阅读排版预设。默认字体参与继承，行高倍率作用于普通文本块。 */
data class CssReaderStyle(
    val defaultFontFamilies: List<String> = listOf("serif"),
    val lineHeightMultiplier: Float? = DEFAULT_LINE_HEIGHT,
    val justifyUnspecifiedProse: Boolean = true,
)

internal class CssReaderScope(
    context: CssElementContext,
    private val authored: ComputedCss,
    cascade: CssCascade,
    parent: CssReaderScope?,
    private val reader: CssReaderStyle,
) {
    private val tag = context.tag
    private val css = authored.style
    private val heading = tag in HEADINGS
    private val alignmentSpecified: Boolean = parent?.alignmentSpecified == true || cascade.winner(CssProperty.TextAlign) != null
    private val componentLineHeight: Boolean = parent?.componentLineHeight == true ||
        (tag != "html" && tag != "body" && cascade.winner(CssProperty.LineHeight) != null)
    private val tightAncestor: Boolean = parent?.let { it.tightAncestor || it.hasTightLineHeight() } == true
    private val preserveLayout: Boolean = parent?.preserveLayout == true || css.display in COMPONENT_DISPLAYS ||
        tag in COMPONENT_TAGS || context.element.hasTextLayoutSemantics()
    private val proseExcluded: Boolean = parent?.proseExcluded == true || tag in NON_PROSE_TAGS
    private val compact = parent != null && tightAncestor && css.fontSize < parent.css.fontSize * 0.9f

    fun textStyle(children: List<StyledNode>): CssStyle {
        if (preserveLayout || compact || css.display !in TEXT_BLOCK_DISPLAYS || children.isEmpty()) return css
        val flow = InlineFlow().apply { append(children, css.whiteSpace) }
        if (flow.text.isBlank()) return css
        val structured = !flow.hasImage && flow.text.trim().length <= 40 &&
            (css.textAlign == CssTextAlign.Center || css.padding.left.value > 0f || css.padding.right.value > 0f)
        val applyHeight = if (heading) !componentLineHeight else !structured
        val height = if (applyHeight) {
            reader.lineHeightMultiplier?.times(css.fontSize) ?: css.lineHeight
        } else css.lineHeight
        val align = if (reader.justifyUnspecifiedProse && !structured && canJustify(flow)) {
            CssTextAlign.Justify
        } else css.textAlign
        return if (height == css.lineHeight && align == css.textAlign) css else css.copy(lineHeight = height, textAlign = align)
    }

    private fun hasTightLineHeight(): Boolean = authored.lineHeight?.let {
        it.resolve(css.fontSize) <= css.fontSize * 1.05f
    } == true

    private fun canJustify(flow: InlineFlow): Boolean = (tag == "p" || tag == "div") &&
        !alignmentSpecified && !proseExcluded && !flow.hasBlock && !flow.hasBreak &&
        css.whiteSpace == CssWhiteSpace.Normal && css.writingMode == CssWritingMode.HorizontalTb &&
        css.direction == CssDirection.Ltr
}

private class InlineFlow {
    val text = StringBuilder()
    var hasImage = false
        private set
    var hasBreak = false
        private set
    var hasBlock = false
        private set

    fun append(nodes: List<StyledNode>, whiteSpace: CssWhiteSpace): Unit {
        for (node in nodes) {
            when (node) {
                is StyledText -> {
                    text.append(node.text)
                    if (whiteSpace in PRESERVED_BREAKS && node.text.any { it in "\n\r\u000C" }) hasBreak = true
                }
                is StyledElement -> when {
                    node.style.display == CssDisplay.None || node.source != StyledElementSource.Document -> Unit
                    node.tag == "br" -> hasBreak = true
                    node.style.display !in INLINE_DISPLAYS -> hasBlock = true
                    node.tag in REPLACED_TAGS -> hasImage = true
                    else -> append(node.children, node.style.whiteSpace)
                }
            }
        }
    }
}

private val HEADINGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")
private val TEXT_BLOCK_DISPLAYS = setOf(CssDisplay.Block, CssDisplay.ListItem)
private val INLINE_DISPLAYS = setOf(CssDisplay.Inline, CssDisplay.InlineBlock)
private val COMPONENT_DISPLAYS = setOf(CssDisplay.Flex, CssDisplay.Table)
private val COMPONENT_TAGS = setOf("pre", "code", "kbd", "samp", "table", "math", "svg")
private val NON_PROSE_TAGS = HEADINGS + setOf("ul", "ol", "li", "dl", "dt", "dd", "nav", "header", "footer", "figcaption")
private val REPLACED_TAGS = setOf("img", "image", "svg", "math")
private val PRESERVED_BREAKS = setOf(CssWhiteSpace.Pre, CssWhiteSpace.PreWrap, CssWhiteSpace.PreLine)
private val COMPONENT_SEMANTICS = setOf(
    "poem", "poetry", "verse", "stanza", "linegroup", "line", "title", "subtitle", "caption", "code",
    "toc", "nav", "doc-toc", "doc-subtitle", "doc-pageheader", "doc-pagefooter", "doc-footnote", "doc-endnote",
)

private fun EpubElement.hasTextLayoutSemantics(): Boolean =
    listOf("epub:type", "role", "class").any { name ->
        attributes[name]?.split(' ', '\t', '\n', '\r', '\u000C')?.any { token ->
            val value = token.lowercase()
            value in COMPONENT_SEMANTICS || value.substringAfterLast(':') in COMPONENT_SEMANTICS
        } == true
    }
