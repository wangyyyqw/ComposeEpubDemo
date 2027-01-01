package dev.composeepub.demo.css

/** 阅读排版预设。普通正文使用阅读字号和行高，保留局部相对字号及独立排版组件。 */
data class CssReaderStyle(
    val defaultFontFamilies: List<String> = listOf("serif"),
    val lineHeightMultiplier: Float? = DEFAULT_LINE_HEIGHT,
    val justifyUnspecifiedProse: Boolean = true,
    /** 普通正文的阅读字号，单位为 CSS px。 */
    val fontSize: Float? = null,
    /** 普通正文上下段距，单位为 CSS px。逐侧保留局部作者声明。 */
    val paragraphSpacing: Float? = null,
) {
    internal val overrideHeight = lineHeightMultiplier?.let { CssLineHeight(it, proportional = true) }
}

internal data class CssReaderTextStyle(
    val style: CssStyle,
    val localLineHeight: CssLocalLineHeight?,
    val naturalFlexLineHeight: Boolean = false,
    val proseLineHeight: CssLineHeight? = null,
)

// 缺少局部值时继承父级，局部值为 null 时使用字体度量（normal）。
internal data class CssLocalLineHeight(val value: CssLineHeight?)

internal class CssReaderScope(
    element: StyledElement,
    private val authored: ComputedCss,
    private val cascade: CssReaderWinners,
    private val parent: CssReaderScope?,
    private val reader: CssReaderStyle,
) {
    private val css = authored.style
    private val floatingImage = css.float != CssFloat.None && element.containsOnlyImages()
    private val inlineImage = element.tag == "img" && css.display == CssDisplay.Inline &&
        css.float == CssFloat.None && parent?.imageRow != true && css.writingMode == CssWritingMode.HorizontalTb
    private val imageRow = css.float == CssFloat.None && element.containsOnlyImages()
    // 居中扉页通过宽空格留出一行，普通无装饰的占位段仍折叠。
    val wideSpaceOnly = element.isWideSpaceParagraph() && css.textAlign != CssTextAlign.Center && !css.needsSpaceLineBox()
    private val textWidth = if (css.display == CssDisplay.Block && css.width != null && reader.fontSize != null &&
        css.writingMode == CssWritingMode.HorizontalTb
    ) {
        val width = cascade.unscaledWinner(CssProperty.Width, CssProperty.InlineSize)?.value as? CssMeasure
        width?.takeIf { it.unit == CssUnit.Em && element.hasInlineTextOnly() }
    } else null
    private val marginFont = authored.authorFont?.takeIf { element.isEmptyTextBlock() }
    private val lineDeclaration = cascade.unscaledWinner(CssProperty.LineHeight)
    private val localLineHeight = authored.localReaderLineHeight(lineDeclaration)
    private val lineUnit = (lineDeclaration?.value as? CssMeasure)?.unit
    private val keepLineHeight: Boolean = if (localLineHeight == null) parent?.keepLineHeight == true
        else lineDeclaration?.important == true || lineUnit == CssUnit.Px ||
            (lineUnit != CssUnit.Em && cascade.hasScopedWinner(CssProperty.LineHeight))
    private val hasLineHeight: Boolean = parent?.hasLineHeight == true || localLineHeight != null
    private val sizeDeclaration = cascade.unscaledWinner(CssProperty.FontSize)
    private val fontMeasure = sizeDeclaration?.value as? CssMeasure
    // 仅整章从右向左续栏的正文使用阅读行高，不改横排章节中的局部竖排名签。
    private val verticalBody: Boolean = css.writingMode == CssWritingMode.VerticalRl &&
        (element.tag == "html" || element.tag == "body" || parent?.verticalBody == true)
    private val textFlow: Boolean = parent?.textFlow != false && !authored.inTable &&
        (css.display == CssDisplay.Block || css.display == CssDisplay.ListItem) &&
        css.position != CssPosition.Absolute && css.position != CssPosition.Fixed && css.float == CssFloat.None &&
        (css.writingMode == CssWritingMode.HorizontalTb || verticalBody) && css.columnWidth == null && (css.columnCount ?: 1) == 1
    private val ordinary: Boolean = textFlow && parent?.ordinary != false && css.display == CssDisplay.Block &&
        element.tag !in NON_PROSE_CONTAINERS
    // 普通标题不继承文档的正文行高，保留标题和局部容器显式指定的行高。
    private val sectionHeight: Boolean = parent?.sectionHeight == true ||
        (element.tag != "html" && element.tag != "body" && localLineHeight != null)
    private val heading = ordinary && element.tag in HEADING_TAGS && !sectionHeight
    private val tight: Boolean = parent?.tight == true || css.hasTightLineHeight
    private val compact = parent?.tight == true && css.isSmallRelativeTo(parent.css)
    private val prose = ordinary && !compact && element.isProseBlock()
    private val shortLabel = (element.tag == "p" || textFlow) && element.isShortDisplayText()
    private val shortParagraph = element.tag == "p" && shortLabel
    private val centeredHeading = ordinary && element.tag in HEADING_TAGS && css.textAlign == CssTextAlign.Center
    private val centeredLabel = ordinary && shortParagraph && css.textAlign == CssTextAlign.Center
    // 带框长段与居中长段的行高独立于字号覆盖判断。
    private val framedProse = ordinary && !compact && !prose && !shortLabel &&
        element.isProseBlock(allowFrame = true)
    // 显式分行的题署保留作者行高。
    private val centeredProse = ordinary && !compact && css.textAlign == CssTextAlign.Center &&
        css.whiteSpace == CssWhiteSpace.Normal && (element.tag == "p" || element.tag == "div") &&
        element.hasInlineTextOnly() && !shortLabel &&
        element.children.none { it is StyledElement && it.tag == "br" }
    private val singleImageBox = imageRow && element.tag == "div" &&
        element.children.count { it is StyledElement && it.style.display != CssDisplay.None } == 1
    private val flowingText = prose || ordinary && !compact && element.isProseBlock(readingFlow = true)
    private val localPercent = (lineDeclaration?.value as? CssMeasure)?.takeIf {
        element.tag == "p" && it.unit == CssUnit.Percent && cascade.hasLocalWinner(CssProperty.LineHeight)
    }
    private val paragraphFont = authored.authorFont?.takeIf {
        flowingText && element.tag != "div" || element.tag == "figure" && css.display == CssDisplay.Block
    }
    // 整章竖排按列推进，上下边距控制列的起止位置。
    private val spacing = if (wideSpaceOnly) 0f else reader.paragraphSpacing?.takeIf {
        !verticalBody && css.display == CssDisplay.Block &&
            (imageRow && !singleImageBox || flowingText || element.tag == "p" && !shortParagraph)
    }
    // 独立换行按阅读行高占位，混排段落及带局部行高的组件沿用作者声明。
    private val breakRow = ordinary && !compact && !prose && element.isBreakRow()
    private val globalSize = element.tag in PROSE_BASES && !cascade.hasScopedWinner(CssProperty.FontSize)
    private val relativeChain: Boolean = parent?.relativeChain == true ||
        element.tag != "html" && css.hasExplicitFontSize && fontMeasure != null && fontMeasure.unit != CssUnit.Px

    // 块级弹性容器向文字项传递字号基准，容器本身的尺寸、间距和行内弹性盒仍走各自的计算。
    private val flexContainer: Boolean = css.display == CssDisplay.Flex && !authored.inTable &&
        css.writingMode == CssWritingMode.HorizontalTb && (parent?.textFlow == true || parent?.flexContainer == true)
    // 只覆盖正文中的普通弹性行，居中卡片和嵌套组件保留书内固定字号。
    private val proseFlexRow = flexContainer && parent?.textFlow == true &&
        (css.flexDirection == CssFlexDirection.Row || css.flexDirection == CssFlexDirection.RowReverse) &&
        (css.justifyContent != CssJustifyContent.Center || css.alignItems != CssAlignItems.Center)
    private val flexText = parent?.flexContainer == true && css.display == CssDisplay.Block &&
        css.writingMode == CssWritingMode.HorizontalTb && css.position != CssPosition.Absolute &&
        css.position != CssPosition.Fixed && element.hasInlineTextOnly()

    // 全局 body 只提供书内基准，局部相对声明逐级相乘。根相对字号还参与墨屿的文档基准折算。
    private val relativeBase: Float? = when {
        reader.fontSize == null || !(textFlow || flexContainer || flexText) -> null
        fontMeasure?.unit == CssUnit.Px || globalSize && fontMeasure?.unit == CssUnit.Number -> reader.fontSize
        element.tag == "html" -> rootBasis(reader.fontSize)
        element.tag == "body" && globalSize && fontMeasure != null ->
            if (fontMeasure.unit == CssUnit.Rem) reader.fontSize else parent?.bodySize
        fontMeasure?.unit == CssUnit.Rem -> fontMeasure.length(0f, reader.fontSize).value
        fontMeasure?.unit == CssUnit.Calc -> scaledCalculation(reader.fontSize)
        else -> sizeDeclaration.inlineSize(parent?.relativeBase)
    }
    private val bodySize = relativeBase.takeIf { textFlow }
    // 居中短题和浮图沿用正文比例，固定字号的组件保留原值。
    private val scale: Float = when {
        authored.inTable || reader.fontSize == null || css.fontSize <= 0f -> 1f
        element.tag == "html" || element.tag == "body" -> (bodySize ?: css.fontSize) / css.fontSize
        fontMeasure != null && fontMeasure.unit != CssUnit.Em && fontMeasure.unit != CssUnit.Percent -> 1f
        else -> parent?.scale ?: 1f
    }
    // 标题沿用完整相对字号链，固定字号标题和没有文字的装饰块不参与换算。
    private val headingSize = bodySize?.takeIf {
        element.tag in HEADING_TAGS && fontMeasure?.unit != CssUnit.Px &&
            css.writingMode == CssWritingMode.HorizontalTb && !element.isEmptyTextBlock() && !imageRow
    }
    // 定高框中的单字浮动列模拟竖排，框与各列的 em 需沿用同一阅读倍率。
    private val columnFrame = reader.fontSize != null && textFlow && !verticalBody && css.height != null &&
        (cascade.unscaledWinner(CssProperty.Height, CssProperty.BlockSize)?.value as? CssMeasure)?.unit == CssUnit.Em &&
        element.hasOnlyFloatColumns()
    private val framedColumn: Boolean = parent?.columnFrame == true && css.float != CssFloat.None
    private val component = headingSize != null && headingSize != css.fontSize ||
        scale != 1f && css.writingMode == CssWritingMode.HorizontalTb && (
            columnFrame || framedColumn || floatingImage ||
                element.tag == "img" && (parent?.floatingImage == true || css.float != CssFloat.None) ||
                element.tag == "p" && css.textAlign == CssTextAlign.Center &&
                fontMeasure?.unit != CssUnit.Px && !element.isEmptyTextBlock() && !imageRow)
    private val flexRootSize: Float? = reader.fontSize?.takeIf {
        !authored.inTable && css.writingMode == CssWritingMode.HorizontalTb &&
            (element.style.isInlineFlex || parent?.flexRootSize != null)
    }
    // 普通行内块的盒模型使用书内根字号，文字字号仍由阅读样式决定。
    private val bookRootSize: Float = authored.authorFont?.root ?: parent?.bookRootSize ?: css.fontSize
    private fun boxRootSize(style: CssStyle): Float? =
        if (style.isOrdinaryInlineBlock && reader.fontSize != null && !authored.inTable &&
            style.writingMode == CssWritingMode.HorizontalTb) bookRootSize else flexRootSize

    private val readingSize: Float? = when {
        flexText && fontMeasure?.unit != CssUnit.Px -> relativeBase
        flexText && parent?.proseFlexRow == true && element.tag in TEXT_COLUMNS && !shortLabel -> reader.fontSize
        bodySize != null && !compact && element.tag !in HEADING_TAGS &&
            (!shortLabel || genericPaddedProse(element)) && (flowingText || element.hasInlineTextOnly()) ->
            if (globalSize && parent?.relativeChain != true) reader.fontSize else bodySize
        headingSize != null -> headingSize
        component -> css.fontSize * scale
        css.display == CssDisplay.Inline && flexRootSize == null && element.tag !in INLINE_MEDIA ->
            sizeDeclaration.inlineSize(parent?.inlineBase)
        flexRootSize != null || css.display == CssDisplay.Inline || css.display == CssDisplay.InlineBlock ->
            sizeDeclaration.inlineSize(parent?.readingSize)
        else -> null
    }

    // 混合块中的行内标签也能继承正文基准，局部字号和标题仍以自身为准。
    private val inlineBase: Float? = readingSize ?: bodySize?.takeIf {
        ordinary && !compact && fontMeasure == null && element.tag !in HEADING_TAGS
    }
    private val inlineLabel = css.display == CssDisplay.Inline && flexRootSize == null && readingSize != null &&
        readingSize != css.fontSize && !authored.inTable && css.writingMode == CssWritingMode.HorizontalTb &&
        element.tag !in INLINE_MEDIA

    // 只有横向内边距且字号来自通用规则的短段，仍按普通正文替换字号。
    private fun genericPaddedProse(element: StyledElement): Boolean =
        element.tag == "p" && !centeredLabel && css.hasExplicitFontSize && !cascade.hasScopedWinner(CssProperty.FontSize) &&
            css.border.horizontal + css.border.vertical == 0f && css.height == null && css.maxHeight == null

    private fun rootBasis(size: Float): Float {
        if (!globalSize || fontMeasure == null || fontMeasure.unit == CssUnit.Rem) return size
        val font = authored.authorFont
        val root = font?.root ?: css.fontSize
        return if (root > 0f) size * (font?.base ?: size) / root else size
    }

    private fun scaledCalculation(size: Float): Float {
        val font = authored.authorFont
        val reference = parent?.authored?.authorFont?.size ?: parent?.css?.fontSize
        val ratio = if (parent?.relativeBase != null && reference != null && reference > 0f) parent.relativeBase / reference
            else size / (font?.base ?: size)
        return (font?.size ?: css.fontSize) * ratio
    }

    private fun CssDeclaration?.inlineSize(base: Float?): Float? {
        if (base == null) return null
        if (inherits(CssProperty.FontSize)) return base
        val measure = this?.value as? CssMeasure ?: return null
        if (measure.unit == CssUnit.Rem) return reader.fontSize?.let { measure.length(0f, it).value }
        if (measure.unit != CssUnit.Em && measure.unit != CssUnit.Percent && measure.unit != CssUnit.Ex) return null
        return measure.length(base, 0f).resolve(base)
    }

    private val relativeSizePx: Double? = when {
        fontMeasure?.unit == CssUnit.Em -> {
            val reference = parent?.relativeSizePx
                ?: (parent?.css?.fontSize ?: reader.fontSize ?: css.fontSize).toString().toDouble()
            (fontMeasure.amount * reference).takeIf { it.toFloat() == css.fontSize }
        }
        sizeDeclaration.inherits(CssProperty.FontSize) -> parent?.relativeSizePx?.takeIf { it.toFloat() == css.fontSize }
        else -> null
    }

    // 局部相对字号和继承相对字号的正文按同一倍率投影 em、rem 外边距。
    // 全局规则只替换文字，段落的盒模型仍以作者字号为准。
    private val columnSize = when {
        !textFlow || css.writingMode != CssWritingMode.HorizontalTb || reader.fontSize == null -> null
        element.tag in HEADING_TAGS && fontMeasure?.unit == CssUnit.Px -> authored.authorFont?.size
        headingSize != null -> headingSize
        readingSize == null || element.tag !in TEXT_COLUMNS || shortLabel || compact || imageRow -> null
        sizeDeclaration == null && parent?.globalSize == true -> null
        fontMeasure?.unit != CssUnit.Px && (parent?.relativeChain == true || !globalSize) -> readingSize
        // 普通段落的横向 em 缩进跟随阅读字号，书内段距由 paragraphFont 解算。
        element.tag == "p" && globalSize && fontMeasure?.unit != CssUnit.Px -> null
        sizeDeclaration != null -> authored.authorFont?.size
        else -> null
    }

    private fun columnMargin(measure: CssMeasure, size: Float): CssLength {
        val original = authored.authorFont?.size ?: css.fontSize
        val root = if (original > 0f) bookRootSize * (size / original) else bookRootSize
        return measure.length(size, root)
    }

    fun textStyle(): CssReaderTextStyle {
        val size = readingSize ?: css.fontSize
        val indent = when {
            // 居中标题不沿用正文首行缩进，标题自身声明的缩进（含 inherit）仍生效。
            centeredHeading && !cascade.hasAuthorWinner(CssProperty.TextIndent, CssProperty.TextIndent) -> CssLength(0f)
            centeredLabel && !cascade.hasScopedWinner(CssProperty.TextIndent) -> CssLength(0f)
            reader.fontSize == null -> css.textIndentLength
            else -> readerIndent(size)
        }
        val root = boxRootSize(css) ?: bookRootSize.takeIf { inlineLabel }
        val basis = when {
            root != null -> cascade.inlineBoxStyle(css, size, root, reader.fontSize, inlineLabel)
            component || inlineImage && size != css.fontSize -> componentBox(size)
            else -> css
        }
        val margin = if (root != null) basis.margin else readerMargins()
        val resolved = basis.copy(width = textWidth?.length(size, 0f) ?: basis.width,
            margin = margin, allowProseJustify = reader.justifyUnspecifiedProse,
            fontSize = size, textIndentLength = indent, textIndent = if (indent.unit == CssLengthUnit.Px) indent.value else 0f,
            relativeFontSizePx = relativeSizePx.takeIf { size == css.fontSize },
            authoredImageRowMargin = css.margin.takeIf { imageRow && margin != it },
            scaledVerticalMargins = if (margin == css.margin) verticalMargins() else null,
            authoredProseCompact = compact, authoredProseStructured = shortLabel)
        // 弹性项按字体度量排版，仅排除阅读倍率，保留祖先及本项声明的行高。
        val natural = parent?.css?.display == CssDisplay.Flex && !hasLineHeight && reader.lineHeightMultiplier != null
        val measure = lineDeclaration?.value as? CssMeasure
        val body = !shortLabel && (flowingText || framedProse || centeredProse)
        val height = reader.overrideHeight?.let { override ->
            when {
                framedColumn && !hasLineHeight -> CssLineHeight(1f, proportional = true)
                // 局部百分比按最终字号计算，行内后代继承确定的长度。
                body && localPercent != null -> CssLineHeight(localPercent.length(size, 0f).resolve(size), false)
                heading || body -> override
                breakRow && !keepLineHeight -> override
                else -> null
            }
        }
        // 仅有内距的短题可使用阅读字号，但通用的百分比行高仍是书内计算值。
        val preservePercent = shortLabel && lineUnit == CssUnit.Percent && !component && localPercent == null
        val local = if (!preservePercent && (component || size != css.fontSize) && measure != null &&
            (lineUnit == CssUnit.Percent || lineUnit == CssUnit.Em)) {
            CssLocalLineHeight(CssLineHeight(measure.length(size, 0f).resolve(size), proportional = false))
        } else localLineHeight
        return CssReaderTextStyle(resolved, local, natural, height)
    }

    private fun componentBox(size: Float): CssStyle {
        fun em(property: CssProperty, logical: CssProperty): CssLength? {
            val value = cascade.unscaledWinner(property, logical)?.value as? CssMeasure
            return value?.takeIf { it.unit == CssUnit.Em }?.length(size, 0f)
        }
        val axes = CssAxes(css.direction, css.writingMode)
        fun padding(index: Int, current: CssLength) =
            em(PADDINGS.physical[index], PADDINGS.logical[axes.logicalAtPhysical(index)]) ?: current
        val inset = css.padding
        // 百分宽列框放大后先占满版心，最终可用宽度要到分页时才确定。
        val expand = columnFrame && size > css.fontSize && css.width?.unit == CssLengthUnit.Percent
        val box = css.copy(
            width = if (expand) null else em(CssProperty.Width, CssProperty.InlineSize) ?: css.width,
            height = em(CssProperty.Height, CssProperty.BlockSize) ?: css.height,
            padding = CssInsets(padding(0, inset.top), padding(1, inset.right), padding(2, inset.bottom), padding(3, inset.left)),
        )
        if (!expand && !framedColumn) return box
        // 保留正 em 间距的来源。仅凭换算后的像素无法区分同宽的固定边距。
        fun space(group: InsetGroup, index: Int): Float {
            val length = em(group.physical[index], group.logical[axes.logicalAtPhysical(index)])
            return length?.value?.coerceAtLeast(0f) ?: 0f
        }
        val spacing = CssColumnSpacing(space(PADDINGS, 3), space(PADDINGS, 1),
            if (expand) 0f else space(MARGINS, 3), if (expand) 0f else space(MARGINS, 1))
        val parts = box.components
        return box.copy(backgroundPosition = box.backgroundPosition.withComponents(
            parts.copy(box = parts.box.copy(columnSpacing = spacing))))
    }

    private fun readerIndent(size: Float): CssLength {
        val measure = cascade.unscaledWinner(CssProperty.TextIndent)?.value as? CssMeasure
        // 仅重算本段声明。混合百分比保留到行宽确定，根相对长度按书内根字号换算。
        return measure?.length(size, bookRootSize) ?: css.textIndentLength
    }

    private fun readerMargins(): CssInsets {
        val margin = css.margin
        // 纯图行的顶部 em 来自作者字号，阅读段距仍只补未指定的间距。
        val imageFont = authored.authorFont?.takeIf { imageRow }
        if (!component && columnSize == null && spacing == null && marginFont == null &&
            imageFont == null && paragraphFont == null) return margin
        val axes = CssAxes(css.direction, css.writingMode)
        fun side(index: Int, current: CssLength): CssLength {
            val physical = MARGINS.physical[index]
            val logical = MARGINS.logical[axes.logicalAtPhysical(index)]
            val declaration = cascade.unscaledWinner(physical, logical)
            val measure = declaration?.value as? CssMeasure
            if (spacing != null && (index == 0 || index == 2)) {
                // 正文段距按目标元素判断，祖先选择器不算自身限定。纯图行仅覆盖通用清零。
                val reset = when {
                    flowingText -> !cascade.hasLocalWinner(physical, logical)
                    imageRow && current == CssLength(0f) -> !cascade.hasScopedWinner(physical) && !cascade.hasScopedWinner(logical)
                    else -> false
                }
                if (!cascade.hasAuthorWinner(physical, logical) ||
                    reset && declaration?.important != true) return CssLength(spacing)
                // 开启阅读段距后仍胜出的书内声明按作者字号解算。
                if (paragraphFont != null && measure != null) return measure.length(paragraphFont.size, paragraphFont.root)
            }
            if (measure == null) return current
            if (columnSize != null && (measure.unit == CssUnit.Em || measure.unit == CssUnit.Rem)) {
                return columnMargin(measure, columnSize)
            }
            if (component && measure.unit == CssUnit.Em) return measure.length(readingSize ?: css.fontSize, 0f)
            val font = marginFont ?: imageFont?.takeIf { index == 0 }
                ?: paragraphFont?.takeIf { verticalBody || index == 0 || index == 2 }
                ?: return current
            if (imageFont != null && marginFont == null && measure.unit != CssUnit.Em) return current
            return measure.length(font.size, font.root)
        }
        return CssInsets(side(0, margin.top), side(1, margin.right), side(2, margin.bottom), side(3, margin.left))
    }

    private fun verticalMargins(): Pair<Double?, Double?>? {
        val axes = CssAxes(css.direction, css.writingMode)
        fun side(index: Int): Double? {
            val logical = MARGINS.logical[axes.logicalAtPhysical(index)]
            val measure = cascade.unscaledWinner(MARGINS.physical[index], logical)?.value as? CssMeasure
            if (measure?.unit != CssUnit.Em || measure.value == 0f) return null
            return measure.value.toString().toDouble() * (relativeSizePx ?: css.fontSize.toString().toDouble())
        }
        val top = side(0)
        val bottom = side(2)
        return if (top == null && bottom == null) null else top to bottom
    }

    fun generatedStyle(computed: ComputedCss, cascade: CssCascade): CssReaderTextStyle {
        val size = cascade.unscaledWinner(CssProperty.FontSize).inlineSize(readingSize) ?: computed.style.fontSize
        val style = boxRootSize(computed.style)?.let { cascade.inlineBoxStyle(computed.style, size, it, reader.fontSize) }
            ?: computed.style
        return CssReaderTextStyle(
            style.copy(fontSize = size, allowProseJustify = reader.justifyUnspecifiedProse, authoredProseStructured = true),
            computed.localReaderLineHeight(cascade.unscaledWinner(CssProperty.LineHeight)),
        )
    }

}

