package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubText

/**
 * 计算章节样式并保留 EPUB 原始节点和子节点下标。布局遍历应在 display: none 处跳过子树。
 * baseFontSize 为 CSS px，baseLineHeight 为无单位的行高倍率。作者声明可覆盖这些初始值。
 */
fun styleChapter(
    chapter: EpubChapter,
    baseFontSize: Float = DEFAULT_FONT_SIZE,
    baseLineHeight: Float = DEFAULT_LINE_HEIGHT,
    loadResource: (String) -> ByteArray? = { null },
): StyledElement = prepareChapterStyles(chapter, baseFontSize, baseLineHeight, loadResource = loadResource).root

fun styleChapter(chapter: EpubChapter, loadResource: (String) -> ByteArray?): StyledElement =
    styleChapter(chapter, DEFAULT_FONT_SIZE, DEFAULT_LINE_HEIGHT, loadResource)

/** 传入阅读预设计算排版用样式，基础字号仍用于作者级联。 */
fun styleChapter(
    chapter: EpubChapter,
    readerStyle: CssReaderStyle,
    baseFontSize: Float = DEFAULT_FONT_SIZE,
    baseLineHeight: Float = DEFAULT_LINE_HEIGHT,
    loadResource: (String) -> ByteArray? = { null },
): StyledElement = prepareChapterStyles(chapter, baseFontSize, baseLineHeight, readerStyle, loadResource).root

data class StyledChapter(val root: StyledElement, val fontFaces: List<CssFontFace>)

/** 一次读取作者样式表及其导入，返回样式树与按声明顺序排列的书内字体描述符。 */
fun prepareChapterStyles(
    chapter: EpubChapter,
    baseFontSize: Float = DEFAULT_FONT_SIZE,
    baseLineHeight: Float = DEFAULT_LINE_HEIGHT,
    readerStyle: CssReaderStyle? = null,
    loadResource: (String) -> ByteArray? = { null },
): StyledChapter {
    val author = CssStyleSheets(loadResource).readAuthor(chapter.styleSheets)
    val defaults = ComputedCss(
        CssStyle(
            fontSize = baseFontSize,
            lineHeight = baseFontSize * baseLineHeight,
            fontFamilies = readerStyle?.defaultFontFamilies.orEmpty(),
        ),
        CssLineHeight(baseLineHeight, proportional = true),
    )
    val styler = ChapterStyler(UA_RULES + author.rules, baseFontSize, readerStyle)
    val root = styler.style(CssElementContext(chapter.root), emptyList(), defaults)
    return StyledChapter(root, author.fontFaces)
}

private class ChapterStyler(
    private val rules: List<CssRule>,
    private val baseFontSize: Float,
    private val readerStyle: CssReaderStyle?,
) {
    fun style(
        context: CssElementContext,
        path: List<Int>,
        parent: ComputedCss,
        chapterRootFont: Float? = null,
        readerParent: CssReaderScope? = null,
    ): StyledElement {
        val matched = matchRules(context)
        val cascade = matched.getValue(StyledElementSource.Document)
        cascade.add(presentationalHints(context), CssOrigin.Presentation)
        val inline = context.element.attributes["style"]
        if (!inline.isNullOrBlank()) {
            cascade.add(parseCssDeclarations(CssCursor(inline).withoutComments()), CssOrigin.Inline)
        }
        val computed = CssStyleComputer(cascade, parent, chapterRootFont, baseFontSize).compute()
        val readerScope = readerStyle?.let { CssReaderScope(context, computed, cascade, readerParent, it) }
        val rootFont = chapterRootFont ?: computed.style.fontSize
        val children = buildList {
            if (computed.style.display != CssDisplay.None) {
                generated(matched[StyledElementSource.Before], context, computed, rootFont, StyledElementSource.Before)?.let(::add)
            }
            addAll(styleChildren(context, path, computed, rootFont, readerScope))
            if (computed.style.display != CssDisplay.None) {
                generated(matched[StyledElementSource.After], context, computed, rootFont, StyledElementSource.After)?.let(::add)
            }
        }
        val usedStyle = readerScope?.textStyle(children) ?: computed.style
        return StyledElement(context.element.tag, context.element.attributes, usedStyle, children, sourcePath = path)
    }

    private fun matchRules(context: CssElementContext): Map<StyledElementSource, CssCascade> {
        val matched = mutableMapOf(StyledElementSource.Document to CssCascade())
        for (rule in rules) {
            if (!rule.selector.matches(context)) continue
            matched.getOrPut(rule.selector.source, ::CssCascade).add(rule.declarations, rule.origin, rule.selector.specificity)
        }
        return matched
    }

    private fun styleChildren(
        context: CssElementContext,
        path: List<Int>,
        parent: ComputedCss,
        rootFont: Float,
        readerParent: CssReaderScope?,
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
                    style(childContext, childPath, parent, rootFont, readerParent)
                }
            }
        }
    }

    private fun generated(
        cascade: CssCascade?,
        context: CssElementContext,
        parent: ComputedCss,
        rootFont: Float,
        source: StyledElementSource,
    ): StyledElement? {
        val computed = CssStyleComputer(cascade ?: return null, parent, rootFont, baseFontSize).compute()
        val content = computed.content ?: return null
        if (computed.style.display == CssDisplay.None) return null
        val text = buildString {
            for (part in content) append(when (part) {
                is CssContentPart.Text -> part.text
                is CssContentPart.Attribute -> context.element.attributes[part.name].orEmpty()
            })
        }
        val tag = if (source == StyledElementSource.Before) "::before" else "::after"
        return StyledElement(tag, emptyMap(), computed.style, listOf(StyledText(text)), source = source)
    }
}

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
