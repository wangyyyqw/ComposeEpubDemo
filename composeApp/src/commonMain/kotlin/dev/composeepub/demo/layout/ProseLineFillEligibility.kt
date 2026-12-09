package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssBorderStyle
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssPosition
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.CssWhiteSpace
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.cssFontValueTrim

/** 保留在段落与所有续片内的真实块资格，不由阅读覆盖对象是否存在推断。 */
internal data class ProseLineFillOwner(val eligible: Boolean)

internal fun applyProseLineFillEligibility(root: StyledElement, checkCancellation: () -> Unit): StyledElement =
    ProseLineFillEligibility(checkCancellation).project(root)

private class ProseLineFillEligibility(private val checkCancellation: () -> Unit) {
    fun project(node: StyledElement, ancestors: List<StyledElement> = emptyList(),
        inlineDepth: Int = 0, promotedAncestor: Boolean = false): StyledElement {
        checkCancellation()
        val role = node.flowRole(inlineDepth)
        val promoted = promotedAncestor || role == FlowRole.PromotedBlock
        val text = textOf(node)
        val appliesTypography = (node.style.readerTypographyApplied ?: ordinaryBody(node, ancestors, text)) &&
            !promoted && (ancestors + node).none { element ->
                val css = element.style
                css.float != CssFloat.None || css.display == CssDisplay.Flex ||
                    (css.columnCount ?: 1) > 1 || css.columnWidth != null
            }
        val eligible = appliesTypography && isProse(node, ancestors, text) &&
            !hasGeneratedAffix(node) && !hasInlineFloat(node)
        val depth = if (role == FlowRole.Inline) inlineDepth + 1 else 0
        val children = node.children.map { child ->
            if (child is StyledElement) project(child, ancestors + node, depth, promoted) else child
        }
        return node.copy(style = node.style.copy(readerTypographyApplied = appliesTypography),
            children = children, allowsProseLineFill = eligible)
    }

    private fun ordinaryBody(node: StyledElement, ancestors: List<StyledElement>, text: String): Boolean {
        if (node.tag in headings) return false
        val css = node.style
        val compact = ancestors.lastOrNull()?.let { parent ->
            css.fontSize < parent.style.fontSize * .9f && ancestors.any { ancestor ->
                ancestor.style.lineHeight?.let { it <= ancestor.style.fontSize * 1.05f } == true
            }
        } == true
        val structured = '\uFFFC' !in text && text.cssFontValueTrim().length <= 40 &&
            (css.textAlign == CssTextAlign.Center || css.hasLineFillBorder() ||
                css.padding.left.value + css.padding.right.value > 0f)
        return !compact && !structured
    }

    private fun isProse(node: StyledElement, ancestors: List<StyledElement>, text: String): Boolean {
        val css = node.style
        if (node.source != StyledElementSource.Document || node.tag !in setOf("p", "div") ||
            text.cssFontValueTrim().isEmpty() || '\n' in text || css.display != CssDisplay.Block ||
            css.writingMode != CssWritingMode.HorizontalTb || css.direction != CssDirection.Ltr ||
            css.whiteSpace != CssWhiteSpace.Normal || css.position in outOfFlow || css.float != CssFloat.None ||
            (css.columnCount ?: 1) > 1 || css.columnWidth != null || css.initialLetterLines != null
        ) return false
        if ((ancestors + node).any(::specialElement)) return false
        return node.children.none { containsBlock(it, 0) }
    }

    private fun containsBlock(node: StyledNode, inlineDepth: Int): Boolean {
        checkCancellation()
        if (node !is StyledElement || node.source != StyledElementSource.Document) return false
        // helper 消费原 selector 子树；即使隐藏，真实块标签仍是结构门禁。
        if (node.tag in blockTags || node.flowRole(inlineDepth) != FlowRole.Inline) return true
        return node.children.any { containsBlock(it, inlineDepth + 1) }
    }