private fun ComputedCss.localReaderLineHeight(declaration: CssDeclaration?): CssLocalLineHeight? =
    if (declaration.inherits(CssProperty.LineHeight)) null else CssLocalLineHeight(lineHeight)

private val CssStyle.isOrdinaryInlineBlock get() = display == CssDisplay.InlineBlock && !isInlineFlex

private fun CssReaderWinners.inlineBoxStyle(
    style: CssStyle, size: Float, root: Float, readerRoot: Float?, inlineLabel: Boolean = false,
): CssStyle {
    // 标签自身字号为 rem 时，墨屿先按书内字号解算盒子，再随文字调整直接声明的 em、rem 外边距。
    val font = unscaledWinner(CssProperty.FontSize)?.value as? CssMeasure
    val rooted = style.isOrdinaryInlineBlock && font?.unit == CssUnit.Rem
    val boxSize = if (rooted) font.length(0f, root).value else size
    fun length(property: CssProperty, logical: CssProperty? = null, margin: Boolean = false): CssLength? {
        val raw = unscaledWinner(property, logical)?.value
        val measure = (raw as? CssFlexBasis)?.measure ?: raw as? CssMeasure ?: return null
        if (measure.unit == CssUnit.Px || measure.unit == CssUnit.Percent) return null
        if (rooted && margin && (measure.unit == CssUnit.Em || measure.unit == CssUnit.Rem)) {
            return measure.length(size, readerRoot ?: root)
        }
        return measure.length(boxSize, root)
    }
    val axes = CssAxes(style.direction, style.writingMode)
    fun insets(group: InsetGroup, original: CssInsets): CssInsets {
        fun side(index: Int, current: CssLength): CssLength {
            val value = length(group.physical[index], group.logical[axes.logicalAtPhysical(index)], group === MARGINS)
                ?: return current
            return if (group === PADDINGS) value.copy(value = value.value.coerceAtLeast(0f),
                calculation = value.calculation?.nonNegative()) else value
        }
        return CssInsets(side(0, original.top), side(1, original.right), side(2, original.bottom), side(3, original.left))
    }
    val padding = insets(PADDINGS, style.padding)
    val margin = insets(MARGINS, style.margin)
    val border = if (inlineLabel || style.isOrdinaryInlineBlock) inlineBorders(style.border, axes, boxSize, root) else style.border
    if (inlineLabel) return style.copy(border = border, padding = padding, margin = margin)
    return style.copy(
        border = border, padding = padding, margin = margin,
        width = length(CssProperty.Width, CssProperty.InlineSize) ?: style.width,
        height = length(CssProperty.Height, CssProperty.BlockSize) ?: style.height,
        minWidth = length(CssProperty.MinWidth, CssProperty.MinInlineSize) ?: style.minWidth,
        maxWidth = length(CssProperty.MaxWidth, CssProperty.MaxInlineSize) ?: style.maxWidth,
        minHeight = length(CssProperty.MinHeight, CssProperty.MinBlockSize) ?: style.minHeight,
        maxHeight = length(CssProperty.MaxHeight, CssProperty.MaxBlockSize) ?: style.maxHeight,
        flexBasis = length(CssProperty.FlexBasis) ?: style.flexBasis,
        rowGap = length(CssProperty.RowGap)?.resolveOrNull(0f)?.coerceAtLeast(0f) ?: style.rowGap,
        columnGap = length(CssProperty.ColumnGap)?.resolveOrNull(0f)?.coerceAtLeast(0f) ?: style.columnGap,
    )
}

