package dev.composeepub.demo.css

import dev.composeepub.demo.css.CssProperty.*
import dev.composeepub.demo.epub.EpubResourcePaths

internal sealed interface CssParsedDeclaration {
    val property: CssProperty?
    val value: Any
    val important: Boolean
}

internal data class CssDeclaration(
    override val property: CssProperty, override val value: Any, override val important: Boolean = false,
) : CssParsedDeclaration

internal data class CssCustomDeclaration(
    val name: String, override val value: String, override val important: Boolean,
) : CssParsedDeclaration {
    override val property: CssProperty? get() = null
}

/** 含 var() 的声明先保留原值，元素级联完成后再展开和校验。 */
internal data class CssPendingValue(
    val name: String, val text: String, val basePath: String?, val resourcePaths: EpubResourcePaths? = null,
)
internal data class CssContextualValue(
    val name: String, val text: String, val basePath: String?, val resourcePaths: EpubResourcePaths? = null,
)

internal data class CssRawDeclaration(val name: String, val value: String, val important: Boolean)

internal fun rawCssDeclarations(source: String, checkCancellation: () -> Unit = {}): List<CssRawDeclaration> = buildList {
    for (chunk in source.cssSplit(";", checkCancellation)) {
        checkCancellation()
        val cursor = CssCursor(chunk, checkCancellation)
        val rawName = cursor.readTo(":").cssTrim()
        val name = if (rawName.startsWith("--")) rawName else rawName.lowercase()
        if (cursor.take() == null) continue
        val parts = cursor.remainder.cssSplit("!", checkCancellation)
        val important = parts.size == 2 && parts[1].cssTrim().equals("important", ignoreCase = true)
        if (parts.size > 1 && !important) continue
        val value = parts[0].cssTrim()
        if (value.isNotEmpty() || name.startsWith("--")) add(CssRawDeclaration(name, value, important))
    }
}

internal fun parseCssDeclarations(
    source: String,
    checkCancellation: () -> Unit = {},
    basePath: String? = null,
    resourcePaths: EpubResourcePaths? = null,
): List<CssParsedDeclaration> =
    rawCssDeclarations(source, checkCancellation).flatMap {
        checkCancellation()
        val expanded = when {
            it.name.startsWith("--") -> listOf(CssCustomDeclaration(it.name, it.value, it.important))
            nextCssVariable(it.value, 0, checkCancellation) >= 0 -> {
                val resourceValue = it.name in setOf("background", "background-image", "border-image", "border-image-source", "list-style", "list-style-image")
                val text = if (resourceValue) PENDING_URL.replace(it.value) { match ->
                    parseBackgroundUrl(match.value, basePath, resourcePaths)?.let { url ->
                        "url(\"" + url.replace("\\", "\\\\").replace("\"", "\\\"") + "\")"
                    } ?: match.value
                } else it.value
                // 字面 URL 已按声明来源恢复；变量展开后保留该键及变量引入 URL 的旧基准。
                val pending = CssPendingValue(it.name, text, if (resourceValue) null else basePath,
                    if (resourceValue) null else resourcePaths)
                expandDeclaration(it.name, "unset", it.important, basePath, resourcePaths).map { declaration ->
                    checkCancellation()
                    declaration.copy(value = pending)
                }
            }
            else -> expandDeclaration(it.name, it.value, it.important, basePath, resourcePaths)
        }
        checkCancellation()
        expanded
    }

private val PENDING_URL = Regex("""url\(\s*(?:"[^"]*"|'[^']*'|[^)]*)\s*\)""")

internal fun CssDeclaration.resolveVariables(
    variables: Map<String, String>, checkCancellation: () -> Unit,
): CssDeclaration {
    val pending = value as? CssPendingValue ?: return this
    checkCancellation()
    val text = substituteCssVariables(pending.text, variables, checkCancellation)
    val resolved = text?.takeIf(String::isNotEmpty)?.let {
        expandDeclaration(pending.name, it, important, pending.basePath, pending.resourcePaths).firstOrNull { value -> value.property == property }
    }
    checkCancellation()
    // 无效的计算期赢家必须重置，不能让被覆盖的有效旧值重新胜出。
    val reset = if (resolved == null) {
        expandDeclaration(pending.name, "unset", important, pending.basePath, pending.resourcePaths).firstOrNull { it.property == property }
    } else null
    return copy(value = resolved?.value ?: reset?.value ?: CssKeyword.Unset)
}

private val PROPERTIES = CssProperty.entries.associateBy { property ->
    (if (property == WebkitBoxDecorationBreak) "-" else "") +
        property.name.replace(Regex("([a-z])([A-Z])"), "$1-$2").lowercase()
} + mapOf(
    "float" to FloatFlow, "page-break-before" to BreakBefore, "page-break-after" to BreakAfter,
    "page-break-inside" to BreakInside, "duokan-text-indent" to TextIndent,
    "border-image-source" to BorderImage, "-webkit-filter" to Filter,
    "-webkit-backdrop-filter" to WebkitBackdropFilter,
    "-webkit-line-break" to LineBreak, "duokan-line-break" to LineBreak,
    "-epub-hyphens" to Hyphens, "-webkit-hyphens" to Hyphens,
    "font-variant" to FontVariantCaps,
)

private val GLOBAL_KEYWORDS = mapOf(
    "inherit" to CssKeyword.Inherit, "initial" to CssKeyword.Initial,
    "unset" to CssKeyword.Unset, "revert" to CssKeyword.Revert,
)

