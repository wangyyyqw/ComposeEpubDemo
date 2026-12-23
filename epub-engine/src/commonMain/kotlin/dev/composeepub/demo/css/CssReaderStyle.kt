package dev.composeepub.demo.css

/** 阅读排版预设。默认字体参与继承，行高倍率作用于普通文本块。 */
data class CssReaderStyle(
    val defaultFontFamilies: List<String> = listOf("serif"),
    val lineHeightMultiplier: Float? = DEFAULT_LINE_HEIGHT,
    val justifyUnspecifiedProse: Boolean = true,
    /** 正文目标字号，单位为 CSS px。相对文本块缩放 em/rem 外边距，标题、卡片及生成内容按最终字号重算相对盒尺寸。 */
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
    private val cascade: CssCascade,
    private val parent: CssReaderScope?,
    private val reader: CssReaderStyle,
    private val rootFontSize: Float,
    checkCancellation: () -> Unit,
) {
    private val tag = element.tag
    private val image = tag == "img" || tag == "image" ||
        tag == "object" && element.attributes["data"]?.isNotBlank() == true
    private val css = authored.style
    private var resolvedStyle = css
    // 冻结表格入口直接使用作者链样式，表题与格内后代沿用同一字体排版。
    private val authoredTable: Boolean = parent?.authoredTable == true || css.display in TABLE_DISPLAYS
    private val titleTable: Boolean = parent?.titleTable == true ||
        (css.display == CssDisplay.Table && parent?.css?.position == CssPosition.Relative &&
            reader.fontSize != null && element.isNarrowTitleTable())
    private val heading = tag in HEADINGS
    private val flexCard = parent?.css?.display == CssDisplay.Flex && css.height == null &&
        css.display == CssDisplay.Block && css.hasBorderRadius && css.writingMode == CssWritingMode.HorizontalTb
    private val titleFrame = reader.fontSize != null && css.display == CssDisplay.Block &&
        css.width != null && css.float == CssFloat.None && css.writingMode == CssWritingMode.HorizontalTb &&
        (cascade.winner(CssProperty.Width, CssProperty.InlineSize)?.value as? CssMeasure)?.unit == CssUnit.Em &&
        element.hasNarrowTitleColumns()
    private val splitFragment: Boolean = parent?.let { it.splitFragment || it.css.display == CssDisplay.Inline } == true
    private val lineHeightDeclaration = cascade.winner(CssProperty.LineHeight)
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
        (cascade.winner(CssProperty.Width)?.value as? CssMeasure)?.takeIf { it.unit == CssUnit.Em }
    private val narrowFloat = flow != null &&
        (!flow.hasImage || flow.text.toString().cssFontValueTrim().isNotEmpty()) &&
        floatingWidth != null && floatingWidth.value >= 1f && floatingWidth.value < 2f
    private val structured = parent?.titleFrame == true || flow?.let {
        !it.hasImage && it.text.toString().cssFontValueTrim().length <= 40 &&
            (narrowFloat || parent != null && parent.css.float != CssFloat.None && lineHeightDeclaration != null ||
                css.textAlign == CssTextAlign.Center ||
                listOf(css.border.top, css.border.right, css.border.bottom, css.border.left)
                    .any { side -> side.style != CssBorderStyle.None && side.width > 0f } ||
                css.padding.left.value + css.padding.right.value > 0f)
    } == true
    private val sizeDeclaration = cascade.winner(CssProperty.FontSize)
    private val fontMeasure = sizeDeclaration?.value as? CssMeasure
    private val hasRelativeAncestor: Boolean = parent?.let {
        it.hasRelativeAncestor || it.tag != "html" && it.fontMeasure != null && it.fontMeasure.unit != CssUnit.Px
    } == true
    private val proseBase = (tag == "html" || tag == "body" || tag == "p" && !preserveLayout && !compact && !structured) &&
        !cascade.hasScopedAuthorWinner(CssProperty.FontSize)
    private val hasLocalRelativeSize: Boolean = when {
        fontMeasure == null -> parent?.hasLocalRelativeSize == true && sizeDeclaration.inherits(CssProperty.FontSize)
        fontMeasure.unit == CssUnit.Px -> false
        else -> !proseBase || tag == "p" && parent?.hasLocalRelativeSize == true
    }
    private val readingFontSize: Float = if (authoredTable && !titleTable) css.fontSize else reader.fontSize?.let { target ->
        when {
            // 绝对块字号不产生相对比例豁免；结构和组件则保留作者的绝对字号。
            flow != null && fontMeasure?.unit == CssUnit.Px ->
                if (heading || structured || preserveLayout || compact) css.fontSize else target
            proseBase && fontMeasure != null && !hasLocalRelativeSize -> target
            else -> resolveReadingFontSize(sizeDeclaration, css.fontSize, parent?.readingFontSize ?: target, target)
        }
    } ?: css.fontSize
    private val relativeSizePx: Double? = when {
        fontMeasure?.unit == CssUnit.Em -> {
            val reference = parent?.relativeSizePx
                ?: (parent?.readingFontSize ?: reader.fontSize ?: rootFontSize).toString().toDouble()
            (fontMeasure.amount * reference).takeIf { it.toFloat() == readingFontSize }
        }
        sizeDeclaration.inherits(CssProperty.FontSize) -> parent?.relativeSizePx?.takeIf { it.toFloat() == readingFontSize }
        else -> null
    }
    private val readingIndent: CssLength = when {
        reader.fontSize == null || authoredTable -> css.textIndentLength
        // 分行居中的章号和章名共用中轴，标题自身指定的缩进仍优先。
        heading && css.textAlign == CssTextAlign.Center && css.writingMode == CssWritingMode.HorizontalTb &&
            cascade.winner(CssProperty.TextIndent) == null && flow?.text?.contains('\n') == true -> CssLength(0f)
        else -> resolveReadingIndent(css, cascade.winner(CssProperty.TextIndent), parent?.readingIndent,
            readingFontSize, reader.fontSize)
    }

    fun textStyle(children: List<StyledNode>): CssReaderTextStyle {
        if (titleTable) return titleTableStyle()
        if (authoredTable) return resolved(css)
        val used = if (reader.fontSize == null) css else css.withReadingFont(readingFontSize, readingIndent)
            .withFloatingTextSize().withTitleColumnSize().withCardSpacing()
        if (titleFrame) return resolved(
            used.withReadingMargins(cascade).withReadingRelativeGeometry(cascade),
        )
        // 真实图片走作者盒样式；阅读字号只重算普通文字后缀的行内边距。
        if (css.display in INLINE_DISPLAYS) return resolved(
            if (image && css.writingMode == CssWritingMode.HorizontalTb) used
            else used.withInlineMargins().withReadingRelativeGeometry(cascade),
        )
        val flow = flow ?: return resolved(used)
        if (children.isEmpty() || (reader.fontSize == null && (preserveLayout || compact))) return resolved(css)
        if (flow.text.toString().cssFontValueTrim().isEmpty()) {
            val frame = if (flow.hasBlock) css.withReadingEmFrame(readingFontSize) else css
            return resolved(if (flexCard && flow.hasBlock) used else frame)
        }
        if (preserveLayout || compact) return resolved(used.withReadingMargins(cascade))
        val relativeSize = hasLocalRelativeSize || hasRelativeAncestor && fontMeasure?.unit != CssUnit.Px
        val blockStyle = if (heading || structured || relativeSize) used.withReadingMargins(cascade) else used
        val applyHeight = if (heading) !componentLineHeight else !structured
        val relativeStyle = if (heading || structured || relativeSize) {
            blockStyle.withReadingRelativeGeometry(cascade)
        } else blockStyle
        val result = resolved(relativeStyle.withParagraphSpacing(flow, structured), reader.overrideHeight.takeIf { applyHeight },
            preserveLineHeight = !heading && !structured && !relativeSize)
        // 单字宽浮动列没有作者行高时沿用列宽形成字格，不能让正文行高倍数拉长竖排标签。
        if (!narrowFloat || hasAuthorHeight) return result
        return result.copy(
            localLineHeight = CssLocalLineHeight(CssLineHeight(checkNotNull(floatingWidth).value, true)),
            overrideHeight = null,
        )
    }

    // 只有块级内容的定高外框没有自身文字，随正文放大的子列仍要按同一字号换算 em 高度与内边距。
    private fun CssStyle.withReadingEmFrame(size: Float): CssStyle {
        val measure = cascade.winner(CssProperty.Height)?.value as? CssMeasure ?: return this
        if (measure.unit != CssUnit.Em || size == css.fontSize) return this
        val expand = size > css.fontSize && width?.unit == CssLengthUnit.Percent
        val padding = readingPadding(cascade, size)
        val height = measure.length(size, rootFontSize)
        return copy(
            height = if (expand) CssLength(height.value +
                padding.top.resolve(0f) + padding.bottom.resolve(0f) + border.vertical) else height,
            padding = padding,
            width = if (expand) CssLength(100f, CssLengthUnit.Percent) else width,
            boxSizing = if (expand) CssBoxSizing.BorderBox else boxSizing,
        )
    }

    // 窄列文字放大后仍需容纳一个完整字形，否则最小内容宽度检查会让浮动退回普通块流。
    private fun CssStyle.withFloatingTextSize(): CssStyle {
        if (floatingWidth == null || fontSize == css.fontSize) return this
        val label = structured && backgroundColor != null && height != null
        if (!heading && !narrowFloat && !label) return this
        val heightMeasure = if (label) cascade.winner(CssProperty.Height)?.value as? CssMeasure else null
        return copy(width = floatingWidth.length(fontSize, rootFontSize),
            height = if (heightMeasure?.unit == CssUnit.Em) heightMeasure.length(fontSize, rootFontSize) else height)
    }

    // 单字列和包围它们的外框各自按最终字号换算 em，避免列宽与外边距使用不同字号。
    private fun CssStyle.withTitleColumnSize(): CssStyle {
        if (!heading && !titleFrame && parent?.titleFrame != true && parent?.heading != true) return this
        if (fontSize == css.fontSize || display != CssDisplay.Block || writingMode != CssWritingMode.HorizontalTb ||
            float != CssFloat.None) return this
        val column = cascade.winner(CssProperty.Width, CssProperty.InlineSize)?.value as? CssMeasure ?: return this
        if (column.unit != CssUnit.Em || !titleFrame && (column.value < 1f || column.value >= 2f)) return this
        return copy(width = column.length(fontSize, rootFontSize), padding = readingPadding(cascade))
    }

    // 自适应弹性容器、卡片及行内标签按实际字号留白，固定尺寸组件沿用作者盒。
    private fun CssStyle.withCardSpacing(): CssStyle {
        if (fontSize == css.fontSize || height != null || image || writingMode != CssWritingMode.HorizontalTb) return this
        val container = parent?.css?.display == CssDisplay.Flex && display == CssDisplay.Flex
        val label = display == CssDisplay.InlineBlock && width == null && hasBorderRadius
        if (heading && parent?.flexCard == true) return copy(padding = readingPadding(cascade))
        if (!flexCard && !container && !label) return this
        val limit = cascade.winner(CssProperty.MaxWidth, CssProperty.MaxInlineSize)?.value as? CssMeasure
        val maximum = if (limit?.unit == CssUnit.Em) limit.length(fontSize, rootFontSize) else maxWidth
        return copy(padding = readingPadding(cascade), maxWidth = maximum, backgroundPosition = readingCorners(cascade))
    }

    private fun CssStyle.readingCorners(rules: CssCascade): CssBackgroundPosition {
        val clip = borderRadiusClip ?: return backgroundPosition
        val corners = radiusProperties.map { rules.winner(it)?.value as? CssCornerRadius }
        fun resolve(original: CssLength, measure: CssMeasure?) =
            if (measure != null && measure.isRelativeLength()) measure.length(fontSize, rootFontSize) else original
        val updated = clip.copy(
            insetRadiiX = clip.insetRadiiX.mapIndexed { i, value -> resolve(value, corners[i]?.x) },
            insetRadiiY = clip.insetRadiiY.mapIndexed { i, value -> resolve(value, corners[i]?.y) },
        )
        return CssBackgroundPosition(backgroundPosition.x, backgroundPosition.y,
            backgroundPosition.area.copy(borderRadiusClip = updated))
    }

    private fun CssStyle.readingPadding(rules: CssCascade, font: Float = fontSize): CssInsets {
        val axes = CssAxes(direction, writingMode)
        fun side(index: Int, original: CssLength): CssLength {
            val measure = rules.paddingMeasure(axes, index)
            return if (measure != null && measure.isRelativeLength()) measure.length(font, rootFontSize) else original
        }
        return CssInsets(
            side(0, padding.top), side(1, padding.right), side(2, padding.bottom), side(3, padding.left),
        )
    }

    /** 作者相对字号生效后，同步重算同一盒及生成内容的 em 边框、内外留白和装饰尺寸。 */
    private fun CssStyle.withReadingRelativeGeometry(
        rules: CssCascade,
        originalFontSize: Float = css.fontSize,
        inheritedStyle: CssStyle = parent?.resolvedStyle ?: css,
    ): CssStyle {
        val spacing = readingSpacing(rules, inheritedStyle.letterSpacing)
        if (fontSize == originalFontSize) return if (spacing == letterSpacing) this else copy(letterSpacing = spacing)
        val box = CssBoxComputer(rules, inheritedStyle, fontSize, rootFontSize).apply(this)
        return box.copy(
            padding = readingPadding(rules),
            width = readingDimension(rules, CssProperty.Width, CssProperty.InlineSize, box.width),
            height = readingDimension(rules, CssProperty.Height, CssProperty.BlockSize, box.height),
            letterSpacing = spacing,
            backgroundPosition = readingCorners(rules),
        )
    }

    private fun CssStyle.withGeneratedReadingMargins(rules: CssCascade): CssStyle {
        val axes = CssAxes(direction, writingMode)
        val values = listOf(margin.top, margin.right, margin.bottom, margin.left)
        val margins = READER_PHYSICAL_MARGINS.mapIndexed { index, property ->
            val original = values[index]
            val logical = READER_LOGICAL_MARGINS[axes.logicalAtPhysical(index)]
            val measure = rules.winner(property, logical)?.value as? CssMeasure
            if (measure != null && measure.isRelativeLength()) measure.length(fontSize, rootFontSize) else original
        }
        return copy(margin = CssInsets(margins[0], margins[1], margins[2], margins[3]))
    }

    private fun CssStyle.readingDimension(
        rules: CssCascade, property: CssProperty, logical: CssProperty, original: CssLength?,
    ): CssLength? {
        val measure = rules.winner(property, logical)?.value as? CssMeasure ?: return original
        return if (measure.isRelativeLength()) measure.length(fontSize, rootFontSize) else original
    }

    private fun CssStyle.readingSpacing(
        rules: CssCascade, inheritedSpacing: Float = parent?.resolvedStyle?.letterSpacing ?: letterSpacing,
    ): Float {
        val declaration = rules.winner(CssProperty.LetterSpacing)
        val measure = declaration?.value as? CssMeasure
        return when {
            measure != null -> measure.length(fontSize, rootFontSize).resolveOrNull(fontSize) ?: letterSpacing
            declaration?.value == CssKeyword.Initial -> 0f
            declaration == null || declaration.inherits(CssProperty.LetterSpacing) -> inheritedSpacing
            else -> letterSpacing
        }
    }

    private fun titleTableStyle(): CssReaderTextStyle {
        val measure = cascade.winner(CssProperty.Width)?.value as? CssMeasure
        val width = if (measure?.unit == CssUnit.Em) measure.length(readingFontSize, rootFontSize) else css.width
        val text = resolved(css.copy(fontSize = readingFontSize, width = width))
        // 窄列每字占一行。作者未指定行高时，沿用 em 列宽形成方格，避免正文行距拉开卷名。
        return if (css.display == CssDisplay.TableCell && !hasAuthorHeight && measure?.unit == CssUnit.Em) {
            text.copy(localLineHeight = CssLocalLineHeight(CssLineHeight(measure.value, proportional = true)))
        } else text
    }

    private fun CssStyle.withParagraphSpacing(flow: InlineFlow, structured: Boolean): CssStyle {
        val spacing = reader.paragraphSpacing ?: return this
        if (heading || structured || splitFragment || flow.hasBlock || tag in SPACING_EXCLUDED_TAGS) return this
        val axes = CssAxes(css.direction, css.writingMode)
        fun side(index: Int, authored: CssLength): CssLength {
            val logical = READER_LOGICAL_MARGINS[axes.logicalAtPhysical(index)]
            return if (cascade.hasLocalAuthorWinner(READER_PHYSICAL_MARGINS[index], logical)) authored else CssLength(spacing)
        }
        // 只覆盖上下两侧，交给正式分页器按原有规则折叠相邻外边距。
        return copy(margin = margin.copy(top = side(0, margin.top), bottom = side(2, margin.bottom)))
    }

    private fun CssStyle.withReadingMargins(rules: CssCascade): CssStyle {
        if (fontSize <= 0f || css.fontSize <= 0f) return this
        val factor = fontSize / css.fontSize
        val axes = CssAxes(css.direction, css.writingMode)
        var top: Double? = null
        var bottom: Double? = null
        val margins = listOf(margin.top, margin.right, margin.bottom, margin.left).mapIndexed { index, length ->
            val logical = READER_LOGICAL_MARGINS[axes.logicalAtPhysical(index)]
            val measure = rules.winner(READER_PHYSICAL_MARGINS[index], logical)?.value as? CssMeasure
            if (measure?.unit == CssUnit.Em && measure.value != 0f) {
                if (index == 0) top = projectedMargin(measure, fontSize)
                if (index == 2) bottom = projectedMargin(measure, fontSize)
            }
            if (fontSize == css.fontSize) return@mapIndexed length
            // 仅缩放当前元素的有效相对声明；继承值及其他盒尺寸保持作者阶段的解算结果。
            when (measure?.unit) {
                CssUnit.Em, CssUnit.Rem, CssUnit.Ex -> length.copy(value = length.value * factor)
                CssUnit.Calc -> measure.length(fontSize, reader.fontSize ?: fontSize)
                else -> length
            }
        }
        return copy(margin = CssInsets(margins[0], margins[1], margins[2], margins[3]),
            scaledVerticalMargins = if (top == null && bottom == null) null else top to bottom)
    }

    /** 冻结块先缩放作者边距，再把差量并回已投影的边距，保留运算顺序。 */
    private fun projectedMargin(measure: CssMeasure, size: Float): Double {
        val authoredSize = css.fontSize.toString().toDouble()
        val original = measure.value.toString().toDouble() * authoredSize
        val factor = (relativeSizePx ?: size.toString().toDouble()) / authoredSize
        return original + original * factor - original
    }

    /** 冻结行内后缀在最终父字号上级联；rem 先用作者根，只有根字号声明再缩放相对边距。 */
    private fun CssStyle.withInlineMargins(): CssStyle {
        val parent = parent ?: return this
        if (reader.fontSize == null) return this
        val size = when (fontMeasure?.unit) {
            null -> if (sizeDeclaration.inherits(CssProperty.FontSize)) parent.readingFontSize else rootFontSize
            CssUnit.Px -> css.fontSize
            CssUnit.Number -> fontMeasure.value * rootFontSize
            else -> fontMeasure.length(parent.readingFontSize, rootFontSize).resolve(parent.readingFontSize)
        }
        val scale = if (fontMeasure?.unit in setOf(CssUnit.Rem, CssUnit.Number) && size > 0f) fontSize / size else 1f
        val axes = CssAxes(direction, writingMode)
        val parentAxes = CssAxes(parent.resolvedStyle.direction, parent.resolvedStyle.writingMode)
        val inherited = parent.resolvedStyle.margin.let { listOf(it.top, it.right, it.bottom, it.left) }
        val values = listOf(margin.top, margin.right, margin.bottom, margin.left)
        val margins = READER_PHYSICAL_MARGINS.mapIndexed { index, property ->
            val logical = READER_LOGICAL_MARGINS[axes.logicalAtPhysical(index)]
            val declaration = cascade.winner(property, logical)
            val measure = declaration?.value as? CssMeasure
            when {
                declaration.inherits(property) -> {
                    val side = READER_PHYSICAL_MARGINS.indexOf(declaration?.property).takeIf { it >= 0 }
                        ?: parentAxes.physicalAtLogical(READER_LOGICAL_MARGINS.indexOf(declaration?.property))
                    inherited[side]
                }
                measure == null -> values[index]
                else -> measure.length(size, rootFontSize).let { length ->
                    if (measure.unit == CssUnit.Em || measure.unit == CssUnit.Rem) length.copy(value = length.value * scale) else length
                }
            }
        }
        return copy(margin = CssInsets(margins[0], margins[1], margins[2], margins[3]))
    }

    private fun resolved(style: CssStyle, overrideHeight: CssLineHeight? = null, preserveLineHeight: Boolean = false): CssReaderTextStyle {
        val finalStyle = style.copy(allowProseJustify = reader.justifyUnspecifiedProse,
            relativeFontSizePx = relativeSizePx?.takeIf { it.toFloat() == style.fontSize },
            authoredProseCompact = compact, authoredProseStructured = structured,
            readerTypographyApplied = !heading && !compact && !structured)
        resolvedStyle = finalStyle
        // 普通正文只覆盖字号；作者长度及百分比行高沿用作者阶段的绝对值。
        val size = if (preserveLineHeight) css.fontSize else style.fontSize
        return CssReaderTextStyle(finalStyle,
            authored.localReaderLineHeight(lineHeightDeclaration, size,
                reader.fontSize.takeUnless { authoredTable || preserveLineHeight }), overrideHeight)
    }

    fun generatedStyle(computed: ComputedCss, cascade: CssCascade): CssReaderTextStyle {
        val css = computed.style
        if (authoredTable) return CssReaderTextStyle(css.copy(allowProseJustify = reader.justifyUnspecifiedProse),
            computed.localReaderLineHeight(cascade.winner(CssProperty.LineHeight), css.fontSize, null))
        val style = reader.fontSize?.let { target ->
            val originalFontSize = css.fontSize
            val size = resolveReadingFontSize(cascade.winner(CssProperty.FontSize), css.fontSize, readingFontSize, target)
            val indent = resolveReadingIndent(css, cascade.winner(CssProperty.TextIndent), readingIndent, size, target)
            css.withReadingFont(size, indent).withGeneratedReadingMargins(cascade)
                .withReadingRelativeGeometry(cascade, originalFontSize, resolvedStyle)
        } ?: css
        return CssReaderTextStyle(style.copy(allowProseJustify = reader.justifyUnspecifiedProse),
            computed.localReaderLineHeight(cascade.winner(CssProperty.LineHeight), style.fontSize, reader.fontSize))
    }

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

private fun resolveReadingIndent(
    style: CssStyle,
    declaration: CssDeclaration?,
    inherited: CssLength?,
    size: Float,
    root: Float,
): CssLength {
    val measure = declaration?.value as? CssMeasure
    if (measure?.unit in setOf(CssUnit.Em, CssUnit.Ex, CssUnit.Calc)) return checkNotNull(measure).length(size, root)
    if (declaration.inherits(CssProperty.TextIndent) && inherited != null) return inherited
    return style.textIndentLength
}

private fun resolveReadingFontSize(declaration: CssDeclaration?, authoredSize: Float, parent: Float, root: Float): Float {
    val measure = declaration?.value as? CssMeasure
    return when (measure?.unit) {
        null -> if (declaration.inherits(CssProperty.FontSize)) parent else root
        CssUnit.Px -> authoredSize
        CssUnit.Number -> measure.value * root
        else -> measure.length(parent, root).resolve(parent)
    }
}

private fun ComputedCss.localReaderLineHeight(declaration: CssDeclaration?, size: Float, root: Float?): CssLocalLineHeight? {
    if (declaration.inherits(CssProperty.LineHeight)) return null
    val measure = declaration?.value as? CssMeasure
    val height = when (measure?.unit) {
        CssUnit.Em -> CssLineHeight(measure.value * size, proportional = false)
        CssUnit.Ex -> CssLineHeight(measure.value * size * .5f, proportional = false)
        CssUnit.Calc -> if (root == null) lineHeight else measure.length(size, root).resolveOrNull(size)
            ?.let { CssLineHeight(it, proportional = false) }
        CssUnit.Percent -> CssLineHeight(measure.value / 100f * size, proportional = false)
        else -> lineHeight
    }
    return CssLocalLineHeight(height)
}

private fun CssStyle.withReadingFont(size: Float, indent: CssLength): CssStyle = copy(
    fontSize = size,
    textIndent = indent.takeIf { it.unit == CssLengthUnit.Px }?.value ?: 0f,
    textIndentLength = indent,
)

private fun CssMeasure.isRelativeLength(): Boolean =
    unit == CssUnit.Em || unit == CssUnit.Rem || unit == CssUnit.Ex || unit == CssUnit.Calc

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
private val TABLE_DISPLAYS = COMPONENT_DISPLAYS - CssDisplay.Flex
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