private fun CssReaderWinners.inlineBorders(border: CssBorders, axes: CssAxes, size: Float, root: Float): CssBorders {
    fun edge(index: Int, current: CssBorderSide): CssBorderSide {
        val logical = LOGICAL_BORDER_WIDTHS[axes.logicalAtPhysical(index)]
        val width = unscaledWinner(BORDER_WIDTHS[index], logical)?.value as? CssMeasure ?: return current
        if (width.unit == CssUnit.Px) return current
        val value = width.length(size, root).resolveOrNull(0f) ?: return current
        return current.copy(width = value.coerceAtLeast(0f))
    }
    return CssBorders(edge(0, border.top), edge(1, border.right), edge(2, border.bottom), edge(3, border.left))
}

internal val CssStyle.hasTightLineHeight: Boolean get() = lineHeight?.let { it <= fontSize * 1.05f } == true
internal fun CssStyle.isSmallRelativeTo(parent: CssStyle): Boolean = fontSize < parent.fontSize * .9f

private val TEXT_COLUMNS = setOf("p", "div", "pre", "blockquote")
private val PROSE_BASES = TEXT_COLUMNS + setOf("html", "body")
private val INLINE_MEDIA = setOf("img", "image", "svg", "object")
private val NON_PROSE_CONTAINERS = setOf("pre", "code", "nav", "figure", "figcaption", "header", "footer", "aside")