private val BOXES = mapOf(
    "margin" to listOf(MarginTop, MarginRight, MarginBottom, MarginLeft),
    "margin-block" to listOf(MarginBlockStart, MarginBlockEnd),
    "margin-inline" to listOf(MarginInlineStart, MarginInlineEnd),
    "padding" to listOf(PaddingTop, PaddingRight, PaddingBottom, PaddingLeft),
    "padding-block" to listOf(PaddingBlockStart, PaddingBlockEnd),
    "padding-inline" to listOf(PaddingInlineStart, PaddingInlineEnd),
)

private val FONT = listOf(FontStyle, FontWeight, FontVariantCaps, FontStretch, FontSizeAdjust, FontSize, LineHeight, FontFamily)
private val DECORATION = listOf(TextDecorationLine, TextDecorationStyle, TextDecorationColor)
private val EMPHASIS = listOf(TextEmphasisStyle, TextEmphasisColor)

private fun expandDeclaration(
    name: String,
    value: String,
    important: Boolean,
    basePath: String? = null,
    resourcePaths: EpubResourcePaths? = null,
): List<CssDeclaration> {
    val declarations = expandPlainDeclaration(name, value, important, basePath, resourcePaths)
    if ("calc(" !in value.lowercase() && !CONTEXTUAL_UNIT.containsMatchIn(value)) return declarations
    return declarations.map { declaration ->
        if (declaration.property in CONTEXTUAL_LENGTHS) declaration.copy(value = CssContextualValue(name, value, basePath, resourcePaths))
        else declaration
    }
}

private val CONTEXTUAL_LENGTHS = setOf(
    Transform, TransformOrigin, BackgroundImage, BackgroundSize, BackgroundPositionX, BackgroundPositionY,
    Filter, BackdropFilter, WebkitBackdropFilter,
)
private val FILTER_CONTEXTUAL_LENGTHS = setOf(Filter, BackdropFilter, WebkitBackdropFilter)
private val CONTEXTUAL_UNIT = Regex("[0-9.](?:em|rem|ex)\\b", RegexOption.IGNORE_CASE)

internal fun CssDeclaration.resolveLengthContext(font: Float, rootFont: Float, checkCancellation: () -> Unit): CssDeclaration {
    val context = value as? CssContextualValue ?: return this
    val contextualRootFont = if (property in FILTER_CONTEXTUAL_LENGTHS) rootFont else 16f
    val text = resolveCssLengthTokens(context.text, font, contextualRootFont, checkCancellation)
    val resolved = expandPlainDeclaration(context.name, text, important, context.basePath, context.resourcePaths)
        .firstOrNull { it.property == property }
    return copy(value = resolved?.value ?: CssKeyword.Initial)
}

