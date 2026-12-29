package dev.composeepub.demo.css

/** 阅读排版预设。默认字体参与继承，行高倍率作用于普通文本块。 */
data class CssReaderStyle(
    val defaultFontFamilies: List<String> = listOf("serif"),
    val lineHeightMultiplier: Float? = DEFAULT_LINE_HEIGHT,
    val justifyUnspecifiedProse: Boolean = true,
    /** 阅读基础字号，单位为 CSS px。作者固定字号和排版间距按此值除以 16 缩放，居中 Flex 卡片、块级书籍简介卡片或 null 设置保留原值。 */
    val fontSize: Float? = null,
    /** 普通完整正文块的上下段距，单位为 CSS px；null 保留作者值，局部作者胜出侧保持不变。 */
    val paragraphSpacing: Float? = null,
) {
    internal val overrideHeight = lineHeightMultiplier?.let { CssLineHeight(it, proportional = true) }
}

internal data class CssReaderTextStyle(
    val style: CssStyle,
    val localLineHeight: CssLocalLineHeight?,
    val overrideHeight: CssLineHeight? = null,
)

// 缺少局部值时继承父级，局部值为 null 时使用字体度量（normal）。
internal data class CssLocalLineHeight(val value: CssLineHeight?)

internal class CssReaderScope(
    element: StyledElement,
    private val authored: ComputedCss,
    private val cascade: CssReaderWinners,
    private val parent: CssReaderScope?,
    private val reader: CssReaderStyle,
    checkCancellation: () -> Unit,
) {
    private val tag = element.tag
    private val css = authored.style
    private val titleTable: Boolean = parent?.titleTable == true ||
        (css.display == CssDisplay.Table && parent?.css?.position == CssPosition.Relative &&
            reader.fontSize != null && element.isNarrowTitleTable())
    private val heading = tag in HEADINGS
    private val captionedFrame = element.hasRaisedCaption()
    private val titleFrame = reader.fontSize != null && css.display == CssDisplay.Block &&
        css.width != null && css.float == CssFloat.None && css.writingMode == CssWritingMode.HorizontalTb &&
        (cascade.unscaledWinner(CssProperty.Width, CssProperty.InlineSize)?.value as? CssMeasure)?.unit == CssUnit.Em &&
        element.hasNarrowTitleColumns()
    private val splitFragment: Boolean = parent?.let { it.splitFragment || it.css.display == CssDisplay.Inline } == true
    private val lineHeightDeclaration = cascade.unscaledWinner(CssProperty.LineHeight)
    private val hasAuthorHeight: Boolean = lineHeightDeclaration != null || parent?.hasAuthorHeight == true
    private val componentLineHeight: Boolean = parent?.componentLineHeight == true ||
        (tag != "html" && tag != "body" && lineHeightDeclaration != null)
    private val tightAncestor: Boolean = parent?.let { it.tightAncestor || it.hasTightLineHeight() } == true
    private val preserveLayout: Boolean = parent?.preserveLayout == true || css.display in COMPONENT_DISPLAYS ||
        tag in COMPONENT_TAGS || element.attributes.hasTextLayoutSemantics()
    private val compact = parent != null && tightAncestor && css.fontSize < parent.css.fontSize * 0.9f
    private val flow = if (css.display in TEXT_BLOCK_DISPLAYS) {
        InlineFlow().apply { append(element.children, css.whiteSpace, checkCancellation) }
    } else null
    // 单字宽的浮动文字用逐字换行模拟竖排，列宽和行距都应跟随该列字号。
    private val floatingWidth = if (css.float == CssFloat.None) null else
        (cascade.unscaledWinner(CssProperty.Width)?.value as? CssMeasure)?.takeIf { it.unit == CssUnit.Em }
    private val textLength = flow?.text?.toString()?.cssFontValueTrim()?.length ?: 0
    private val narrowFloat = flow != null &&
        (!flow.hasImage || textLength > 0) &&
        floatingWidth != null && floatingWidth.value >= 1f && floatingWidth.value < 2f
    private val centeredText = flow?.hasImage == false && css.textAlign == CssTextAlign.Center
    private val componentSpacing = parent?.titleFrame == true || parent?.captionedFrame == true ||
        flow?.hasImage == false && (narrowFloat ||
            parent != null && parent.css.float != CssFloat.None && lineHeightDeclaration != null)
    // 阅读行高和段距只看排版角色，普通正文的边框和字数不参与。
    private val preserveSpacing = centeredText || componentSpacing

    // 长居中展示提示仍保留间距，但允许补齐未声明的正文对齐和标点挤压。
    private val structured = componentSpacing || centeredText && (css.hasDeclaredTextAlign || textLength <= 40) ||
        flow?.hasImage == false && textLength <= 40 &&
        (css.padding.left.value + css.padding.right.value > 0f ||
            listOf(css.border.top, css.border.right, css.border.bottom, css.border.left)
                .any { it.style != CssBorderStyle.None && it.width > 0f })

    private val sizeDeclaration = cascade.unscaledWinner(CssProperty.FontSize)
    private val fontMeasure = sizeDeclaration?.value as? CssMeasure
    private val relativeSizePx: Double? = when {
        fontMeasure?.unit == CssUnit.Em -> {
            val reference = parent?.relativeSizePx
                ?: (parent?.css?.fontSize ?: reader.fontSize ?: css.fontSize).toString().toDouble()
            (fontMeasure.amount * reference).takeIf { it.toFloat() == css.fontSize }
        }
        sizeDeclaration.inherits(CssProperty.FontSize) -> parent?.relativeSizePx?.takeIf { it.toFloat() == css.fontSize }
        else -> null
    }

    fun textStyle(children: List<StyledNode>): CssReaderTextStyle {
        val style = if (reader.fontSize != null && heading && css.textAlign == CssTextAlign.Center &&
            css.writingMode == CssWritingMode.HorizontalTb && cascade.unscaledWinner(CssProperty.TextIndent) == null &&
            flow?.text?.contains('\n') == true) css.copy(textIndent = 0f, textIndentLength = CssLength(0f)) else css
        if (titleTable && css.display == CssDisplay.TableCell && !hasAuthorHeight) {
            val width = cascade.unscaledWinner(CssProperty.Width)?.value as? CssMeasure
            if (width?.unit == CssUnit.Em) return resolved(style).withSquareLines(width)
        }
        val flow = flow ?: return resolved(style)
        if (children.isEmpty()) return resolved(style)
        if (textLength == 0) {
            return resolved(if (flow.hasBlock) style.withReadingEmFrame() else style)
        }
        if (preserveLayout || compact || titleFrame) return resolved(style)
        // 没有作者行高的单字浮动列按列宽分格，避免正文行距拉长竖排标签。
        if (narrowFloat && !hasAuthorHeight) return resolved(style).withSquareLines(checkNotNull(floatingWidth))
        val applyHeight = if (heading) !componentLineHeight else !preserveSpacing
        return resolved(style.withParagraphSpacing(flow), reader.overrideHeight.takeIf { applyHeight })
    }

    private fun CssReaderTextStyle.withSquareLines(width: CssMeasure) =
        copy(localLineHeight = CssLocalLineHeight(CssLineHeight(width.value, proportional = true)))

    // 只含块级子列的定高外框在放大时需要把上下留白计入外框高度。
    private fun CssStyle.withReadingEmFrame(): CssStyle {
        if ((reader.fontSize ?: 16f) <= 16f || width?.unit != CssLengthUnit.Percent) return this
        val measure = cascade.unscaledWinner(CssProperty.Height)?.value as? CssMeasure ?: return this
        if (measure.unit != CssUnit.Em || height == null) return this
        return copy(
            height = CssLength(height.value + padding.top.resolve(0f) + padding.bottom.resolve(0f) + border.vertical),
            width = CssLength(100f, CssLengthUnit.Percent),
            boxSizing = CssBoxSizing.BorderBox,
        )
    }

    private fun CssStyle.withParagraphSpacing(flow: InlineFlow): CssStyle {
        val spacing = reader.paragraphSpacing ?: return this
        if (heading || preserveSpacing || splitFragment || flow.hasBlock || tag in SPACING_EXCLUDED_TAGS) return this
        val axes = CssAxes(css.direction, css.writingMode)
        fun side(index: Int, authored: CssLength): CssLength {
            val logical = READER_LOGICAL_MARGINS[axes.logicalAtPhysical(index)]
            return if (cascade.hasLocalAuthorWinner(READER_PHYSICAL_MARGINS[index], logical)) authored else CssLength(spacing)
        }
        // 只覆盖上下两侧，交给正式分页器按原有规则折叠相邻外边距。
        return copy(margin = margin.copy(top = side(0, margin.top), bottom = side(2, margin.bottom)))
    }

    private fun verticalMargins(): Pair<Double?, Double?>? {
        val axes = CssAxes(css.direction, css.writingMode)
        fun side(index: Int): Double? {
            val logical = READER_LOGICAL_MARGINS[axes.logicalAtPhysical(index)]
            val measure = cascade.unscaledWinner(READER_PHYSICAL_MARGINS[index], logical)?.value as? CssMeasure
            if (measure?.unit != CssUnit.Em || measure.value == 0f) return null
            return measure.value.toString().toDouble() * (relativeSizePx ?: css.fontSize.toString().toDouble())
        }
        val top = side(0)
        val bottom = side(2)
        return if (top == null && bottom == null) null else top to bottom
    }

    private fun resolved(style: CssStyle, overrideHeight: CssLineHeight? = null): CssReaderTextStyle {
        val finalStyle = style.copy(allowProseJustify = reader.justifyUnspecifiedProse,
            relativeFontSizePx = relativeSizePx,
            scaledVerticalMargins = if (flow != null && style.margin == css.margin) verticalMargins() else null,
            authoredProseCompact = compact, authoredProseStructured = structured,
            readerTypographyApplied = !heading && !compact && !centeredText && !structured)
        return CssReaderTextStyle(finalStyle, authored.localReaderLineHeight(lineHeightDeclaration), overrideHeight)
    }

    fun generatedStyle(computed: ComputedCss, cascade: CssCascade) = CssReaderTextStyle(
        computed.style.copy(allowProseJustify = reader.justifyUnspecifiedProse, authoredProseStructured = true),
        computed.localReaderLineHeight(cascade.unscaledWinner(CssProperty.LineHeight)),
    )

    private fun hasTightLineHeight(): Boolean = authored.lineHeight?.let {
        it.resolve(css.fontSize) <= css.fontSize * 1.05f
    } == true

}