/** 居中或带框的短段保留原有段距，默认的 1em 也按该段字号参与相邻外边距折叠。 */
internal fun StyledElement.isShortDisplayText(): Boolean {
    if (style.textAlign != CssTextAlign.Center && style.border.horizontal + style.border.vertical == 0f &&
        style.padding.left.value + style.padding.right.value <= 0f) return false
    var length = 0
    var pending = 0
    var collapsed = false
    fun append(text: String, mode: CssWhiteSpace): Boolean {
        val collapse = mode == CssWhiteSpace.Normal || mode == CssWhiteSpace.NoWrap
        for (char in text) {
            val space = collapse && char in CSS_SPACE
            if (space && collapsed) continue
            collapsed = space
            if (char.isWhitespace() || char == '\u0085' || char == '\ufeff') {
                if (length > 0) pending++
            } else {
                length += pending + 1
                if (length > 40) return false
                pending = 0
            }
        }
        return true
    }
    fun collect(node: StyledElement): Boolean {
        for (child in node.children) when (child) {
            is StyledText -> if (!append(child.text, node.style.whiteSpace)) return false
            is StyledElement -> {
                // 只统计基字，夹注和回退括号不占用标题的正文长度。
                if (child.isRubyAnnotation || child.source != StyledElementSource.Document ||
                    child.style.display == CssDisplay.None) continue
                if (child.style.display != CssDisplay.Inline || child.style.float != CssFloat.None ||
                    child.tag in INLINE_MEDIA || !collect(child)) return false
            }
        }
        return true
    }
    return collect(this) && length > 0
}