private fun expandPlainDeclaration(
    name: String, value: String, important: Boolean, basePath: String? = null,
    resourcePaths: EpubResourcePaths? = null,
): List<CssDeclaration> {
    val lower = value.lowercase()
    val keyword = GLOBAL_KEYWORDS[lower]
    val longhand = PROPERTIES[name]
    if (longhand != null) {
        if (longhand == FontFeatureSettings) {
            val features = cssFontFeatureSettings(value)
            val parsed = GLOBAL_KEYWORDS[features.raw.lowercase()]?.takeUnless { it == CssKeyword.Revert } ?: features
            return listOf(CssDeclaration(longhand, parsed, important))
        }
        if (longhand == TextSpacingTrim) {
            val spacingKeyword = GLOBAL_KEYWORDS[value.cssFontValueTrim().lowercase()]
            val parsed = spacingKeyword?.takeUnless { it == CssKeyword.Revert } ?: cssTextSpacingTrim(value)
            return listOf(CssDeclaration(longhand, parsed, important))
        }
        if (longhand == TextAlign) {
            // 冻结直接丢弃非法对齐值与 revert，保留此前有效声明。
            val align = value.cssFontValueTrim().lowercase()
            val parsed = GLOBAL_KEYWORDS[align]?.takeUnless { it == CssKeyword.Revert } ?: cssTextAlign(align)
                ?: return emptyList()
            return listOf(CssDeclaration(longhand, parsed, important))
        }
        if (longhand == FontVariantLigatures) {
            val parsed = GLOBAL_KEYWORDS[value.cssFontValueTrim().lowercase()]?.takeUnless { it == CssKeyword.Revert }
                ?: cssFontVariantLigatures(value)
            return listOf(CssDeclaration(longhand, parsed, important))
        }
        if (longhand == Quotes) {
            val parsed = keyword ?: CssQuotesValue(cssQuotes(value))
            return listOf(CssDeclaration(longhand, parsed, important))
        }
        if (longhand == CounterReset || longhand == CounterIncrement) {
            return listOf(CssDeclaration(longhand, CssCounterDeclaration(value), important))
        }
        // 冻结 text-justify 的 revert 是非法赢家，回父计算值，不回 UA。
        if (longhand == TextJustify) {
            val parsed = keyword?.takeUnless { it == CssKeyword.Revert } ?: cssTextJustify(lower)
            return listOf(CssDeclaration(longhand, parsed, important))
        }
        if (longhand == TextAlignLast) {
            val parsed = keyword?.takeUnless { it == CssKeyword.Revert } ?: CssTextAlignLastValue(cssTextAlign(lower))
            return listOf(CssDeclaration(longhand, parsed, important))
        }
        if (longhand == TextTransform) {
            val parsed = keyword?.takeUnless { it == CssKeyword.Revert } ?: cssTextTransform(lower)
            return listOf(CssDeclaration(longhand, parsed, important))
        }
        if (longhand == Hyphens) {
            val parsed = keyword?.takeUnless { it == CssKeyword.Revert } ?: cssHyphens(lower)
            return listOf(CssDeclaration(longhand, parsed, important))
        }
        if (longhand == TabSize) {
            return listOf(CssDeclaration(longhand, keyword?.takeUnless { it == CssKeyword.Revert } ?: cssTabSize(lower), important))
        }
        if (longhand in setOf(WordBreak, OverflowWrap, WordWrap, LineBreak)) {
            val parsed = keyword?.takeUnless { it == CssKeyword.Revert } ?: when (longhand) {
                WordBreak -> cssWordBreak(lower)
                LineBreak -> cssLineBreak(lower)
                else -> cssOverflowWrap(lower)
            }
            return listOf(CssDeclaration(longhand, parsed, important))
        }
        // 冻结宽高比只接受 inherit/initial/unset，revert 仍作为无效声明丢弃。
        if (longhand == AspectRatio && keyword == CssKeyword.Revert) return emptyList()
        if (longhand == BoxDecorationBreak || longhand == WebkitBoxDecorationBreak) {
            // 固定引擎仅解析 inherit/initial/unset；revert 在这两个独立键中仍为普通值。
            val parsed = when (lower) {
                "inherit" -> CssKeyword.Inherit
                "slice" -> CssBoxDecorationBreak.Slice
                "clone" -> CssBoxDecorationBreak.Clone
                else -> CssBoxDecorationBreak.Other
            }
            return listOf(CssDeclaration(longhand, parsed, important))
        }
        val parsed = keyword ?: parseLonghand(longhand, value, lower, basePath, resourcePaths) ?: return emptyList()
        return listOf(CssDeclaration(longhand, parsed, important))
    }
    expandBorderDeclaration(name, lower, important, keyword)?.let { return it }
    if (name == "flex") {
        if (keyword != null) return listOf(FlexGrow, FlexShrink, FlexBasis).map { CssDeclaration(it, keyword, important) }
        val (grow, shrink, basis) = cssFlexShorthand(value) ?: return emptyList()
        return listOf(
            CssDeclaration(FlexGrow, grow, important),
            CssDeclaration(FlexShrink, shrink, important),
            CssDeclaration(FlexBasis, basis, important),
        )
    }
    if (name == "flex-flow") {
        if (keyword != null) return listOf(FlexDirection, FlexWrap).map { CssDeclaration(it, keyword, important) }
        val words = value.cssWords()
        if (words.isEmpty() || words.size > 2) return emptyList()
        var direction: CssFlexDirection? = null
        var wrap: CssFlexWrap? = null
        for (word in words) {
            cssFlexDirection(word)?.let { if (direction != null) return emptyList(); direction = it }
            cssFlexWrap(word)?.let { if (wrap != null) return emptyList(); wrap = it }
        }
        if (direction == null && wrap == null) return emptyList()
        return buildList {
            direction?.let { add(CssDeclaration(FlexDirection, it, important)) }
            wrap?.let { add(CssDeclaration(FlexWrap, it, important)) }
        }
    }
    if (name == "gap") {
        if (keyword != null) return listOf(RowGap, ColumnGap).map { CssDeclaration(it, keyword, important) }
        val values = parseBox(listOf(RowGap, ColumnGap), lower) ?: return emptyList()
        return listOf(
            CssDeclaration(RowGap, values[0], important),
            CssDeclaration(ColumnGap, values[1], important),
        )
    }
    if (name == "list-style") {
        if (keyword != null) return listOf(ListStyleType, ListStylePosition, ListStyleImage).map { CssDeclaration(it, keyword, important) }
        return parseListStyle(value, basePath, resourcePaths)?.map { (property, parsed) -> CssDeclaration(property, parsed, important) }.orEmpty()
    }
    if (name == "columns") {
        if (keyword != null) {
            return listOf(
                CssDeclaration(ColumnCount, keyword, important),
                CssDeclaration(ColumnWidth, keyword, important),
            )
        }
        val (count, width) = cssColumnsShorthand(lower) ?: return emptyList()
        return listOf(
            CssDeclaration(ColumnCount, count ?: CssKeyword.Auto, important),
            CssDeclaration(ColumnWidth, width ?: CssKeyword.Auto, important),
        )
    }
    if (name == "column-rule") {
        if (keyword != null) {
            return listOf(
                CssDeclaration(ColumnRuleWidth, keyword, important),
                CssDeclaration(ColumnRuleStyle, keyword, important),
                CssDeclaration(ColumnRuleColor, keyword, important),
            )
        }
        val (width, style, color) = cssColumnRule(lower) ?: return emptyList()
        return listOf(
            CssDeclaration(ColumnRuleWidth, width, important),
            CssDeclaration(ColumnRuleStyle, style, important),
            CssDeclaration(ColumnRuleColor, color, important),
        )
    }
    if (name == "background-position") {
        if (keyword != null) {
            return listOf(
                CssDeclaration(BackgroundPositionX, keyword, important),
                CssDeclaration(BackgroundPositionY, keyword, important),
            )
        }
        val position = parseBackgroundPosition(lower) ?: return emptyList()
        return listOf(
            CssDeclaration(BackgroundPositionX, position.x, important),
            CssDeclaration(BackgroundPositionY, position.y, important),
        )
    }
    val properties = BOXES[name] ?: when (name) {
        "font" -> FONT
        "background" -> listOf(BackgroundImage, BackgroundColor, BackgroundRepeat, BackgroundSize, BackgroundPositionX, BackgroundPositionY)
        "text-decoration" -> DECORATION
        "text-emphasis" -> EMPHASIS
        else -> return emptyList()
    }
    val values = if (keyword != null) List(properties.size) { keyword } else when (name) {
        "font" -> parseFont(value) ?: return emptyList()
        "background" -> parseBackground(value, basePath, resourcePaths)?.let {
            listOf(it.image, it.color, it.repeat, it.size, it.positionX, it.positionY)
        } ?: return emptyList()
        "text-decoration" -> parseTextDecoration(lower) ?: return emptyList()
        "text-emphasis" -> parseTextEmphasis(value) ?: return emptyList()
        else -> parseBox(properties, lower) ?: return emptyList()
    }
    return properties.zip(values) { property, parsed -> CssDeclaration(property, parsed, important) }
}

