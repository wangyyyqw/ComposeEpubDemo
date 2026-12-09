package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssBorderStyle
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssPosition
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.CssTextSpacingTrim
import dev.composeepub.demo.css.CssWhiteSpace
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.cssFontValueTrim

/** 正式构流前只投影正文两项缺省值；独立块仍从作者链开始，行内后缀读取最终父值。 */
internal fun applyProseSpacingDefaults(
    root: StyledElement,
    checkCancellation: () -> Unit = {},
): StyledElement = ProseSpacingProjection(checkCancellation).project(root)

private class ProseSpacingProjection(private val checkCancellation: () -> Unit) {
    fun project(
        node: StyledElement,
        ancestors: List<StyledElement> = emptyList(),
        inlineDepth: Int = 0,
        inlineParent: CssStyle? = null,
        promotedAncestor: Boolean = false,
    ): StyledElement {
        checkCancellation()
        val role = node.flowRole(inlineDepth)
        val generated = node.source != StyledElementSource.Document
        val promoted = promotedAncestor || role == FlowRole.PromotedBlock
        var style = node.style
        if (inlineParent != null && role == FlowRole.Inline) {
            style = style.copy(
                textAlign = if (style.inheritsTextAlign) inlineParent.textAlign else style.textAlign,
                textSpacingTrim = if (style.inheritsTextSpacingTrim) inlineParent.textSpacingTrim else style.textSpacingTrim,
            )
        }
        if (!generated && !promoted && isProse(node, ancestors)) {
            style = style.copy(
                textAlign = if (!style.hasDeclaredTextAlign && style.allowProseJustify) CssTextAlign.Justify else style.textAlign,
                textSpacingTrim = if (!style.hasDeclaredTextSpacingTrim) CssTextSpacingTrim.TrimAll else style.textSpacingTrim,
            )
        }
        val chain = ancestors + node
        val depth = if (role == FlowRole.Inline) inlineDepth + 1 else 0
        val children = node.children.map { child ->
            if (child is StyledElement) project(child, chain, depth, style, promoted) else child
        }
        return if (style == node.style && children == node.children) node else node.copy(style = style, children = children)
    }

    private fun isProse(node: StyledElement, ancestors: List<StyledElement>): Boolean {
        val style = node.style
        if (node.tag !in PROSE_TAGS || style.display != CssDisplay.Block ||
            style.writingMode != CssWritingMode.HorizontalTb || style.direction != CssDirection.Ltr ||
            style.whiteSpace != CssWhiteSpace.Normal || style.position in OUT_OF_FLOW || style.float != CssFloat.None ||
            (style.columnCount ?: 1) > 1 || style.columnWidth != null || style.initialLetterLines != null
        ) return false
        if (specialElement(node) || ancestors.any(::specialElement) || node.children.any(::containsBlock)) return false
        if (ancestors.any { ancestor ->
                val css = ancestor.style
                css.float != CssFloat.None || css.display == CssDisplay.Flex ||
                    (css.columnCount ?: 1) > 1 || css.columnWidth != null
            }) return false
        if (style.authoredProseCompact ?: compact(style, ancestors)) return false
        val text = ProseText(checkCancellation).collect(node)
        if (text.cssFontValueTrim().isEmpty() || '\n' in text) return false
        val structured = style.authoredProseStructured ?: ('\uFFFC' !in text && text.cssFontValueTrim().length <= 40 &&
            (style.textAlign == CssTextAlign.Center || style.hasVisibleBorder() ||
                style.padding.left.value + style.padding.right.value > 0f))
        return !structured
    }

    private fun compact(style: CssStyle, ancestors: List<StyledElement>): Boolean {
        val parent = ancestors.lastOrNull()?.style ?: return false
        return style.fontSize < parent.fontSize * .9f && ancestors.any { ancestor ->
            ancestor.style.lineHeight?.let { it <= ancestor.style.fontSize * 1.05f } == true
        }
    }

    private fun containsBlock(node: StyledNode): Boolean = containsBlock(node, direct = true)