private fun StyledElement.hasOnlyFloatColumns(): Boolean {
    var found = false
    for (child in children) when (child) {
        is StyledText -> if (child.text.isNotBlank()) return false
        is StyledElement -> {
            val column = child.style
            if (column.display == CssDisplay.None) continue
            if (column.float == CssFloat.None || column.writingMode != CssWritingMode.HorizontalTb ||
                column.width != CssLength(column.fontSize) || !child.hasInlineTextOnly(allowImage = true)) return false
            found = true
        }
    }
    return found
}

/** 文字块的 em 宽度跟随实际字号，包裹块级内容和插图的外框沿用书内尺寸。 */
private fun StyledElement.hasInlineTextOnly(allowImage: Boolean = false): Boolean {
    var text = false
    for (child in children) when (child) {
        is StyledText -> if (child.text.isNotBlank()) text = true
        is StyledElement -> {
            if (child.style.display == CssDisplay.None) continue
            if (child.style.display != CssDisplay.Inline || child.style.float != CssFloat.None) return false
            if (child.tag == "br" || allowImage && child.tag == "img") continue
            if (!child.hasInlineTextOnly(allowImage)) return false
            text = true
        }
    }
    return text
}

private fun StyledElement.containsOnlyImages(): Boolean {
    if (tag != "div" && tag != "p" || style.display != CssDisplay.Block ||
        style.whiteSpace != CssWhiteSpace.Normal) return false
    var found = false
    for (child in children) when (child) {
        is StyledText -> if (child.text.any { it !in CSS_SPACE }) return false
        is StyledElement -> {
            if (child.style.display == CssDisplay.None) continue
            if (child.tag != "img" || child.style.display != CssDisplay.Inline || child.style.float != CssFloat.None) return false
            found = true
        }
    }
    return found
}

