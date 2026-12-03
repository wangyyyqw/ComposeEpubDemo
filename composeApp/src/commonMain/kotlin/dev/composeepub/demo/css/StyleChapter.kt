package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubText

/**
 * 计算章节样式并保留 EPUB 原始节点和子节点下标。布局遍历应在 display: none 处跳过子树。
 * baseFontSize 为 CSS px，baseLineHeight 为无单位的行高倍率，null 表示 normal。作者声明可覆盖这些初始值。
 */
fun styleChapter(
    chapter: EpubChapter,
    baseFontSize: Float = DEFAULT_FONT_SIZE,
    baseLineHeight: Float? = DEFAULT_LINE_HEIGHT,
    loadResource: (String) -> ByteArray? = { null },
): StyledElement = prepareChapterStyles(chapter, baseFontSize, baseLineHeight, loadResource = loadResource).root

fun styleChapter(chapter: EpubChapter, loadResource: (String) -> ByteArray?): StyledElement =
    styleChapter(chapter, DEFAULT_FONT_SIZE, DEFAULT_LINE_HEIGHT, loadResource)

/** 传入阅读预设计算排版用样式，baseFontSize 作为作者样式的初始字号。 */
fun styleChapter(
    chapter: EpubChapter,
    readerStyle: CssReaderStyle,
    baseFontSize: Float = DEFAULT_FONT_SIZE,
    baseLineHeight: Float? = DEFAULT_LINE_HEIGHT,
    loadResource: (String) -> ByteArray? = { null },
): StyledElement = prepareChapterStyles(chapter, baseFontSize, baseLineHeight, readerStyle, loadResource).root

data class StyledChapter(val root: StyledElement, val fontFaces: List<CssFontFace>)

/** 一次读取作者样式表及其导入，返回样式树与按声明顺序排列的书内字体描述符。 */
fun prepareChapterStyles(
    chapter: EpubChapter,
    baseFontSize: Float = DEFAULT_FONT_SIZE,
    baseLineHeight: Float? = DEFAULT_LINE_HEIGHT,
    readerStyle: CssReaderStyle? = null,
    loadResource: (String) -> ByteArray? = { null },
): StyledChapter {
    val author = CssStyleSheets(loadResource).readAuthor(chapter.styleSheets)
    val defaults = ComputedCss(
        CssStyle(
            fontSize = baseFontSize,
            lineHeight = baseLineHeight?.let { baseFontSize * it },
            fontFamilies = readerStyle?.defaultFontFamilies.orEmpty(),
        ),
        baseLineHeight?.let { CssLineHeight(it, proportional = true) },
    )
    val styler = ChapterStyler(UA_RULES + author.rules, baseFontSize, readerStyle)
    val root = styler.styleRoot(chapter.root, defaults)
    return StyledChapter(root, author.fontFaces)
}