private fun StyledElement.hasNarrowTitleColumns(): Boolean {
    var hasHeading = false
    for (child in children) {
        if (child is StyledText && child.text.isBlank()) continue
        if (child !is StyledElement || child.style.display != CssDisplay.Block) return false
        val width = child.style.width ?: return false
        val size = child.style.fontSize
        if (width.unit != CssLengthUnit.Px || width.value < size || width.value >= 2f * size) return false
        if (child.tag in HEADINGS) hasHeading = true
    }
    return hasHeading
}

/** 仅识别定位容器里单行、逐字居中且顶端对齐的文字列，普通数据表仍使用作者盒模型。 */
private fun StyledElement.isNarrowTitleTable(): Boolean {
    val child = children.filterIsInstance<StyledElement>().singleOrNull() ?: return false
    val row = if (child.tag == "tbody") child.children.filterIsInstance<StyledElement>().singleOrNull() else child
    if (row?.tag != "tr") return false
    val cells = row.children.filterIsInstance<StyledElement>()
    return cells.isNotEmpty() && cells.all { cell ->
        val style = cell.style
        val width = style.width
        cell.tag == "td" && style.textAlign == CssTextAlign.Center && style.verticalAlign == CssVerticalAlign.Top &&
            width?.unit == CssLengthUnit.Px && width.value >= style.fontSize && width.value < 2f * style.fontSize &&
            cell.children.singleOrNull() is StyledText
    }
}