private fun StyledElement.isBreakRow(): Boolean {
    if (tag != "p" || style.whiteSpace != CssWhiteSpace.Normal || style.hasDeclaredBleed) return false
    var found = false
    for (child in children) when (child) {
        is StyledText -> if (child.text.any { it !in CSS_SPACE }) return false
        is StyledElement -> {
            if (child.tag != "br" || child.style.display == CssDisplay.None) return false
            found = true
        }
    }
    return found
}

/** 有装饰或尺寸约束时，宽空格的行高参与背景、边框和后续负外边距的定位。 */
private fun CssStyle.needsSpaceLineBox(): Boolean =
    (backgroundColor?.shr(24) ?: 0u) != 0u || backgroundImageUrl != null || backgroundGradient != null ||
        border.horizontal > 0f || border.vertical > 0f || borderImage != null ||
        width != null || height != null || minWidth != null || minHeight != null

/** 只折叠整段的宽空格，保留正文间隔、不换行空格、显式换行和预排版文本。 */
private fun StyledElement.isWideSpaceParagraph(): Boolean {
    if (tag != "p" || style.display != CssDisplay.Block ||
        style.whiteSpace != CssWhiteSpace.Normal && style.whiteSpace != CssWhiteSpace.NoWrap) return false
    var found = false
    for (child in children) {
        if (child !is StyledText) return false
        for (ch in child.text) when (ch) {
            '\u2002', '\u2003', '\u3000' -> found = true
            !in CSS_SPACE -> return false
        }
    }
    return found
}