    private fun hasGeneratedAffix(node: StyledElement): Boolean = node.children.any { child ->
        checkCancellation()
        child is StyledElement && child.source != StyledElementSource.Document &&
            child.style.display != CssDisplay.None && textOf(child).isNotEmpty()
    }

    private fun hasInlineFloat(node: StyledElement): Boolean = node.children.any { child ->
        checkCancellation()
        child is StyledElement && child.source == StyledElementSource.Document &&
            child.style.display != CssDisplay.None &&
            (child.style.float != CssFloat.None || hasInlineFloat(child))
    }

    private fun textOf(node: StyledElement): String = LineFillText(checkCancellation).collect(node)
}

private class LineFillText(private val checkCancellation: () -> Unit) {
    private val text = StringBuilder()
    private var pendingSpace = false

    fun collect(node: StyledElement): String {
        append(node.children, node.style.whiteSpace)
        return text.toString()
    }

    private fun append(nodes: List<StyledNode>, whitespace: CssWhiteSpace) {
        for (child in nodes) {
            checkCancellation()
            when (child) {
                is StyledText -> appendText(child.text, whitespace)
                is StyledElement -> when {
                    child.source != StyledElementSource.Document || child.style.display == CssDisplay.None -> Unit
                    child.tag == "br" -> { pendingSpace = false; if (text.isNotEmpty()) text.append('\n') }
                    child.tag in setOf("rt", "rtc", "rp") -> Unit
                    child.tag in setOf("img", "image") || child.tag == "object" && child.attributes["data"]?.isNotBlank() == true -> {
                        flushSpace(); text.append('\uFFFC')
                    }
                    else -> append(child.children, child.style.whiteSpace)
                }
            }
        }
    }

    private fun appendText(raw: String, whitespace: CssWhiteSpace) {
        val collapse = whitespace != CssWhiteSpace.Pre && whitespace != CssWhiteSpace.PreWrap
        val keepNewlines = whitespace in setOf(CssWhiteSpace.Pre, CssWhiteSpace.PreWrap, CssWhiteSpace.PreLine)
        for (char in raw) {
            checkCancellation()
            when {
                char == '\n' && keepNewlines -> { flushSpace(); text.append(char) }
                collapse && char in " \t\n\r\u000C" -> pendingSpace = true
                else -> { flushSpace(); text.append(char) }
            }
        }
    }

    private fun flushSpace() {
        if (pendingSpace && text.isNotEmpty() && text.last() != '\n' && text.last() != ' ') text.append(' ')
        pendingSpace = false
    }
}

private fun CssStyle.hasLineFillBorder(): Boolean = listOf(border.top, border.right, border.bottom, border.left)
    .any { it.style != CssBorderStyle.None && it.width > 0f }

private fun specialElement(node: StyledElement): Boolean = node.tag in excludedTags ||
    sequenceOf("epub:type", "role", "class").mapNotNull(node.attributes::get).any { value ->
        value.lowercase().split(Regex("\\s+")).any { token ->
            token in excludedSemantics || token.substringAfterLast(':') in excludedSemantics
        }
    }

private val headings = setOf("h1", "h2", "h3", "h4", "h5", "h6")
private val outOfFlow = setOf(CssPosition.Absolute, CssPosition.Fixed)
private val excludedTags = headings + setOf("ul", "ol", "li", "dl", "dt", "dd", "table", "thead", "tbody", "tfoot", "tr", "td", "th",
    "caption", "figcaption", "nav", "pre", "code", "samp", "kbd", "header", "footer", "svg", "math")
private val blockTags = excludedTags + setOf("div", "p", "section", "article", "aside", "blockquote", "figure", "hr", "br")
private val excludedSemantics = setOf("poem", "poetry", "verse", "stanza", "linegroup", "line", "title", "subtitle", "caption", "toc", "nav",
    "doc-toc", "doc-subtitle", "doc-pageheader", "doc-pagefooter", "doc-footnote", "doc-endnote", "code")