    private fun containsBlock(node: StyledNode, direct: Boolean): Boolean {
        checkCancellation()
        if (node !is StyledElement) return false
        if (node.source != StyledElementSource.Document) {
            // 块伪元素使宿主保留容器，正文改走 reader-anonymous；脱流伪元素不参与。
            return direct && node.style.position !in OUT_OF_FLOW && node.style.display in GENERATED_BLOCK_DISPLAYS
        }
        // 原行内元素被 CSS 提升后，前后正文也成为独立匿名片段。
        return node.tag in BLOCK_TAGS || node.style.display == CssDisplay.Block &&
            node.flowRole(0) == FlowRole.PromotedBlock || node.children.any { containsBlock(it, direct = false) }
    }
}

private fun specialElement(node: StyledElement): Boolean {
    if (node.tag in EXCLUDED_TAGS) return true
    return sequenceOf("epub:type", "role", "class").mapNotNull(node.attributes::get).any { value ->
        value.lowercase().split(Regex("\\s+")).any { token -> token in EXCLUDED_SEMANTICS || token.substringAfterLast(':') in EXCLUDED_SEMANTICS }
    }
}

private fun CssStyle.hasVisibleBorder(): Boolean = listOf(border.top, border.right, border.bottom, border.left)
    .any { it.style != CssBorderStyle.None && it.width > 0f }

/** 与冻结聚合器一致：源码空白折叠，只有保留换行与 br 产生正文 LF，伪内容另行生成。 */
private class ProseText(private val checkCancellation: () -> Unit) {
    private val text = StringBuilder()
    private var pendingSpace = false

    fun collect(node: StyledElement): String {
        append(node.children, node.style.whiteSpace)
        return text.toString()
    }

    private fun append(nodes: List<StyledNode>, whiteSpace: CssWhiteSpace) {
        for (node in nodes) {
            checkCancellation()
            when (node) {
                is StyledText -> appendText(node.text, whiteSpace)
                is StyledElement -> when {
                    node.source != StyledElementSource.Document || node.style.display == CssDisplay.None -> Unit
                    node.tag == "br" -> {
                        pendingSpace = false
                        if (text.isNotEmpty()) text.append('\n')
                    }
                    node.tag in RUBY_ANNOTATIONS -> Unit
                    node.tag == "img" || node.tag == "image" || node.tag == "object" && node.attributes["data"]?.isNotBlank() == true -> {
                        flushSpace()
                        text.append('\uFFFC')
                    }
                    else -> append(node.children, node.style.whiteSpace)
                }
            }
        }
    }

    private fun appendText(raw: String, whiteSpace: CssWhiteSpace) {
        val collapse = whiteSpace != CssWhiteSpace.Pre && whiteSpace != CssWhiteSpace.PreWrap
        val keepNewlines = whiteSpace == CssWhiteSpace.Pre || whiteSpace == CssWhiteSpace.PreWrap || whiteSpace == CssWhiteSpace.PreLine
        for (char in raw) {
            checkCancellation()
            when {
                char == '\n' && keepNewlines -> {
                    flushSpace()
                    text.append('\n')
                }
                collapse && char in " \t\n\r\u000C" -> pendingSpace = true
                else -> {
                    flushSpace()
                    text.append(char)
                }
            }
        }
    }

    private fun flushSpace() {
        if (pendingSpace && text.isNotEmpty() && text.last() != '\n' && text.last() != ' ') text.append(' ')
        pendingSpace = false
    }
}

private val PROSE_TAGS = setOf("p", "div")
private val OUT_OF_FLOW = setOf(CssPosition.Absolute, CssPosition.Fixed)
private val GENERATED_BLOCK_DISPLAYS = setOf(CssDisplay.Block, CssDisplay.Flex, CssDisplay.ListItem)
private val RUBY_ANNOTATIONS = setOf("rt", "rtc", "rp")
private val EXCLUDED_TAGS = setOf(
    "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "li", "dl", "dt", "dd", "table", "thead", "tbody", "tfoot", "tr", "td", "th",
    "caption", "figcaption", "nav", "pre", "code", "samp", "kbd", "header", "footer", "svg", "math",
)
private val BLOCK_TAGS = EXCLUDED_TAGS + setOf("div", "p", "section", "article", "aside", "blockquote", "figure", "hr", "br")
private val EXCLUDED_SEMANTICS = setOf(
    "poem", "poetry", "verse", "stanza", "linegroup", "line", "title", "subtitle", "caption", "toc", "nav", "doc-toc", "doc-subtitle",
    "doc-pageheader", "doc-pagefooter", "doc-footnote", "doc-endnote", "code",
)