private fun parseLonghand(
    property: CssProperty,
    value: String,
    lower: String,
    basePath: String? = null,
    resourcePaths: EpubResourcePaths? = null,
): Any? = when (property) {
    Display -> cssDisplay(lower)
    Opacity -> cssOpacity(lower)
    AspectRatio -> cssAspectRatio(lower)
    MixBlendMode -> cssMixBlendMode(lower)
    ClipPath -> if (lower == "none") CssKeyword.None else cssClipPath(value)
    Transform -> cssTransforms(value)
    TransformOrigin -> cssTransformOrigin(value)
    Filter -> cssFilters(value)
    BackdropFilter -> cssFilters(value)
    WebkitBackdropFilter -> cssFilters(value)
    Color, BackgroundColor, TextDecorationColor, TextEmphasisColor -> cssColor(lower)
    BackgroundImage -> parseBackgroundImage(value, basePath, resourcePaths)
    BackgroundRepeat -> parseBackgroundRepeat(lower)
    BackgroundSize -> parseBackgroundSize(lower)
    BackgroundPositionX -> parseBackgroundPositionAxis(lower, horizontal = true)
    BackgroundPositionY -> parseBackgroundPositionAxis(lower, horizontal = false)
    FontSize -> cssFontSize(lower)
    FontWeight -> cssFontWeight(lower)
    FontStyle -> cssItalic(lower)
    FontVariantCaps -> cssFontVariantCaps(lower)
    FontKerning -> cssFontKerning(lower)
    FontStretch -> cssFontStretch(lower)
    FontSizeAdjust -> cssFontSizeAdjust(lower)
    LineHeight -> parseLineHeight(lower)
    FontFamily -> cssFontFamilies(value)
    LetterSpacing, WordSpacing -> parseSpacing(lower)
    TextIndent -> cssMeasure(lower)
    TextJustify -> cssTextJustify(lower)
    TextAlignLast -> CssTextAlignLastValue(cssTextAlign(lower))
    TextTransform -> cssTextTransform(lower)
    TextAutospace -> cssTextAutospace(lower)
    FloatFlow -> cssFloat(lower)
    Clear -> cssClear(lower)
    Position -> cssPosition(lower)
    InitialLetter -> cssInitialLetter(lower)
    FlexDirection -> cssFlexDirection(lower)
    FlexWrap -> cssFlexWrap(lower)
    JustifyContent -> cssJustifyContent(lower)
    AlignItems -> cssAlignItems(lower)
    AlignContent -> cssAlignContent(lower)
    FlexGrow, FlexShrink -> cssFlexFactor(lower)
    FlexBasis -> cssFlexBasis(lower)
    RowGap -> parseSpacing(lower)
    ColumnGap -> cssColumnGap(lower)
    ColumnCount -> cssColumnCount(lower) ?: if (lower == "auto") CssKeyword.Auto else null
    ColumnWidth -> cssColumnWidth(lower) ?: if (lower == "auto") CssKeyword.Auto else null
    ColumnRuleWidth -> parseColumnRuleWidth(lower)
    ColumnRuleStyle -> cssBorderStyle(lower)
    ColumnRuleColor -> cssColor(lower)
    TextAlign -> cssTextAlign(lower)
    Direction -> cssDirection(lower)
    WhiteSpace -> cssWhiteSpace(lower)
    TabSize -> cssTabSize(lower)
    WordBreak -> cssWordBreak(lower)
    OverflowWrap, WordWrap -> cssOverflowWrap(lower)
    LineBreak -> cssLineBreak(lower)
    WritingMode -> cssWritingMode(lower)
    Visibility -> cssVisibility(lower)
    VerticalAlign -> cssVerticalAlign(lower)
    TextDecorationLine -> parseDecorationLines(lower.cssWords())
    TextDecorationStyle -> cssTextDecorationStyle(lower)
    TextOrientation -> cssTextOrientation(lower)
    TextCombineUpright -> cssTextCombineUpright(lower)
    TextEmphasisStyle -> cssTextEmphasisStyle(value)
    TextEmphasisPosition -> cssTextEmphasisPosition(lower)
    BorderCollapse -> cssBorderCollapse(lower)
    BorderSpacing -> cssBorderSpacing(lower)
    TableLayout -> cssTableLayout(lower)
    CaptionSide -> cssCaptionSide(lower)
    EmptyCells -> cssEmptyCells(lower)
    ListStyleType -> cssListType(value) ?: CssKeyword.Inherit.takeIf { LIST_KEYWORD.matches(value) }
    ListStylePosition -> cssListPosition(lower)
    ListStyleImage -> if (lower == "none") CssKeyword.None else parseBackgroundUrl(value, basePath, resourcePaths)
    RubyPosition -> cssRubyPosition(lower)
    RubyAlign -> cssRubyAlign(lower)
    BreakBefore -> parseBreak(lower)
    BreakAfter -> when (lower) {
        "avoid", "avoid-page" -> CssBreakAfter.Avoid
        else -> parseBreak(lower)?.let { if (it) CssBreakAfter.Force else CssBreakAfter.Auto }
    }
    BreakInside -> when (lower) {
        "avoid", "avoid-page" -> true
        "auto", "avoid-column", "avoid-region" -> false
        else -> null
    }
    BoxSizing -> when (lower) {
        "content-box" -> CssBoxSizing.ContentBox
        "border-box" -> CssBoxSizing.BorderBox
        else -> null
    }
    Content -> when (lower) {
        "normal", "none" -> CssKeyword.None
        else -> cssContent(value)
    }
    CounterReset, CounterIncrement -> CssCounterDeclaration(value)
    BorderImage -> if (lower == "none") CssKeyword.None else cssBorderImage(value, basePath, resourcePaths)
    in BorderTopWidth..BorderInlineEndColor -> parseBorderLonghand(property, lower)
    else -> parseBoxLength(property, lower)
}