private fun ComputedCss.localReaderLineHeight(declaration: CssDeclaration?): CssLocalLineHeight? =
    if (declaration.inherits(CssProperty.LineHeight)) null else CssLocalLineHeight(lineHeight)

private class InlineFlow {
    val text = StringBuilder()
    private var pendingSpace = false
    var hasImage = false
        private set
    var hasBlock = false
        private set

    fun append(nodes: List<StyledNode>, whiteSpace: CssWhiteSpace, checkCancellation: () -> Unit): Unit {
        for (node in nodes) {
            checkCancellation()
            when (node) {
                is StyledText -> appendText(node.text, whiteSpace, checkCancellation)
                is StyledElement -> when {
                    node.style.display == CssDisplay.None || node.source != StyledElementSource.Document -> Unit
                    node.tag == "br" -> {
                        pendingSpace = false
                        if (text.isNotEmpty()) text.append('\n')
                    }
                    node.isRubyAnnotation -> Unit
                    node.style.display !in INLINE_DISPLAYS -> hasBlock = true
                    node.tag in REPLACED_TAGS ||
                        node.tag == "object" && node.attributes["data"]?.isNotBlank() == true -> hasImage = true
                    else -> {
                        append(node.children, node.style.whiteSpace, checkCancellation)
                    }
                }
            }
        }
        checkCancellation()
    }

