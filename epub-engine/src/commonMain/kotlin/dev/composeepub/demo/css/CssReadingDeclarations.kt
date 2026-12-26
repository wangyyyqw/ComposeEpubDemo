package dev.composeepub.demo.css

import dev.composeepub.demo.css.CssProperty.*

/** 阅读绝对长度换算从每次级联的原值开始，首行和首字可重复求值。 */
internal class CssReadingDeclarations private constructor(
    private val scale: Float,
    private val disableFixedFrame: Boolean,
) {
    /** 固定像素宽高的非替换块只随阅读字号换算高度，宽度仍约束版式。 */
    fun scalesFixedBox(tag: String?, cascade: CssCascade, logicalHeight: CssProperty?): Boolean {
        if (disableFixedFrame || tag in REPLACED_BOX_TAGS || cascade.unscaledWinner(Display)?.value != CssDisplay.Block) {
            return false
        }
        val width = cascade.positivePx(Width) ?: return false
        val height = cascade.positivePx(Height) ?: return false
        val logicalWidth = when (logicalHeight) {
            BlockSize -> InlineSize
            InlineSize -> BlockSize
            else -> null
        }
        val usedWidth = if (logicalWidth == null) width else cascade.positivePx(Width, logicalWidth)
        return usedWidth != height || !cascade.hasCircularRadii()
    }

    private fun CssCascade.positivePx(property: CssProperty, logical: CssProperty? = null): Double? {
        val measure = unscaledWinner(property, logical)?.value as? CssMeasure ?: return null
        return measure.amount.takeIf { measure.unit == CssUnit.Px && it > 0.0 }
    }

    private fun CssCascade.hasCircularRadii(): Boolean {
        val first = unscaledWinner(radiusProperties.first())?.value as? CssCornerRadius ?: return false
        val radius = first.x
        if (radius.unit != CssUnit.Percent || radius.amount < 50.0) return false
        // 重叠圆角按同一比例缩减，只有八个等值百分比才会归一为等半径。
        return radiusProperties.all { property ->
            val corner = unscaledWinner(property)?.value as? CssCornerRadius ?: return@all false
            corner.x == radius && corner.y == radius
        }
    }

    fun apply(declaration: CssDeclaration, scaleFixedBox: Boolean): CssDeclaration {
        val value = declaration.value
        val scaled = when (declaration.property) {
            FontSize, LineHeight, TextIndent, LetterSpacing, WordSpacing, VerticalAlign, RowGap, ColumnGap,
            MarginTop, MarginRight, MarginBottom, MarginLeft, MarginBlockStart, MarginBlockEnd, MarginInlineStart, MarginInlineEnd,
            PaddingTop, PaddingRight, PaddingBottom, PaddingLeft, PaddingBlockStart, PaddingBlockEnd, PaddingInlineStart, PaddingInlineEnd ->
                (value as? CssMeasure)?.scaled(scale) ?: return declaration
            Height -> if (scaleFixedBox) (value as? CssMeasure)?.scaled(scale) ?: return declaration else return declaration
            BorderSpacing -> {
                val spacing = value as? CssBorderSpacingSpec ?: return declaration
                CssBorderSpacingSpec(spacing.horizontal.scaled(scale), spacing.vertical.scaled(scale))
            }
            else -> return declaration
        }
        return if (scaled === value) declaration else declaration.copy(value = scaled)
    }

    companion object {
        fun from(reader: CssReaderStyle?, disableFixedFrame: Boolean): CssReadingDeclarations? {
            val scale = (reader?.fontSize ?: 16f) / 16f
            return if (scale == 1f) null else CssReadingDeclarations(scale, disableFixedFrame)
        }
    }
}

private val REPLACED_BOX_TAGS = setOf("img", "svg", "image", "object", "video", "canvas", "iframe")

private fun CssMeasure.scaled(scale: Float): CssMeasure = when (unit) {
    CssUnit.Px -> if (amount == 0.0) this else copy(amount = amount * scale)
    CssUnit.Calc -> copy(calculation = checkNotNull(calculation).scaled(scale))
    else -> this
}

// 混合表达式只换算绝对长度，百分比、相对单位和无单位乘数保留原义。
private fun CssCalcExpression.scaled(scale: Float): CssCalcExpression = when (this) {
    is CssCalcExpression.Number -> when (unit) {
        "", "%", "em", "rem", "ex" -> this
        else -> copy(amount = amount * scale)
    }
    is CssCalcExpression.Operation -> copy(left = left.scaled(scale), right = right.scaled(scale))
    else -> this
}
