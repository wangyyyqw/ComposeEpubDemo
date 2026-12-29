package dev.composeepub.demo.css

/** 阅读排版预设。默认字体参与继承，行高倍率仅提供继承初值。 */
data class CssReaderStyle(
    val defaultFontFamilies: List<String> = listOf("serif"),
    val lineHeightMultiplier: Float? = DEFAULT_LINE_HEIGHT,
    val justifyUnspecifiedProse: Boolean = true,
    /** 阅读基础字号只决定初始值，作者声明的 CSS 像素不随之缩放。 */
    val fontSize: Float? = null,
    /** 段落缺省上下段距，单位为 CSS px。每一侧的作者声明都优先。 */
    val paragraphSpacing: Float? = null,
)

internal data class CssReaderTextStyle(
    val style: CssStyle,
    val localLineHeight: CssLocalLineHeight?,
    val naturalFlexLineHeight: Boolean = false,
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
    private val spacing = reader.paragraphSpacing?.takeIf { element.tag == "p" && css.display == CssDisplay.Block }
    private val marginFont = authored.authorFont?.takeIf { element.isEmptyTextBlock() }
    private val localLineHeight = authored.localReaderLineHeight(cascade.unscaledWinner(CssProperty.LineHeight))
    private val hasLineHeight: Boolean = parent?.hasLineHeight == true || localLineHeight != null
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

    fun textStyle(): CssReaderTextStyle {
        val margin = readerMargins()
        val resolved = css.copy(margin = margin, allowProseJustify = reader.justifyUnspecifiedProse,
            relativeFontSizePx = relativeSizePx,
            scaledVerticalMargins = if (margin == css.margin) verticalMargins() else null,
            authoredProseStructured = false)
        // 弹性项按字体度量排版，仅排除阅读倍率，保留祖先及本项声明的行高。
        val natural = parent?.css?.display == CssDisplay.Flex && !hasLineHeight && reader.lineHeightMultiplier != null
        return CssReaderTextStyle(resolved, localLineHeight, natural)
    }

    private fun readerMargins(): CssInsets {
        val margin = css.margin
        if (spacing == null && marginFont == null) return margin
        val axes = CssAxes(css.direction, css.writingMode)
        fun side(index: Int, current: CssLength): CssLength {
            val physical = READER_PHYSICAL_MARGINS[index]
            val logical = READER_LOGICAL_MARGINS[axes.logicalAtPhysical(index)]
            if (spacing != null && (index == 0 || index == 2) && !cascade.hasAuthorWinner(physical, logical)) {
                return CssLength(spacing)
            }
            // 空文本块只占用原书的盒间距。百分比仍留给包含块，auto 和继承值沿用级联结果。
            val font = marginFont ?: return current
            val measure = cascade.unscaledWinner(physical, logical)?.value as? CssMeasure ?: return current
            return measure.length(font.size, font.root)
        }
        return CssInsets(side(0, margin.top), side(1, margin.right), side(2, margin.bottom), side(3, margin.left))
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

    fun generatedStyle(computed: ComputedCss, cascade: CssCascade) = CssReaderTextStyle(
        computed.style.copy(allowProseJustify = reader.justifyUnspecifiedProse, authoredProseStructured = true),
        computed.localReaderLineHeight(cascade.unscaledWinner(CssProperty.LineHeight)),
    )

}

private fun ComputedCss.localReaderLineHeight(declaration: CssDeclaration?): CssLocalLineHeight? =
    if (declaration.inherits(CssProperty.LineHeight)) null else CssLocalLineHeight(lineHeight)

private val READER_PHYSICAL_MARGINS = listOf(
    CssProperty.MarginTop, CssProperty.MarginRight, CssProperty.MarginBottom, CssProperty.MarginLeft,
)
private val READER_LOGICAL_MARGINS = listOf(
    CssProperty.MarginBlockStart, CssProperty.MarginBlockEnd, CssProperty.MarginInlineStart, CssProperty.MarginInlineEnd,
)