    private fun appendText(raw: String, whiteSpace: CssWhiteSpace, checkCancellation: () -> Unit) {
        val collapse = whiteSpace != CssWhiteSpace.Pre && whiteSpace != CssWhiteSpace.PreWrap
        for (char in raw) {
            checkCancellation()
            when {
                char == '\n' && whiteSpace in PRESERVED_BREAKS -> {
                    flushSpace()
                    text.append(char)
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

private val SPACING_EXCLUDED_TAGS = setOf("html", "body", "reader-anonymous", "li")
private val HEADINGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")
private val READER_PHYSICAL_MARGINS = listOf(
    CssProperty.MarginTop, CssProperty.MarginRight, CssProperty.MarginBottom, CssProperty.MarginLeft,
)
private val READER_LOGICAL_MARGINS = listOf(
    CssProperty.MarginBlockStart, CssProperty.MarginBlockEnd, CssProperty.MarginInlineStart, CssProperty.MarginInlineEnd,
)
private val TEXT_BLOCK_DISPLAYS = setOf(CssDisplay.Block, CssDisplay.ListItem)
private val INLINE_DISPLAYS = setOf(CssDisplay.Inline, CssDisplay.InlineBlock)
private val COMPONENT_DISPLAYS = setOf(
    CssDisplay.Flex, CssDisplay.Table, CssDisplay.TableRowGroup, CssDisplay.TableHeaderGroup,
    CssDisplay.TableFooterGroup, CssDisplay.TableRow, CssDisplay.TableCell, CssDisplay.TableCaption,
)
private val COMPONENT_TAGS = setOf("pre", "code", "kbd", "samp", "table", "math", "svg")
private val REPLACED_TAGS = setOf("img", "image", "svg", "math")
private val PRESERVED_BREAKS = setOf(CssWhiteSpace.Pre, CssWhiteSpace.PreWrap, CssWhiteSpace.PreLine)
private val COMPONENT_SEMANTICS = setOf(
    "poem", "poetry", "verse", "stanza", "linegroup", "line", "title", "subtitle", "caption", "code",
    "toc", "nav", "doc-toc", "doc-subtitle", "doc-pageheader", "doc-pagefooter", "doc-footnote", "doc-endnote",
)

private fun Map<String, String>.hasTextLayoutSemantics(): Boolean =
    listOf("epub:type", "role", "class").any { name ->
        this[name]?.split(' ', '\t', '\n', '\r', '\u000C')?.any { token ->
            val value = token.lowercase()
            value in COMPONENT_SEMANTICS || value.substringAfterLast(':') in COMPONENT_SEMANTICS
        } == true
    }