private fun parseSpacing(value: String): CssMeasure? = if (value == "normal") CssMeasure(0f, CssUnit.Px) else
    cssMeasure(value)?.takeUnless { it.unit == CssUnit.Percent }

private val LIST_KEYWORD = Regex("[-_a-zA-Z\\u0080-\\uffff][-\\w\\u0080-\\uffff]*")

/** 先完整校验简写，再按冻结规则给缺省长属性补 disc/outside/none。 */
private fun parseListStyle(value: String, basePath: String?, resourcePaths: EpubResourcePaths?): Map<CssProperty, Any>? {
    val result = mutableMapOf<CssProperty, Any>()
    var none = 0
    val words = value.cssWords()
    if (words.isEmpty()) return null
    for (word in words) {
        if (word.equals("none", ignoreCase = true)) { none++; continue }
        val type = cssListType(word)
        val position = cssListPosition(word)
        val image = parseBackgroundUrl(word, basePath, resourcePaths)
        val (key, parsed) = when {
            type != null -> ListStyleType to type
            position != null -> ListStylePosition to position
            image != null -> ListStyleImage to image
            else -> return null
        }
        if (result.put(key, parsed) != null) return null
    }
    if (none > 2 || none > 0 && ListStyleType in result && ListStyleImage in result ||
        none == 2 && (ListStyleType in result || ListStyleImage in result)) return null
    if (none > 0) {
        result.getOrPut(ListStyleType) { CssListType(CssListStyleType.None) }
        result.getOrPut(ListStyleImage) { CssKeyword.None }
    }
    result.getOrPut(ListStyleType) { CssListType(CssListStyleType.Disc) }
    result.getOrPut(ListStylePosition) { CssListStylePosition.Outside }
    result.getOrPut(ListStyleImage) { CssKeyword.None }
    return result
}

private fun parseDecorationLines(tokens: List<String>): Set<CssTextDecorationLine>? {
    if (tokens == listOf("none")) return emptySet()
    if (tokens.isEmpty()) return null
    val lines = tokens.map { cssTextDecorationLine(it) ?: return null }.toSet()
    return lines.takeIf { it.size == tokens.size }
}

private fun parseTextDecoration(value: String): List<Any>? {
    val lineTokens = mutableListOf<String>()
    var style: CssTextDecorationStyle? = null
    var color: Any? = null
    for (token in value.cssWords()) {
        val candidateStyle = cssTextDecorationStyle(token)
        when {
            token == "none" || cssTextDecorationLine(token) != null -> lineTokens.add(token)
            candidateStyle != null && style == null -> style = candidateStyle
            color == null -> color = cssColor(token) ?: return null
            else -> return null
        }
    }
    val lines = if (lineTokens.isEmpty()) emptySet() else parseDecorationLines(lineTokens) ?: return null
    return listOf(lines, style ?: CssTextDecorationStyle.Solid, color ?: CssKeyword.CurrentColor)
}

private fun parseTextEmphasis(value: String): List<Any>? {
    val styles = mutableListOf<String>()
    var color: Any? = null
    for (token in value.cssWords()) {
        val parsedColor = cssColor(token.lowercase())
        if (parsedColor == null) styles.add(token)
        else {
            if (color != null) return null
            color = parsedColor
        }
    }
    if (styles.isEmpty() && color == null) return null
    val style = cssTextEmphasisStyle(if (styles.isEmpty()) "none" else styles.joinToString(" ")) ?: return null
    return listOf(style, color ?: CssKeyword.CurrentColor)
}

private fun parseLineHeight(value: String): Any? = if (value == "normal") CssKeyword.Normal else
    cssMeasure(value, allowNumber = true)?.takeIf { it.value >= 0f }

private fun parseBreak(value: String): Boolean? = when (value) {
    "always", "page", "left", "right" -> true
    "auto", "avoid", "avoid-page", "recto", "verso", "all", "column", "avoid-column", "region", "avoid-region" -> false
    else -> null
}

internal enum class CssBreakAfter { Auto, Force, Avoid }

private fun parseBoxLength(property: CssProperty, value: String): Any? {
    if (value == "normal" && (property == RowGap || property == ColumnGap)) return CssKeyword.Normal
    val margin = property in MarginTop..MarginInlineEnd
    val size = property in Width..BlockSize || property in MinWidth..MaxBlockSize
    val maximum = property in setOf(MaxWidth, MaxHeight, MaxInlineSize, MaxBlockSize)
    if ((margin || size && !maximum) && value == "auto") return CssKeyword.Auto
    if (maximum && value == "none") return CssKeyword.None
    return cssMeasure(value)?.takeIf { margin || it.value >= 0f }
}