private class ChapterStyler(
    private val rules: List<CssRule>,
    private val baseFontSize: Float,
    private val readerStyle: CssReaderStyle?,
) {
    private val readerStyles = mutableMapOf<Pair<List<Int>, StyledElementSource>, ReaderStyleEntry>()

    fun styleRoot(root: EpubElement, defaults: ComputedCss): StyledElement {
        val styled = style(CssElementContext(root), emptyList(), defaults)
        val reader = readerStyle ?: return styled
        val reading = resolveReaderStyle(styled, reader)
        return resolveReaderLineHeight(reading, defaults.lineHeight, defaults.lineHeight, emptyList())
    }

    private fun style(
        context: CssElementContext,
        path: List<Int>,
        parent: ComputedCss,
        chapterRootFont: Float? = null,
    ): StyledElement {
        val matched = matchRules(context)
        val cascade = matched.getValue(StyledElementSource.Document)
        cascade.add(presentationalHints(context), CssOrigin.Presentation)
        val inline = context.element.attributes["style"]
        if (!inline.isNullOrBlank()) {
            cascade.add(parseCssDeclarations(CssCursor(inline).withoutComments()), CssOrigin.Inline)
        }
        val computed = CssStyleComputer(cascade, parent, chapterRootFont, baseFontSize).compute()
        rememberReaderInput(path, StyledElementSource.Document, computed, cascade)
        val rootFont = chapterRootFont ?: computed.style.fontSize
        fun pseudo(source: StyledElementSource): StyledElement? {
            val rules = matched[source] ?: return null
            val result = CssStyleComputer(rules, computed, rootFont, baseFontSize).compute()
            val content = result.content ?: return null
            if (result.style.display == CssDisplay.None) return null
            rememberReaderInput(path, source, result, rules)
            return generated(source, context, content, result.style)
        }
        val children = buildList {
            if (computed.style.display != CssDisplay.None) {
                pseudo(StyledElementSource.Before)?.let(::add)
            }
            addAll(styleChildren(context, path, computed, rootFont))
            if (computed.style.display != CssDisplay.None) {
                pseudo(StyledElementSource.After)?.let(::add)
            }
        }
        return StyledElement(context.element.tag, context.element.attributes, computed.style, children, sourcePath = path)
    }

    private fun rememberReaderInput(
        path: List<Int>, source: StyledElementSource, computed: ComputedCss, cascade: CssCascade,
    ) {
        if (readerStyle != null) readerStyles[path to source] = ReaderStyleEntry(computed, cascade)
    }

    // 作者树只算一次。以完整作者流判定正文资格，再自顶向下应用阅读字号，盒模型不重新解算。
    private fun resolveReaderStyle(
        node: StyledElement, reader: CssReaderStyle, parent: CssReaderScope? = null, ownerPath: List<Int> = emptyList(),
    ): StyledElement {
        val path = node.sourcePath ?: ownerPath
        val entry = readerStyles.getValue(path to node.source)
        val scope = if (node.source == StyledElementSource.Document) {
            CssReaderScope(node, entry.computed, entry.cascade, parent, reader)
        } else null
        val text = scope?.textStyle(node.children) ?: checkNotNull(parent).generatedStyle(entry.computed, entry.cascade)
        entry.text = text
        val children = if (scope == null) node.children else node.children.map { child ->
            if (child is StyledElement) resolveReaderStyle(child, reader, scope, path) else child
        }
        return node.copy(style = text.style, children = children)
    }

    // 阅读行高作用于当前文本块和其中的行内内容。独立块按作者继承值评估自己的阅读覆盖。
    private fun resolveReaderLineHeight(
        node: StyledElement,
        authoredParent: CssLineHeight?,
        usedParent: CssLineHeight?,
        ownerPath: List<Int>,
    ): StyledElement {
        val path = node.sourcePath ?: ownerPath
        val text = readerStyles[path to node.source]?.text
        val local = text?.localLineHeight
        val authored = if (local == null) authoredParent else local.value
        val used = when {
            text?.lineHeightMultiplier != null -> CssLineHeight(text.lineHeightMultiplier, proportional = true)
            local == null && node.inheritsInlineLineHeight() -> usedParent
            else -> authored
        }
        val pixels = used?.resolve(node.style.fontSize)
        var childrenChanged = false
        val children = node.children.map { child ->
            val resolved = if (child is StyledElement) resolveReaderLineHeight(child, authored, used, path) else child
            if (resolved !== child) childrenChanged = true
            resolved
        }
        if (!childrenChanged && pixels == node.style.lineHeight) return node
        val style = if (pixels == node.style.lineHeight) node.style else node.style.copy(lineHeight = pixels)
        return node.copy(style = style, children = if (childrenChanged) children else node.children)
    }

    private fun matchRules(context: CssElementContext): Map<StyledElementSource, CssCascade> {
        val matched = mutableMapOf(StyledElementSource.Document to CssCascade())
        for (rule in rules) {
            if (!rule.selector.matches(context)) continue
            matched.getOrPut(rule.selector.source, ::CssCascade).add(
                rule.declarations, rule.origin, rule.selector.specificity, rule.selector.locallyScoped,
            )
        }
        return matched
    }

    private fun styleChildren(
        context: CssElementContext,
        path: List<Int>,
        parent: ComputedCss,
        rootFont: Float,
    ): List<StyledNode> {
        val raw = context.element.children
        val siblingCount = raw.count { it is EpubElement }
        var previous: CssElementContext? = null
        return raw.mapIndexed { index, child ->
            val childPath = path + index
            when (child) {
                is EpubText -> StyledText(child.text, childPath)
                is EpubElement -> {
                    val childContext = CssElementContext(child, context, previous, siblingCount)
                    previous = childContext
                    style(childContext, childPath, parent, rootFont)
                }
            }
        }
    }

    private fun generated(
        source: StyledElementSource,
        context: CssElementContext,
        content: List<CssContentPart>,
        style: CssStyle,
    ): StyledElement {
        val text = buildString {
            for (part in content) append(when (part) {
                is CssContentPart.Text -> part.text
                is CssContentPart.Attribute -> context.element.attributes[part.name].orEmpty()
            })
        }
        val tag = if (source == StyledElementSource.Before) "::before" else "::after"
        return StyledElement(tag, emptyMap(), style, listOf(StyledText(text)), source = source)
    }

    private class ReaderStyleEntry(val computed: ComputedCss, val cascade: CssCascade) {
        var text: CssReaderTextStyle? = null
    }
}

private fun StyledElement.inheritsInlineLineHeight(): Boolean = source != StyledElementSource.Document ||
    style.display == CssDisplay.Inline || style.display == CssDisplay.InlineBlock

private val SIZE_ATTRIBUTES = setOf("img", "svg", "video", "canvas", "object", "embed", "iframe", "input", "table", "td", "th")
private val ALIGN_ATTRIBUTES = setOf("p", "div", "table", "td", "th", "h1", "h2", "h3", "h4", "h5", "h6")

private fun presentationalHints(context: CssElementContext): List<CssDeclaration> = buildList {
    val attributes = context.element.attributes
    attributes["dir"]?.lowercase()?.let(::cssDirection)?.let { add(CssDeclaration(CssProperty.Direction, it)) }
    if (context.tag in ALIGN_ATTRIBUTES) {
        attributes["align"]?.lowercase()?.let(::cssTextAlign)?.let { add(CssDeclaration(CssProperty.TextAlign, it)) }
    }
    if (context.tag in SIZE_ATTRIBUTES) {
        for ((name, property) in listOf("width" to CssProperty.Width, "height" to CssProperty.Height)) {
            val raw = attributes[name]?.cssTrim()?.lowercase() ?: continue
            val size = cssMeasure(raw)?.takeIf { it.value >= 0f } ?: raw.toIntOrNull()?.takeIf { it >= 0 }
                ?.let { CssMeasure(it.toFloat(), CssUnit.Px) }
            if (size != null) add(CssDeclaration(property, size))
        }
    }
}
