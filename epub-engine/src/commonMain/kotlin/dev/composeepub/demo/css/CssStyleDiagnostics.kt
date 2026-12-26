package dev.composeepub.demo.css

import dev.composeepub.demo.css.CssProperty.*

internal data class CssWinningDeclaration(
    val original: CssDeclaration,
    val resolved: CssDeclaration,
    val origin: CssOrigin,
    val specificity: CssSpecificity,
    val order: Int,
)

internal enum class CssStyleDecision {
    Initial, Declared, Inherited, ReadingBase, ReadingScale, FixedFrameHeight, ReaderParagraphSpacing,
    ReaderLineHeight, ReaderCompatibility,
}

internal data class CssStyleTrace(
    val property: CssProperty,
    val winner: CssWinningDeclaration?,
    val effective: Any?,
    val decision: CssStyleDecision,
    val inheritedFrom: List<Int>? = null,
)

/** 只检查当前章节的一个 DOM 节点和一组物理属性。source 为 null 时检查首行。 */
internal class CssStyleDiagnostics(
    val path: List<Int>,
    val properties: Set<CssProperty>,
    val source: StyledElementSource? = StyledElementSource.Document,
    val disableFixedFrame: Boolean = false,
    val report: (CssStyleTrace) -> Unit,
) {
    fun matches(path: List<Int>, source: StyledElementSource?): Boolean = this.path == path && this.source == source

    fun collect(cascade: CssCascade, computed: CssStyle, effective: CssStyle, reader: CssReaderStyle?, text: CssReaderTextStyle?) {
        for (property in properties) {
            val logical = effective.logicalAlias(property)
            val winner = cascade.traceWinner(property, logical)
            val declaration = cascade.winner(property, logical)
            val value = effective.read(property)
            val decision = decision(property, winner, declaration, computed, text, reader, value)
            val parent = if (decision == CssStyleDecision.Inherited) {
                if (source == StyledElementSource.Document) path.dropLast(1) else path
            } else null
            report(CssStyleTrace(property, winner, value, decision, parent))
        }
    }

    private fun decision(
        property: CssProperty, winner: CssWinningDeclaration?, declaration: CssDeclaration?,
        computed: CssStyle, text: CssReaderTextStyle?, reader: CssReaderStyle?, effective: Any?,
    ): CssStyleDecision = when {
        property == LineHeight && text?.overrideHeight != null -> CssStyleDecision.ReaderLineHeight
        property in listOf(MarginTop, MarginBottom) && text?.style?.read(property) != computed.read(property) &&
            text != null -> CssStyleDecision.ReaderParagraphSpacing
        effective != computed.read(property) && text != null &&
            (property != LineHeight || text.localLineHeight != null) -> CssStyleDecision.ReaderCompatibility
        declaration != winner?.resolved -> if (property == Height) CssStyleDecision.FixedFrameHeight else CssStyleDecision.ReadingScale
        declaration.inherits(property) && (source != StyledElementSource.Document || path.isNotEmpty()) -> CssStyleDecision.Inherited
        declaration.inherits(property) && (property == FontSize && reader?.fontSize != null ||
            property == LineHeight && reader?.lineHeightMultiplier != null) -> CssStyleDecision.ReadingBase
        declaration == null || declaration.value == CssKeyword.Initial -> CssStyleDecision.Initial
        else -> CssStyleDecision.Declared
    }
}

private fun CssStyle.read(property: CssProperty): Any? = when (property) {
    FontSize -> fontSize
    LineHeight -> lineHeight
    Width -> width
    Height -> height
    MinWidth -> minWidth
    MaxWidth -> maxWidth
    MinHeight -> minHeight
    MaxHeight -> maxHeight
    MarginTop -> margin.top
    MarginRight -> margin.right
    MarginBottom -> margin.bottom
    MarginLeft -> margin.left
    TextIndent -> textIndentLength
    BoxSizing -> boxSizing
    else -> error("暂不采集的样式属性 $property")
}

private fun CssStyle.logicalAlias(property: CssProperty): CssProperty? {
    val axes = CssAxes(direction, writingMode)
    val side = TRACE_PHYSICAL_MARGINS.indexOf(property)
    if (side >= 0) return TRACE_LOGICAL_MARGINS[axes.logicalAtPhysical(side)]
    return when (property) {
        Width -> if (axes.vertical) BlockSize else InlineSize
        Height -> if (axes.vertical) InlineSize else BlockSize
        MinWidth -> if (axes.vertical) MinBlockSize else MinInlineSize
        MaxWidth -> if (axes.vertical) MaxBlockSize else MaxInlineSize
        MinHeight -> if (axes.vertical) MinInlineSize else MinBlockSize
        MaxHeight -> if (axes.vertical) MaxInlineSize else MaxBlockSize
        else -> null
    }
}

private val TRACE_PHYSICAL_MARGINS = listOf(MarginTop, MarginRight, MarginBottom, MarginLeft)
private val TRACE_LOGICAL_MARGINS = listOf(MarginBlockStart, MarginBlockEnd, MarginInlineStart, MarginInlineEnd)