private fun parseBox(properties: List<CssProperty>, value: String): List<Any>? {
    val words = value.cssWords()
    if (words.isEmpty() || words.size > properties.size) return null
    val first = words[0]
    val second = words.getOrElse(1) { first }
    val sides = if (properties.size == 2) listOf(first, second) else {
        listOf(first, second, words.getOrElse(2) { first }, words.getOrElse(3) { second })
    }
    return properties.zip(sides).map { (property, token) -> parseBoxLength(property, token) ?: return null }
}

private data class FontPrefix(
    val size: CssMeasure,
    val italic: Boolean,
    val weight: Any,
    val caps: Any,
    val stretch: Any,
)

private fun parseFont(value: String): List<Any>? {
    val cursor = CssCursor(value)
    val prefix = readFontPrefix(cursor) ?: return null
    cursor.skipSpace()
    val lineHeight = if (cursor.next == '/') {
        cursor.take()
        cursor.skipSpace()
        parseLineHeight(cursor.readTo(CSS_SPACE).lowercase()) ?: return null
    } else CssKeyword.Normal
    val families = cssFontFamilies(cursor.remainder.cssTrim()) ?: return null
    return listOf(prefix.italic, prefix.weight, prefix.caps, prefix.stretch,
        CssFontSizeAdjustValue(null), prefix.size, lineHeight, families)
}

private fun readFontPrefix(cursor: CssCursor): FontPrefix? {
    var italic: Boolean? = null
    var weight: Any? = null
    var caps: Any? = null
    var stretch: Any? = null
    while (cursor.next != null) {
        val token = cursor.readTo(CSS_SPACE + "/").lowercase()
        val size = cssFontSize(token)
        if (size != null) return FontPrefix(size, italic ?: false, weight ?: 400,
            caps ?: cssFontVariantCaps("normal"), stretch ?: cssFontStretch("normal"))
        when {
            token == "normal" -> Unit
            italic == null && token in listOf("italic", "oblique") -> italic = true
            caps == null && cssFontVariantCaps(token).mode != null -> caps = cssFontVariantCaps(token)
            stretch == null && cssFontStretch(token).percent != null -> stretch = cssFontStretch(token)
            weight == null -> weight = cssFontWeight(token) ?: return null
            else -> return null
        }
        if (!cursor.skipSpace()) return null
    }
    return null
}

private val BACKGROUND_KEYWORDS = setOf(
    "none", "repeat", "repeat-x", "repeat-y", "no-repeat", "round", "space", "scroll", "fixed", "local",
    "left", "right", "top", "bottom", "center", "cover", "contain", "auto", "padding-box", "border-box", "content-box",
)

private data class ParsedBackground(
    val image: Any,
    val color: Any,
    val repeat: Any,
    val size: Any,
    val positionX: Any,
    val positionY: Any,
)

private fun parseBackground(value: String, basePath: String?, resourcePaths: EpubResourcePaths?): ParsedBackground? {
    val layers = value.cssSplit(",")
    if (layers.size != 1) return null
    val slash = layers[0].cssSplit("/")
    if (slash.size > 2) return null
    val words = mergeBackgroundRepeatAxes(slash[0].cssWords())
    if (words.isEmpty()) return null
    var color: Any? = null
    var url: String? = null
    var gradient: CssGradient? = null
    var repeat: CssBackgroundRepeat? = null
    val positionWords = mutableListOf<String>()
    for (word in words) {
        val lowerWord = word.lowercase()
        val parsed = cssColor(word)
        when {
            parsed != null -> {
                if (color != null) return null
                color = parsed
            }
            lowerWord.startsWith("url(") -> {
                if (url != null || gradient != null) return null
                url = parseBackgroundUrl(word, basePath, resourcePaths) ?: return null
            }
            "gradient(" in lowerWord -> {
                if (url != null || gradient != null) return null
                gradient = parseGradient(word) ?: return null
            }
            parseBackgroundRepeat(lowerWord) != null -> {
                if (repeat != null) return null
                repeat = parseBackgroundRepeat(lowerWord)
            }
            lowerWord in setOf("left", "right", "top", "bottom", "center") || cssMeasure(lowerWord) != null ->
                positionWords += lowerWord
            lowerWord in BACKGROUND_KEYWORDS -> Unit
            else -> return null
        }
    }
    val sizeWords = mutableListOf<String>()
    for (token in mergeBackgroundRepeatAxes(slash.getOrNull(1)?.cssWords().orEmpty())) {
        val lowerToken = token.lowercase()
        val parsedRepeat = parseBackgroundRepeat(lowerToken)
        if (parsedRepeat != null) {
            if (repeat != null) return null
            repeat = parsedRepeat
        } else {
            sizeWords += lowerToken
        }
    }
    val size = if (sizeWords.isEmpty()) CssBackgroundSize.Auto
    else parseBackgroundSizeWords(sizeWords) ?: return null
    val position = parseBackgroundPositionWords(positionWords) ?: CssBackgroundPosition()
    val image: Any = when {
        url != null && gradient != null -> return null
        url != null -> CssBackgroundImage(url = url)
        gradient != null -> CssBackgroundImage(gradient = gradient)
        else -> CssKeyword.Initial
    }
    return ParsedBackground(
        image,
        color ?: CssKeyword.Initial,
        repeat ?: CssBackgroundRepeat.Repeat,
        size,
        position.x,
        position.y,
    )
}

