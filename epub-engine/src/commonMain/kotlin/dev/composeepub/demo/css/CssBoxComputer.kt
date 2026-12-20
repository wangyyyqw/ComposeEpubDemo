package dev.composeepub.demo.css

import dev.composeepub.demo.css.CssProperty.*

internal class CssBoxComputer(
    private val cascade: CssCascade,
    private val parent: CssStyle,
    private val fontSize: Float,
    private val rootFont: Float,
) {
    private val parentAxes = CssAxes(parent.direction, parent.writingMode)

    fun apply(style: CssStyle): CssStyle {
        val axes = CssAxes(style.direction, style.writingMode)
        val sides = (0..3).map { side -> borderSide(side, axes, style.color) }
        return style.copy(
            border = CssBorders(sides[0], sides[1], sides[2], sides[3]),
            columnRule = columnRule(style.color),
            boxSizing = value(BoxSizing, parent.boxSizing, CssBoxSizing.ContentBox),
            minWidth = dimension(MinWidth, if (axes.vertical) MinBlockSize else MinInlineSize),
            maxWidth = dimension(MaxWidth, if (axes.vertical) MaxBlockSize else MaxInlineSize),
            minHeight = dimension(MinHeight, if (axes.vertical) MinInlineSize else MinBlockSize),
            maxHeight = dimension(MaxHeight, if (axes.vertical) MaxInlineSize else MaxBlockSize),
            breakInsideAvoid = value(BreakInside, parent.breakInsideAvoid, false),
        )
    }

    private fun columnRule(textColor: UInt?): CssBorderSide {
        val width = cascade.winner(ColumnRuleWidth)
        val lineStyle = cascade.winner(ColumnRuleStyle)
        val color = cascade.winner(ColumnRuleColor)
        val colorValue = color?.value
        return CssBorderSide(
            width = when {
                width.inherits(ColumnRuleWidth) -> parent.columnRule.width
                else -> (width?.value as? CssMeasure)?.length(fontSize, rootFont)?.resolveOrNull(0f) ?: 3f
            },
            style = when {
                lineStyle.inherits(ColumnRuleStyle) -> parent.columnRule.style
                else -> lineStyle?.value as? CssBorderStyle ?: CssBorderStyle.None
            },
            color = when {
                color.inherits(ColumnRuleColor) -> parent.columnRule.color
                colorValue is UInt -> colorValue
                else -> textColor ?: 0xFF000000u
            },
        )
    }

    private fun borderSide(index: Int, axes: CssAxes, textColor: UInt?): CssBorderSide {
        val logical = axes.logicalAtPhysical(index)
        val width = borderValue(BORDER_WIDTHS, LOGICAL_BORDER_WIDTHS, index, logical)
        val lineStyle = borderValue(BORDER_STYLES, LOGICAL_BORDER_STYLES, index, logical)
        val color = borderValue(BORDER_COLORS, LOGICAL_BORDER_COLORS, index, logical)
        return CssBorderSide(
            width = (width as? CssMeasure)?.length(fontSize, rootFont)?.resolveOrNull(0f) ?: width as? Float ?: 3f,
            style = lineStyle as? CssBorderStyle ?: CssBorderStyle.None,
            color = when (color) {
                is UInt -> color
                else -> textColor ?: 0xFF000000u
            },
        )
    }

    private fun borderValue(
        physical: List<CssProperty>,
        logical: List<CssProperty>,
        index: Int,
        logicalIndex: Int,
    ): Any? {
        val property = physical[index]
        val declaration = cascade.winner(property, logical[logicalIndex])
        if (!declaration.inherits(property)) return declaration?.value
        val inheritedIndex = physical.indexOf(declaration?.property).takeIf { it >= 0 }
            ?: parentAxes.physicalAtLogical(logical.indexOf(declaration?.property))
        val side = parent.border.at(inheritedIndex)
        return when (physical) {
            BORDER_WIDTHS -> side.width
            BORDER_STYLES -> side.style
            else -> side.color ?: parent.color ?: 0xFF000000u
        }
    }

    private inline fun <reified T> value(property: CssProperty, inherited: T, initial: T): T {
        val declaration = cascade.winner(property)
        return declaration?.value as? T ?: if (declaration.inherits(property)) inherited else initial
    }

    private fun dimension(physical: CssProperty, logical: CssProperty): CssLength? {
        val declaration = cascade.winner(physical, logical)
        if (declaration?.value === fitContentWidth) return fitContentWidth
        if (declaration.inherits(physical)) return parentDimension(declaration?.property ?: physical)
        return (declaration?.value as? CssMeasure)?.length(fontSize, rootFont)
    }

    private fun parentDimension(property: CssProperty): CssLength? = when (property) {
        MinWidth -> parent.minWidth
        MaxWidth -> parent.maxWidth
        MinHeight -> parent.minHeight
        MaxHeight -> parent.maxHeight
        MinInlineSize -> if (parentAxes.vertical) parent.minHeight else parent.minWidth
        MaxInlineSize -> if (parentAxes.vertical) parent.maxHeight else parent.maxWidth
        MinBlockSize -> if (parentAxes.vertical) parent.minWidth else parent.minHeight
        else -> if (parentAxes.vertical) parent.maxWidth else parent.maxHeight
    }
}

private fun CssBorders.at(index: Int): CssBorderSide = when (index) {
    0 -> top
    1 -> right
    2 -> bottom
    else -> left
}