/** 只覆盖普通文本块，外层容器、居中标题和纯图片段落不参与正文排版。 */
internal fun StyledElement.isProseBlock(allowFrame: Boolean = false, readingFlow: Boolean = false): Boolean {
    if (tag != "p" && tag != "div" && !(readingFlow && tag == "blockquote") || style.whiteSpace != CssWhiteSpace.Normal ||
        style.textAlign == CssTextAlign.Center || !readingFlow && style.textAlign == CssTextAlign.Right ||
        !allowFrame && (style.border.horizontal > 0f || style.padding.left.value > 0f || style.padding.right.value > 0f)
    ) return false
    var text = false
    for (child in children) {
        when (child) {
            is StyledText -> if (child.text.isNotBlank()) text = true
            is StyledElement -> {
                if (child.style.display == CssDisplay.None) continue
                // 换行不截断正文判断，行内盒中的文字也需要继承宿主阅读行高。
                if (child.tag == "br") {
                    if (!readingFlow) return false
                    continue
                }
                if (child.style.display != CssDisplay.Inline &&
                    !(readingFlow && child.style.display == CssDisplay.InlineBlock)) return false
                // 行内浮动文字不占正文流，仍须有实际正文才覆盖阅读行高。
                if (child.style.float != CssFloat.None) {
                    if (!(readingFlow && child.tag == "img") && !child.hasInlineTextOnly()) return false
                    continue
                }
                if (child.children.isNotEmpty()) text = true
            }
        }
    }
    return text
}