private val GRADIENT_PATTERN = Regex(
    """^(repeating-)?(linear|radial|conic)-gradient\((.*)\)$""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

/** 渐变位置在声明解析期用 CSS 初始字号换算 em/rem，元素字号差异留作已知缺口。 */
private const val GRADIENT_ROOT_FONT = 16f

private fun parseBackgroundImage(value: String, basePath: String?, resourcePaths: EpubResourcePaths?): Any? {
    val parts = value.cssSplit(",")
    if (parts.size != 1) return null
    val text = parts[0].cssTrim()
    if (text.lowercase() == "none") return CssKeyword.None
    parseGradient(text)?.let { return CssBackgroundImage(gradient = it) }
    parseBackgroundUrl(text, basePath, resourcePaths)?.let { return CssBackgroundImage(url = it) }
    return null
}

private fun parseBackgroundUrl(value: String, basePath: String?, resourcePaths: EpubResourcePaths?): String? {
    val match = Regex(
        """^url\(\s*(?:"([^"]*)"|'([^']*)'|([^)]*))\s*\)$""",
        RegexOption.IGNORE_CASE,
    ).matchEntire(value.trim()) ?: return null
    val url = (1..3).map { match.groupValues[it] }.firstOrNull(String::isNotEmpty)?.trim()
    return url?.takeIf { it.isNotEmpty() }?.let { cssImageUrl(it, basePath, resourcePaths) }
}

/** 简写只合并相邻的双轴词，保留跨颜色、资源或斜线的重复字段校验。 */
private fun mergeBackgroundRepeatAxes(words: List<String>): List<String> = buildList {
    val axes = setOf("repeat", "no-repeat")
    var index = 0
    while (index < words.size) {
        val first = words[index++]
        val second = words.getOrNull(index)
        if (first.lowercase() in axes && second?.lowercase() in axes) {
            add("$first $second")
            index++
        } else add(first)
    }
}

private fun parseBackgroundRepeat(value: String): CssBackgroundRepeat? = when (value.cssWords().joinToString(" ")) {
    "repeat", "repeat repeat" -> CssBackgroundRepeat.Repeat
    "repeat-x", "repeat no-repeat" -> CssBackgroundRepeat.RepeatX
    "repeat-y", "no-repeat repeat" -> CssBackgroundRepeat.RepeatY
    "no-repeat", "no-repeat no-repeat" -> CssBackgroundRepeat.NoRepeat
    else -> null
}

private fun parseBackgroundSize(value: String): CssBackgroundSize? =
    parseBackgroundSizeWords(value.cssWords())

private fun parseBackgroundSizeWords(words: List<String>): CssBackgroundSize? {
    if (words.isEmpty() || words.size > 2) return null
    if (words.size == 1 && words[0] in setOf("cover", "contain")) {
        return if (words[0] == "cover") CssBackgroundSize.Cover else CssBackgroundSize.Contain
    }
    val sizes = words.map { word -> if (word == "auto") null else backgroundLength(word) ?: return null }
    return when (sizes.size) {
        1 -> CssBackgroundSize.Explicit(sizes[0], null)
        else -> CssBackgroundSize.Explicit(sizes[0], sizes[1])
    }
}

private fun backgroundLength(value: String): CssLength? {
    val measure = cssMeasure(value) ?: return null
    return when (measure.unit) {
        CssUnit.Percent -> CssLength(measure.value, CssLengthUnit.Percent)
        else -> CssLength(measure.length(GRADIENT_ROOT_FONT, GRADIENT_ROOT_FONT).value)
    }
}

private fun parseBackgroundPosition(value: String): CssBackgroundPosition? =
    parseBackgroundPositionWords(value.cssWords())

private fun parseBackgroundPositionAxis(value: String, horizontal: Boolean): CssLength? =
    backgroundAxis(value.trim(), horizontal)

private fun parseBackgroundPositionWords(words: List<String>): CssBackgroundPosition? {
    if (words.isEmpty() || words.size > 2) return null
    if (words.size == 1) {
        val center = CssLength(50f, CssLengthUnit.Percent)
        return when (words[0]) {
            "left", "right" -> CssBackgroundPosition(backgroundAxis(words[0], true)!!, center)
            "top", "bottom" -> CssBackgroundPosition(center, backgroundAxis(words[0], false)!!)
            else -> CssBackgroundPosition(backgroundAxis(words[0], true) ?: return null, center)
        }
    }
    var first = words[0]
    var second = words[1]
    if ((first in setOf("top", "bottom") && second in setOf("left", "right", "center")) ||
        (first == "center" && second in setOf("left", "right"))) {
        val swap = first
        first = second
        second = swap
    }
    val x = backgroundAxis(first, horizontal = true) ?: return null
    val y = backgroundAxis(second, horizontal = false) ?: return null
    return CssBackgroundPosition(x, y)
}

private fun backgroundAxis(value: String, horizontal: Boolean): CssLength? = when (value) {
    "left" -> if (horizontal) CssLength(0f, CssLengthUnit.Percent) else null
    "right" -> if (horizontal) CssLength(100f, CssLengthUnit.Percent) else null
    "top" -> if (!horizontal) CssLength(0f, CssLengthUnit.Percent) else null
    "bottom" -> if (!horizontal) CssLength(100f, CssLengthUnit.Percent) else null
    "center" -> CssLength(50f, CssLengthUnit.Percent)
    else -> backgroundLength(value)
}

