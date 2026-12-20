package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssBorderSide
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
import dev.composeepub.demo.css.isRubyAnnotation

/** 一次遍历确定正文补齐资格、对齐和标点默认值。独立块读取作者链，行内后缀读取最终父值。 */
internal fun applyProseSpacingDefaults(
    root: StyledElement,
    checkCancellation: () -> Unit = {},
): StyledElement = ProseSpacingProjection(checkCancellation).project(root)

/** 只保留后代判定所需的祖先信息，子节点不再复制或回扫整条祖先链。 */
private class ProseContext(node: StyledElement, parent: ProseContext?) {
    private val css = node.style
    private val tight: Boolean = parent?.tight == true || css.lineHeight?.let { it <= css.fontSize * 1.05f } == true
    private val special: Boolean = parent?.special == true || specialElement(node)
    private val compact = parent?.tight == true && css.fontSize < parent.css.fontSize * .9f
    private val role = node.flowRole(parent?.inlineDepth ?: 0)
    private val inlineDepth: Int = if (role == FlowRole.Inline) (parent?.inlineDepth ?: 0) + 1 else 0
    val inline get() = role == FlowRole.Inline
    val ordinaryFlow: Boolean = parent?.ordinaryFlow != false && role != FlowRole.PromotedBlock &&
        css.float == CssFloat.None && css.display != CssDisplay.Flex && (css.columnCount ?: 1) <= 1 && css.columnWidth == null
    val candidate = ordinaryFlow && !special && node.source == StyledElementSource.Document && node.tag in PROSE_TAGS &&
        css.display == CssDisplay.Block && css.writingMode == CssWritingMode.HorizontalTb && css.direction == CssDirection.Ltr &&
        css.whiteSpace == CssWhiteSpace.Normal && css.position !in OUT_OF_FLOW && css.initialLetterLines == null

    fun appliesTypography(tag: String, structured: Boolean): Boolean =
        ordinaryFlow && (css.readerTypographyApplied ?: (tag !in HEADINGS && !compact && !structured))

    fun allowsDefaults(structured: Boolean): Boolean =
        !(css.authoredProseCompact ?: compact) && !(css.authoredProseStructured ?: structured)
}

private class ProseSpacingProjection(private val checkCancellation: () -> Unit) {
    fun project(node: StyledElement, parent: ProseContext? = null, inlineParent: CssStyle? = null): StyledElement {
        checkCancellation()
        val context = ProseContext(node, parent)
        val css = node.style
        val decorated = css.isDecorated()
        val text = collectText(node, context, decorated)
        val trimmed = text.cssFontValueTrim()
        val structured = decorated && '\uFFFC' !in text && trimmed.length <= 40
        val typography = context.appliesTypography(node.tag, structured)
        val prose = context.candidate && trimmed.isNotEmpty() && '\n' !in text
        // 行尾补齐排除可见的伪内容和行内浮动。标点与对齐默认值另按作者结构判断。
        val fill = prose && typography && node.allowsLineFill(checkCancellation)
        val defaults = prose && context.allowsDefaults(structured) && node.children.none(::containsBlock)
        val style = css.projected(inlineParent.takeIf { context.inline }, typography, defaults)
        val children = node.children.map { child ->
            if (child is StyledElement) project(child, context, style) else child
        }
        return node.copy(style = style, children = children, allowsProseLineFill = fill)
    }

    private fun collectText(node: StyledElement, context: ProseContext, decorated: Boolean): String {
        // 阅读覆盖已保留作者判定。只有正文候选和仍需区分短结构块的节点需要收集文字。
        val needsLength = context.ordinaryFlow && decorated && node.style.readerTypographyApplied == null
        return if (context.candidate || needsLength) ProseText(checkCancellation).collect(node) else ""
    }

    private fun CssStyle.projected(parent: CssStyle?, typography: Boolean, defaults: Boolean): CssStyle {
        val align = when {
            defaults && !hasDeclaredTextAlign && allowProseJustify -> CssTextAlign.Justify
            parent != null && inheritsTextAlign -> parent.textAlign
            else -> textAlign
        }
        val trim = when {
            defaults && !hasDeclaredTextSpacingTrim -> CssTextSpacingTrim.TrimAll
            parent != null && inheritsTextSpacingTrim -> parent.textSpacingTrim
            else -> textSpacingTrim
        }
        if (readerTypographyApplied == typography && textAlign == align && textSpacingTrim == trim) return this
        return copy(readerTypographyApplied = typography, textAlign = align, textSpacingTrim = trim)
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
        return node.tag in PROSE_BLOCK_TAGS || node.style.display == CssDisplay.Block &&
            node.flowRole(0) == FlowRole.PromotedBlock || node.children.any { containsBlock(it, direct = false) }
    }
}

private fun specialElement(node: StyledElement): Boolean {
    if (node.tag in EXCLUDED_TAGS) return true
    if (node.attributes.isEmpty()) return false
    return SEMANTIC_ATTRIBUTES.any { name ->
        val value = node.attributes[name] ?: return@any false
        value.lowercase().split(SEMANTIC_SPACE).any { token -> token in EXCLUDED_SEMANTICS || token.substringAfterLast(':') in EXCLUDED_SEMANTICS }
    }
}

private fun CssStyle.isDecorated(): Boolean {
    if (textAlign == CssTextAlign.Center || padding.left.value + padding.right.value > 0f) return true
    fun visible(side: CssBorderSide) = side.style != CssBorderStyle.None && side.width > 0f
    return visible(border.top) || visible(border.right) || visible(border.bottom) || visible(border.left)
}

/** 与冻结聚合器一致：源码空白折叠，只有保留换行与 br 产生正文 LF，伪内容另行生成。 */
internal class ProseText(private val checkCancellation: () -> Unit) {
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
                    node.isRubyAnnotation -> Unit
                    node.isImage() -> {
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

private val SEMANTIC_ATTRIBUTES = listOf("epub:type", "role", "class")
private val SEMANTIC_SPACE = Regex("\\s+")
private val PROSE_TAGS = setOf("p", "div")
private val OUT_OF_FLOW = setOf(CssPosition.Absolute, CssPosition.Fixed)
private val GENERATED_BLOCK_DISPLAYS = setOf(CssDisplay.Block, CssDisplay.Flex, CssDisplay.ListItem)
internal val HEADINGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")
private val EXCLUDED_TAGS = HEADINGS + setOf(
    "ul", "ol", "li", "dl", "dt", "dd", "table", "thead", "tbody", "tfoot", "tr", "td", "th",
    "caption", "figcaption", "nav", "pre", "code", "samp", "kbd", "header", "footer", "svg", "math",
)
internal val PROSE_BLOCK_TAGS = EXCLUDED_TAGS + setOf("div", "p", "section", "article", "aside", "blockquote", "figure", "hr", "br")
private val EXCLUDED_SEMANTICS = setOf(
    "poem", "poetry", "verse", "stanza", "linegroup", "line", "title", "subtitle", "caption", "toc", "nav", "doc-toc", "doc-subtitle",
    "doc-pageheader", "doc-pagefooter", "doc-footnote", "doc-endnote", "code",
)