private fun parseGradient(value: String): CssGradient? {
    val match = GRADIENT_PATTERN.matchEntire(value.trim()) ?: return null
    val repeating = match.groupValues[1].isNotEmpty()
    val kind = match.groupValues[2].lowercase()
    val parts = match.groupValues[3].cssSplit(",").map(String::cssTrim)
    if (kind == "conic") {
        if (repeating || parts.size < 2) return null
        val colors = parts.map { cssColor(it) as? UInt ?: return null }
        return CssConicGradient(colors.map(::CssGradientStop))
    }
    if (parts.size < 2) return null
    // 多背景层暂不支持；任一层仍含 gradient( 时放弃整条声明。
    if (parts.any { "gradient(" in it.lowercase() }) return null
    var prelude = ""
    val stops = mutableListOf<CssGradientStop>()
    val first = parseGradientStops(parts.first())
    if (first.isEmpty()) prelude = parts.first() else stops += first
    for (index in 1 until parts.size) stops += parseGradientStops(parts[index])
    if (stops.size < 2) return null
    if (kind == "linear") {
        return CssLinearGradient(parseGradientAngle(prelude), stops, repeating)
    }
    val (shape, centerX, centerY) = parseRadialPrelude(prelude)
    return CssRadialGradient(shape, centerX, centerY, stops, repeating)
}

/** 去掉颜色函数与色值后收集最多两个位置；未声明位置的色标交给绘制层均分。 */
private fun parseGradientStops(text: String): List<CssGradientStop> {
    val color = firstColorIn(text) ?: return emptyList()
    val withoutColor = text
        .replace(Regex("""(?:rgba?|hsla?)\([^)]*\)""", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("""#[0-9a-fA-F]+"""), " ")
    val positions = mutableListOf<CssGradientStop>()
    for (token in withoutColor.cssWords()) {
        if (positions.size == 2) break
        if (token.endsWith('%')) {
            val percent = token.dropLast(1).toFloatOrNull()?.takeIf { it.isFinite() } ?: continue
            positions += CssGradientStop(color, position = percent / 100f)
            continue
        }
        val measure = cssMeasure(token) ?: continue
        val px = measure.length(GRADIENT_ROOT_FONT, GRADIENT_ROOT_FONT).value
        positions += CssGradientStop(color, positionPx = px)
    }
    if (positions.isEmpty()) return listOf(CssGradientStop(color))
    if (positions.size == 1) return positions
    val first = positions[0]
    var second = positions[1]
    if (first.position != null && second.position != null && second.position < first.position) {
        second = second.copy(position = first.position)
    } else if (first.positionPx != null && second.positionPx != null && second.positionPx < first.positionPx) {
        second = second.copy(positionPx = first.positionPx)
    }
    return listOf(first, second)
}

private fun firstColorIn(text: String): UInt? {
    Regex("""(?:rgba?|hsla?)\([^)]*\)""", RegexOption.IGNORE_CASE).find(text)?.let { match ->
        (cssColor(match.value.lowercase()) as? UInt)?.let { return it }
    }
    for (token in text.cssWords()) {
        if (token.contains('(')) continue
        (cssColor(token.lowercase()) as? UInt)?.let { return it }
    }
    return null
}

private fun parseGradientAngle(prelude: String): Float {
    val text = prelude.trim().lowercase()
    if (text.isEmpty()) return 180f
    Regex("""^([-+]?\d*\.?\d+)(deg|grad|rad|turn)$""").matchEntire(text)?.let { match ->
        val value = match.groupValues[1].toFloat()
        return when (match.groupValues[2]) {
            "grad" -> value * 0.9f
            "rad" -> value * 180f / kotlin.math.PI.toFloat()
            "turn" -> value * 360f
            else -> value
        }
    }
    if (!text.startsWith("to ")) return 180f
    val sides = text.substring(3).cssWords().toSet()
    val right = "right" in sides
    val left = "left" in sides
    val top = "top" in sides
    val bottom = "bottom" in sides
    return when {
        top && right -> 45f
        top && left -> 315f
        bottom && right -> 135f
        bottom && left -> 225f
        right -> 90f
        left -> 270f
        top -> 0f
        else -> 180f
    }
}

private fun parseRadialPrelude(prelude: String): Triple<CssRadialShape, CssLength, CssLength> {
    var shape = CssRadialShape.Ellipse
    var x = CssLength(50f, CssLengthUnit.Percent)
    var y = CssLength(50f, CssLengthUnit.Percent)
    val tokens = prelude.trim().lowercase().cssWords()
    if (tokens.isEmpty()) return Triple(shape, x, y)
    if ("circle" in tokens) shape = CssRadialShape.Circle
    val at = tokens.indexOf("at")
    if (at < 0) return Triple(shape, x, y)
    val positions = mutableListOf<CssLength>()
    for (token in tokens.drop(at + 1)) {
        gradientPosition(token)?.let { positions += it }
    }
    if (positions.isEmpty()) return Triple(shape, x, y)
    if (positions.size == 1) {
        if (tokens.getOrNull(at + 1) in setOf("top", "bottom")) y = positions[0] else x = positions[0]
    } else {
        x = positions[0]
        y = positions[1]
    }
    return Triple(shape, x, y)
}

private fun gradientPosition(token: String): CssLength? = when (token) {
    "left", "top" -> CssLength(0f, CssLengthUnit.Percent)
    "center" -> CssLength(50f, CssLengthUnit.Percent)
    "right", "bottom" -> CssLength(100f, CssLengthUnit.Percent)
    else -> {
        val measure = cssMeasure(token) ?: return null
        when (measure.unit) {
            CssUnit.Percent -> CssLength(measure.value, CssLengthUnit.Percent)
            else -> CssLength(measure.length(GRADIENT_ROOT_FONT, GRADIENT_ROOT_FONT).value)
        }
    }
}
