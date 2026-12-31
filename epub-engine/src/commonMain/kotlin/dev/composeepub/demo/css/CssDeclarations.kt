package dev.composeepub.demo.css

import androidx.compose.ui.graphics.Color as InkColor
import dev.composeepub.demo.css.CssProperty.*
import dev.composeepub.demo.epub.EpubResourcePaths
import dev.composeepub.demo.epub.hasEpubUriScheme
import dev.composeepub.demo.epub.resolveEpubPath

internal sealed interface CssParsedDeclaration {
    val property: CssProperty?
    val value: Any
    val important: Boolean
}

internal data class CssDeclaration(
    override val property: CssProperty, override val value: Any, override val important: Boolean = false,
) : CssParsedDeclaration

/** 错拼仅作为元素级纠错候选，不参与正常级联。 */
internal data class CssAlignmentTypo(
    override val value: CssTextAlign, override val important: Boolean,
) : CssParsedDeclaration {
    override val property = TextAlign
}

private fun CssRawDeclaration.alignmentFallback(): List<CssAlignmentTypo> {
    if (name != "text-align") return emptyList()
    val direction = when (value.cssFontValueTrim().lowercase()) {
        "ennter", "cener", "cenetr", "centre" -> CssTextAlign.Center
        "rihgt" -> CssTextAlign.Right
        "letf", "lrft", "lft" -> CssTextAlign.Left
        else -> return emptyList()
    }
    return listOf(CssAlignmentTypo(direction, important))
}

internal data class CssCustomDeclaration(
    val name: String, override val value: String, override val important: Boolean,
) : CssParsedDeclaration {
    override val property: CssProperty? get() = null
}

/** 含 var() 的声明先保留原值，元素级联完成后再展开和校验。 */
internal data class CssPendingValue(
    val name: String, val text: String, val basePath: String?, val resourcePaths: EpubResourcePaths? = null,
)
internal sealed interface CssElementValue
internal data class CssContextualValue(
    val name: String, val text: String, val basePath: String?, val resourcePaths: EpubResourcePaths? = null,
) : CssElementValue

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
                .ifEmpty { it.alignmentFallback() }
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
    val text = substituteCssVariables(pending.text, checkCancellation, variables::get)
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
    if (property == ZIndex) return@associateBy "z-index"
    (if (property == WebkitBoxDecorationBreak) "-" else "") +
        property.name.replace(Regex("([a-z])([A-Z])"), "$1-$2").lowercase()
} + mapOf(
    "float" to FloatFlow, "page-break-before" to BreakBefore, "page-break-after" to BreakAfter,
    "page-break-inside" to BreakInside, "border-image-source" to BorderImage,
    "-webkit-text-fill-color" to WebkitTextFillColor,
    "-webkit-backdrop-filter" to WebkitBackdropFilter,
    "-duokan-bleed" to DuokanBleed, "qrbleed" to DuokanBleed,
    "font-variant" to FontVariantCaps, "grid-column-gap" to ColumnGap, "grid-row-gap" to RowGap,
)

private val GLOBAL_KEYWORDS = mapOf(
    "inherit" to CssKeyword.Inherit, "initial" to CssKeyword.Initial,
    "unset" to CssKeyword.Unset, "revert" to CssKeyword.Revert,
)

private val BOXES = mapOf(
    "overflow" to listOf(OverflowX, OverflowY),
    "margin" to listOf(MarginTop, MarginRight, MarginBottom, MarginLeft),
    "inset" to listOf(Top, Right, Bottom, Left),
    "inset-block" to listOf(InsetBlockStart, InsetBlockEnd),
    "inset-inline" to listOf(InsetInlineStart, InsetInlineEnd),
    "margin-block" to listOf(MarginBlockStart, MarginBlockEnd),
    "margin-inline" to listOf(MarginInlineStart, MarginInlineEnd),
    "padding" to listOf(PaddingTop, PaddingRight, PaddingBottom, PaddingLeft),
    "padding-block" to listOf(PaddingBlockStart, PaddingBlockEnd),
    "padding-inline" to listOf(PaddingInlineStart, PaddingInlineEnd),
)

private val FONT = listOf(FontStyle, FontWeight, FontVariantCaps, FontStretch, FontSizeAdjust, FontSize, LineHeight, FontFamily)
private val DECORATION = listOf(TextDecorationLine, TextDecorationStyle, TextDecorationColor, TextDecorationThickness)
private val EMPHASIS = listOf(TextEmphasisStyle, TextEmphasisColor)

private fun expandDeclaration(
    name: String,
    value: String,
    important: Boolean,
    basePath: String? = null,
    resourcePaths: EpubResourcePaths? = null,
): List<CssDeclaration> {
    if (value.hasSchemeFunction()) {
        val (light, dark) = schemeBranches(value) ?: return emptyList()
        val first = expandBranch(name, light, important, basePath, resourcePaths)
        if (light == dark) return first
        val second = expandBranch(name, dark, important, basePath, resourcePaths)
        if (first.size != second.size) return emptyList()
        return first.mapIndexed { index, declaration ->
            val other = second[index]
            if (other.property != declaration.property) return emptyList()
            if (declaration == other) declaration
            else declaration.copy(value = CssSchemeValue(declaration.value, other.value))
        }
    }
    return expandBranch(name, value, important, basePath, resourcePaths)
}

private fun expandBranch(
    name: String, value: String, important: Boolean, basePath: String?, resourcePaths: EpubResourcePaths?,
): List<CssDeclaration> {
    val declarations = expandPlainDeclaration(name, value, important, basePath, resourcePaths)
    if (!value.containsCssMath() && !CONTEXTUAL_UNIT.containsMatchIn(value)) return declarations
    return declarations.map { declaration ->
        if (declaration.property in CONTEXTUAL_LENGTHS || declaration.value is CssGradient) {
            declaration.copy(value = CssContextualValue(name, value, basePath, resourcePaths))
        } else declaration
    }
}

private val CONTEXTUAL_LENGTHS = setOf(
    Transform, TransformOrigin, ClipPath, BackgroundImage, BackgroundSize, BackgroundPositionX, BackgroundPositionY,
    ObjectPosition, Filter, BackdropFilter, WebkitBackdropFilter,
)
private val FILTER_CONTEXTUAL_LENGTHS = setOf(Filter, BackdropFilter, WebkitBackdropFilter)
private val CONTEXTUAL_UNIT = Regex("[0-9.](?:em|rem|ex)\\b", RegexOption.IGNORE_CASE)

internal fun CssDeclaration.resolveLengthContext(font: Float, rootFont: Float, checkCancellation: () -> Unit): CssDeclaration {
    val context = value as? CssContextualValue ?: return this
    val text = resolveCssLengthTokens(context.text, font, rootFont, checkCancellation,
        deferPercentage = property !in FILTER_CONTEXTUAL_LENGTHS)
    val resolved = expandPlainDeclaration(context.name, text, important, context.basePath, context.resourcePaths)
        .firstOrNull { it.property == property }
    return copy(value = resolved?.value ?: CssKeyword.Initial)
}

private fun expandPlainDeclaration(
    rawName: String, rawValue: String, important: Boolean, basePath: String? = null,
    resourcePaths: EpubResourcePaths? = null,
): List<CssDeclaration> {
    // 字面值、变量替换和相对长度重算都在此处映射，保持原始声明次序和重要性。
    val name = CSS_PROPERTY_ALIASES[rawName] ?: rawName
    val value = aliasValue(rawName, name, rawValue)
    val lower = value.lowercase()
    val keyword = GLOBAL_KEYWORDS[lower]
    val longhand = PROPERTIES[name]
    if (longhand != null) {
        if ((rawName == "duokan-text-fill" || rawName == "-duokan-text-fill") && "-gradient(" in lower) {
            val fill = parseGradient(lower) ?: firstFillColor(lower) ?: return emptyList()
            return listOf(CssDeclaration(Color, fill, important))
        }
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
        val parsed = keyword ?: if (longhand in BACKGROUND_FIELDS && ',' in value) {
            val layers = value.cssSplit(",").map {
                val text = it.cssTrim()
                parseLonghand(longhand, text, text.lowercase(), basePath, resourcePaths) ?: return emptyList()
            }
            layers.singleOrNull() ?: layers
        } else parseLonghand(longhand, value, lower, basePath, resourcePaths) ?: return emptyList()
        return listOf(CssDeclaration(longhand, parsed, important))
    }
    if (name == "border-radius") {
        val values = if (keyword != null) List(4) { keyword } else parseBorderRadii(lower) ?: return emptyList()
        return radiusProperties.zip(values) { property, radius -> CssDeclaration(property, radius, important) }
    }
    expandBorderDeclaration(name, lower, important, keyword)?.let { return it }
    if (name == "grid-column" || name == "grid-row" || name == "grid-area") {
        return gridPlacement(name, value, important, keyword)
    }
    if (name == "grid" || name == "grid-template") {
        return gridShorthand(name, value, important, keyword)
    }
    if (name == "place-self" || name == "place-items" || name == "place-content") {
        val keys = when (name) {
            "place-items" -> listOf(AlignItems, JustifyItems)
            "place-self" -> listOf(AlignSelf, JustifySelf)
            else -> listOf(AlignContent, JustifyContent)
        }
        val words = lower.cssWords()
        if (words.size !in 1..2) return emptyList()
        return keys.mapIndexed { index, property ->
            val part = words.getOrElse(index) { words.first() }
            CssDeclaration(property, keyword ?: parseLonghand(property, part, part) ?: return emptyList(), important)
        }
    }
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
            val axis = cssFlexDirection(word)
            val wrapping = cssFlexWrap(word)
            when {
                axis != null && direction == null -> direction = axis
                wrapping != null && wrap == null -> wrap = wrapping
                else -> return emptyList()
            }
        }
        return listOf(
            CssDeclaration(FlexDirection, direction ?: CssFlexDirection.Row, important),
            CssDeclaration(FlexWrap, wrap ?: CssFlexWrap.NoWrap, important),
        )
    }
    if (name == "gap" || name == "grid-gap") {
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
    if (name == "outline") {
        val properties = listOf(OutlineWidth, OutlineStyle, OutlineColor)
        if (keyword != null) return properties.map { CssDeclaration(it, keyword, important) }
        val values = cssColumnRule(lower)?.toList() ?: return emptyList()
        return properties.zip(values) { property, parsed -> CssDeclaration(property, parsed, important) }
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
        val positions = lower.cssSplit(",").map { parseBackgroundPosition(it) ?: return emptyList() }
        return listOf(
            CssDeclaration(BackgroundPositionX, positions.layerValues { it.x }, important),
            CssDeclaration(BackgroundPositionY, positions.layerValues { it.y }, important),
        )
    }
    val properties = BOXES[name] ?: when (name) {
        "font" -> FONT
        "background" -> BACKGROUND_FIELDS + BackgroundColor
        "text-decoration" -> DECORATION
        "text-emphasis" -> EMPHASIS
        else -> return emptyList()
    }
    val values = if (keyword != null) List(properties.size) { keyword } else when (name) {
        "font" -> parseFont(value) ?: return emptyList()
        "background" -> parseBackground(value, basePath, resourcePaths) ?: return emptyList()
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
    OverflowX, OverflowY -> parseBoxLength(property, lower)
    ZIndex -> if (lower == "auto") 0 else lower.toIntOrNull()
    AspectRatio -> cssAspectRatio(lower)
    MixBlendMode -> cssMixBlendMode(lower)
    ClipPath -> if (lower == "none") CssKeyword.None else cssClipPath(value)
    Transform -> cssTransforms(value)
    TransformOrigin -> cssTransformOrigin(value)
    Filter, BackdropFilter, WebkitBackdropFilter -> cssFilters(value)
    ColorScheme -> cssColorScheme(lower)
    Color -> cssColor(lower, preserveModern = true)
    WebkitTextFillColor, BackgroundColor, TextDecorationColor, TextEmphasisColor -> cssColor(lower)
    BackgroundImage -> parseBackgroundImage(value, basePath, resourcePaths)
    BorderTopLeftRadius, BorderTopRightRadius, BorderBottomRightRadius, BorderBottomLeftRadius,
    BorderStartStartRadius, BorderStartEndRadius, BorderEndStartRadius, BorderEndEndRadius ->
        parseCornerRadius(lower)
    BackgroundOrigin -> backgroundOrigin(lower)
    BackgroundClip -> backgroundClip(lower)
    BackgroundAttachment -> backgroundAttachment(lower)
    DuokanBleed -> parseBleed(lower)
    BackgroundRepeat -> parseBackgroundRepeat(lower)
    BackgroundSize -> parseBackgroundSize(lower)
    BackgroundPositionX -> backgroundAxis(lower, horizontal = true)
    BackgroundPositionY -> backgroundAxis(lower, horizontal = false)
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
    HangingPunctuation -> when (lower) {
        "allow-end" -> true
        "none" -> false
        else -> null
    }
    TextOverflow -> lower == "ellipsis"
    FloatFlow -> cssFloat(lower)
    Clear -> cssClear(lower)
    Position -> cssPosition(lower)
    ObjectFit -> cssObjectFit(lower)
    ObjectPosition -> parseObjectPosition(lower)
    InitialLetter -> cssInitialLetter(lower)
    FlexDirection -> cssFlexDirection(lower)
    FlexWrap -> cssFlexWrap(lower)
    JustifyContent -> cssJustifyContent(lower) ?: cssAlignContent(lower)
    GridTemplateAreas -> cssGridAreas(value)
    GridTemplateColumns, GridTemplateRows -> cssGridTemplate(lower)
    GridAutoColumns, GridAutoRows -> cssGridTemplate(lower, implicit = true)
    GridColumnStart, GridColumnEnd, GridRowStart, GridRowEnd -> cssGridLine(value)
    GridAutoFlow -> cssGridFlow(lower)
    JustifyItems, AlignItems -> cssAlignItems(lower)
    JustifySelf, AlignSelf -> if (lower == "auto") CssKeyword.Auto else cssAlignItems(lower)
    AlignContent -> cssAlignContent(lower)
    FlexGrow, FlexShrink -> cssFlexFactor(lower)
    FlexBasis -> cssFlexBasis(lower)
    RowGap, ColumnGap -> parseBoxLength(property, lower)
    ColumnCount -> cssColumnCount(lower) ?: if (lower == "auto") CssKeyword.Auto else null
    ColumnWidth -> cssColumnWidth(lower) ?: if (lower == "auto") CssKeyword.Auto else null
    BoxShadow -> cssBoxShadow(lower)
    TextShadow -> cssBoxShadow(lower, text = true)
    OutlineOffset -> cssDecorationLength(lower)
    ColumnRuleWidth, OutlineWidth -> parseColumnRuleWidth(lower)
    ColumnRuleStyle, OutlineStyle -> cssBorderStyle(lower)
    ColumnRuleColor, OutlineColor -> cssColor(lower)
    TextAlign -> cssTextAlign(lower)
    Direction -> cssDirection(lower)
    UnicodeBidi -> when (lower) {
        "normal" -> false
        "embed" -> true
        else -> null
    }
    WhiteSpace -> cssWhiteSpace(lower)
    TabSize -> cssTabSize(lower)
    WordBreak -> cssWordBreak(lower)
    OverflowWrap, WordWrap -> cssOverflowWrap(lower)
    LineBreak -> cssLineBreak(lower)
    WritingMode -> cssWritingMode(lower)
    Visibility -> cssVisibility(lower)
    PointerEvents -> when (lower) {
        "auto" -> true
        "none" -> false
        else -> null
    }
    VerticalAlign -> cssVerticalAlign(lower)
    TextDecorationLine -> parseDecorationLines(lower.cssWords())
    TextDecorationStyle -> cssTextDecorationStyle(lower)
    TextDecorationThickness -> decorationThickness(lower)
    TextUnderlineOffset -> if (lower == "auto") CssKeyword.Auto else cssMeasure(lower)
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
        else -> cssContent(value) { generatedImageUrl(it, basePath, resourcePaths) }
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

private fun decorationThickness(token: String): Any? = when (token) {
    "auto", "from-font" -> CssKeyword.Auto
    else -> cssMeasure(token)?.takeIf { it.value >= 0f }
}

private fun parseTextDecoration(value: String): List<Any>? {
    var thickness: Any? = null
    val lineTokens = mutableListOf<String>()
    var style: CssTextDecorationStyle? = null
    var color: Any? = null
    for (token in value.cssWords()) {
        if (token == "duokan-wavyline") {
            if (style != null) return null
            style = CssTextDecorationStyle.Wavy
            lineTokens.add("underline")
            continue
        }
        val candidateStyle = cssTextDecorationStyle(token)
        val candidateColor = cssColor(token)
        when {
            token == "none" || cssTextDecorationLine(token) != null -> lineTokens.add(token)
            candidateStyle != null && style == null -> style = candidateStyle
            color == null && candidateColor != null -> color = candidateColor
            thickness == null -> thickness = decorationThickness(token) ?: return null
            else -> return null
        }
    }
    val lines = if (lineTokens.isEmpty()) emptySet() else parseDecorationLines(lineTokens) ?: return null
    return listOf(lines, style ?: CssTextDecorationStyle.Solid, color ?: CssKeyword.CurrentColor, thickness ?: CssKeyword.Auto)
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
    if (property == OverflowX || property == OverflowY) return when (value) {
        "hidden", "auto", "scroll" -> CssOverflowAxis.ScrollContainer
        "clip" -> CssOverflowAxis.Clip
        "visible" -> CssOverflowAxis.Visible
        else -> null
    }
    if (value == "normal" && (property == RowGap || property == ColumnGap)) return CssKeyword.Normal
    if (property == Width || property == MaxWidth) {
        when (value) {
            "fit-content", "-moz-fit-content", "-webkit-fit-content" -> return fitContentWidth
        }
    }
    val signed = property in MarginTop..MarginInlineEnd || property in Top..InsetInlineEnd
    val size = property in Width..BlockSize || property in MinWidth..MaxBlockSize
    val maximum = property in setOf(MaxWidth, MaxHeight, MaxInlineSize, MaxBlockSize)
    if ((signed || size && !maximum) && value == "auto") return CssKeyword.Auto
    if (maximum && value == "none") return CssKeyword.None
    return cssMeasure(value)?.takeIf { signed || it.value >= 0f }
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

internal val radiusProperties = listOf(
    BorderTopLeftRadius, BorderTopRightRadius, BorderBottomRightRadius, BorderBottomLeftRadius,
)

internal data class CssCornerRadius(val x: CssMeasure, val y: CssMeasure)

private fun parseCornerRadius(value: String): CssCornerRadius? {
    val words = value.cssWords()
    if (words.size !in 1..2) return null
    val x = cssMeasure(words.first())?.takeIf { it.value >= 0f } ?: return null
    val y = cssMeasure(words.last())?.takeIf { it.value >= 0f } ?: return null
    return CssCornerRadius(x, y)
}

private fun parseBorderRadii(value: String): List<CssCornerRadius>? {
    val axes = value.cssSplit("/")
    if (axes.size > 2) return null
    val radii = axes.map { axis ->
        val words = axis.cssWords()
        if (words.size !in 1..4) return null
        val values = words.map { word -> cssMeasure(word)?.takeIf { it.value >= 0f } ?: return null }
        val first = values.first()
        val second = values.getOrElse(1) { first }
        listOf(first, second, values.getOrElse(2) { first }, values.getOrElse(3) { second })
    }
    return radii.first().zip(radii.last(), ::CssCornerRadius)
}

private val BACKGROUND_FIELDS = listOf(
    BackgroundImage, BackgroundRepeat, BackgroundSize, BackgroundPositionX, BackgroundPositionY,
    BackgroundOrigin, BackgroundClip, BackgroundAttachment,
)

private fun parseBleed(value: String): CssBleed? {
    if (value == "none" || value == "auto") return defaultBleed
    if (value == "all" || value == "both") return CssBleed(true, true, true, true)
    // 方向允许连写或以 CSS 空白分隔，未知词不能覆盖前面的有效声明。
    var index = 0
    var left = false
    var right = false
    var top = false
    var bottom = false
    while (index < value.length) {
        when {
            value[index] in CSS_SPACE -> index++
            !left && value.startsWith("left", index) -> { left = true; index += 4 }
            !right && value.startsWith("right", index) -> { right = true; index += 5 }
            !top && value.startsWith("top", index) -> { top = true; index += 3 }
            !bottom && value.startsWith("bottom", index) -> { bottom = true; index += 6 }
            else -> return null
        }
    }
    return CssBleed(left, right, top, bottom).takeIf { it.any }
}

private fun backgroundOrigin(value: String): CssBackgroundOrigin? = when (value) {
    "padding-box", "padding" -> CssBackgroundOrigin.PaddingBox
    "content-box", "content" -> CssBackgroundOrigin.ContentBox
    "border-box", "border" -> CssBackgroundOrigin.BorderBox
    else -> null
}

private fun backgroundClip(value: String): CssBackgroundClip? = when (value) {
    "padding-box", "padding" -> CssBackgroundClip.PaddingBox
    "content-box", "content" -> CssBackgroundClip.ContentBox
    "border-box", "border" -> CssBackgroundClip.BorderBox
    "text" -> CssBackgroundClip.Text
    else -> null
}

private inline fun <T> List<T>.layerValues(select: (T) -> Any): Any =
    if (size == 1) select(first()) else map(select)

private fun parseBackground(value: String, basePath: String?, resourcePaths: EpubResourcePaths?): List<Any>? {
    val parts = value.cssSplit(",")
    val layers = parts.mapIndexed { index, part ->
        val layer = BackgroundShorthand(basePath, resourcePaths)
        if (!layer.parse(part) || index != parts.lastIndex && layer.color != null) return null
        layer
    }
    return listOf(
        layers.layerValues { it.image ?: CssBackgroundImage() },
        layers.layerValues { it.repeat ?: CssBackgroundRepeat.Repeat },
        layers.layerValues { it.size },
        layers.layerValues { it.position.x },
        layers.layerValues { it.position.y },
        layers.layerValues { it.origin ?: CssBackgroundOrigin.PaddingBox },
        layers.layerValues { it.clip ?: CssBackgroundClip.BorderBox },
        layers.layerValues { it.attachment ?: CssBackgroundAttachment.Scroll },
        layers.last().color ?: CssKeyword.Initial,
    )
}

/** 函数的右括号也是词边界，例如移除注释后可能出现 url(a)space。 */
private fun String.backgroundWords(): List<String> = buildList {
    val cursor = CssCursor(this@backgroundWords)
    while (true) {
        cursor.skipSpace()
        if (cursor.next == null) break
        add(cursor.backgroundWord() ?: return emptyList())
    }
}

private fun CssCursor.backgroundWord(): String? {
    val start = position
    readTo(CSS_SPACE + "(,")
    if (next == '(' && group('(', ')') == null) return null
    if (position == start) return null
    return text.substring(start, position)
}

/** 单层简写在级联前完整校验；背景色只可出现在最底层。 */
private class BackgroundShorthand(private val basePath: String?, private val paths: EpubResourcePaths?) {
    var color: Any? = null
    var image: CssBackgroundImage? = null
    var repeat: CssBackgroundRepeat? = null
    var size: CssBackgroundSize = CssBackgroundSize.Auto
    var position = CssBackgroundPosition()
    var origin: CssBackgroundOrigin? = null
    var clip: CssBackgroundClip? = null
    var attachment: CssBackgroundAttachment? = null
    private var boxes = 0

    fun parse(text: String): Boolean {
        val groups = text.cssSplit("/")
        if (groups.size > 2) return false
        val words = mergeBackgroundRepeatAxes(groups.first().backgroundWords())
        if (words.isEmpty()) return false
        val start = words.indexOfFirst { positionWord(it.lowercase()) }
        val end = if (start < 0) 0 else words.drop(start).takeWhile { positionWord(it.lowercase()) }.size + start
        if (start >= 0) {
            position = parseBackgroundPositionWords(words.subList(start, end).map { it.lowercase() }) ?: return false
        }
        for (i in words.indices) if (i !in start until end && !consume(words[i])) return false
        if (groups.size == 1) return true
        if (end != words.size) return false
        val tail = mergeBackgroundRepeatAxes(groups.last().backgroundWords())
        val dimensions = tail.takeWhile {
            it.lowercase() in setOf("cover", "contain", "auto") || cssMeasure(it) != null
        }
        size = parseBackgroundSizeWords(dimensions.map { it.lowercase() }) ?: return false
        return tail.drop(dimensions.size).all(::consume)
    }

    private fun consume(word: String): Boolean {
        val lower = word.lowercase()
        val parsedImage = parseBackgroundImage(word, basePath, paths)
        if (parsedImage != null) {
            if (image != null) return false
            image = parsedImage
            return true
        }
        val parsedRepeat = parseBackgroundRepeat(lower)
        if (parsedRepeat != null) {
            if (repeat != null) return false
            repeat = parsedRepeat
            return true
        }
        if (backgroundOrigin(lower) != null) {
            if (++boxes > 2) return false
            if (boxes == 1) origin = backgroundOrigin(lower)
            clip = backgroundClip(lower)
            return true
        }
        val parsedAttachment = backgroundAttachment(lower)
        if (parsedAttachment != null) {
            if (attachment != null) return false
            attachment = parsedAttachment
            return true
        }
        if (color != null) return false
        color = cssColor(lower) ?: return false
        return true
    }
}

private fun backgroundAttachment(word: String): CssBackgroundAttachment? = when (word) {
    "scroll" -> CssBackgroundAttachment.Scroll
    "fixed" -> CssBackgroundAttachment.Fixed
    "local" -> CssBackgroundAttachment.Local
    else -> null
}

private fun positionWord(word: String): Boolean = word in BACKGROUND_EDGES || cssMeasure(word) != null
private val BACKGROUND_EDGES = setOf("left", "right", "center", "top", "bottom")

private val GRADIENT_PATTERN = Regex(
    """^(repeating-)?(linear|radial|conic)-gradient\(([\s\S]*)\)$""",
    RegexOption.IGNORE_CASE,
)

/** 首次解析用初始字号校验语法，含相对单位的赢家在元素字号确定后重新解析。 */
private const val GRADIENT_ROOT_FONT = 16f

internal fun parseBackgroundImage(value: String, basePath: String?, resourcePaths: EpubResourcePaths?): CssBackgroundImage? {
    val text = value.cssTrim()
    if (text.lowercase() == "none") return CssBackgroundImage()
    parseGradient(text)?.let { return CssBackgroundImage(gradient = it) }
    parseBackgroundUrl(text, basePath, resourcePaths)?.let { return CssBackgroundImage(url = it) }
    return null
}

/** 生成图片后续与普通 img 走相同的章节 URL 入口，先把样式表相对地址固定到归档根。 */
private fun generatedImageUrl(raw: String, basePath: String?, paths: EpubResourcePaths?): String? {
    val href = raw.trim()
    if (href.isEmpty() || href.first() in "#?" || hasEpubUriScheme(href) || href.startsWith("//")) return null
    if (basePath == null && paths == null) return href
    val path = if (paths == null) resolveEpubPath(basePath.orEmpty(), href) else paths.resolve(basePath.orEmpty(), href)
    return path?.let { "/" + it.replace("%", "%25").replace("#", "%23").replace("?", "%3F") }
}

private fun parseBackgroundUrl(value: String, basePath: String?, resourcePaths: EpubResourcePaths?): String? {
    if (!value.startsWith("url(", ignoreCase = true)) return null
    val match = Regex(
        """^url\(\s*(?:"([^"]*)"|'([^']*)'|([^)]*))\s*\)$""",
        RegexOption.IGNORE_CASE,
    ).matchEntire(value.trim()) ?: return null
    val url = (1..3).map { match.groupValues[it] }.firstOrNull(String::isNotEmpty)?.trim()
    return url?.takeIf { it.isNotEmpty() }?.let { cssImageUrl(it, basePath, resourcePaths) }
}

/** 简写只合并相邻的双轴词，保留跨颜色、资源或斜线的重复字段校验。 */
private fun mergeBackgroundRepeatAxes(words: List<String>): List<String> = buildList {
    val axes = setOf("repeat", "no-repeat", "space", "round")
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

private fun parseBackgroundRepeat(value: String): CssBackgroundRepeat? {
    if (value == "repeat-x") return CssBackgroundRepeat.RepeatX
    if (value == "repeat-y") return CssBackgroundRepeat.RepeatY
    val axes = value.cssWords()
    if (axes.size !in 1..2) return null
    val x = repeatMode(axes.first()) ?: return null
    val y = repeatMode(axes.last()) ?: return null
    return CssBackgroundRepeat.entries.first { it.x == x && it.y == y }
}

private fun repeatMode(value: String): CssBackgroundRepeatMode? = when (value) {
    "repeat" -> CssBackgroundRepeatMode.Repeat
    "no-repeat" -> CssBackgroundRepeatMode.NoRepeat
    "round" -> CssBackgroundRepeatMode.Round
    "space" -> CssBackgroundRepeatMode.Space
    else -> null
}

private fun parseBackgroundSize(value: String): CssBackgroundSize? =
    parseBackgroundSizeWords(value.cssWords())

private fun parseBackgroundSizeWords(words: List<String>): CssBackgroundSize? {
    if (words.isEmpty() || words.size > 2) return null
    if (words.size == 1 && words[0] in setOf("cover", "contain")) {
        return if (words[0] == "cover") CssBackgroundSize.Cover else CssBackgroundSize.Contain
    }
    val sizes = words.map { word ->
        if (word == "auto") null else backgroundLength(word)?.takeIf { it.value >= 0f } ?: return null
    }
    return when (sizes.size) {
        1 -> CssBackgroundSize.Explicit(sizes[0], null)
        else -> CssBackgroundSize.Explicit(sizes[0], sizes[1])
    }
}

private fun backgroundLength(value: String): CssLength? {
    val measure = cssMeasure(value) ?: return null
    return measure.length(GRADIENT_ROOT_FONT, GRADIENT_ROOT_FONT)
}

private fun parseBackgroundPosition(value: String): CssBackgroundPosition? =
    parseBackgroundPositionWords(value.cssWords())

private fun parseObjectPosition(value: String): CssObjectPosition? {
    val position = parsePositionWords(value.cssWords()) ?: return null
    return CssObjectPosition(position.x, position.y)
}

private fun parsePositionWords(words: List<String>): CssBackgroundPosition? =
    if (words.size == 3) null else parseBackgroundPositionWords(words)

private fun parseBackgroundPositionAxis(value: String, horizontal: Boolean): CssLength? {
    val words = value.cssWords()
    if (words.size == 1) return backgroundAxis(words.first(), horizontal)
    if (words.size != 2 || words.first() == "center" || words.first() !in BACKGROUND_EDGES) return null
    val edge = backgroundAxis(words.first(), horizontal) ?: return null
    return positionLength(words.last(), farEdge = edge.value != 0f)
}

/** 图片恰好等宽或等高时，剩余空间为零也要保留固定的边缘偏移。 */
private data class BackgroundOffset(val fraction: Float, val pixels: Float) : CssCalcExpression {
    override val hasPercent: Boolean get() = true
    override val needsBase = false
    override fun evaluate(font: Float, root: Float, percent: Float): Float = percent * fraction + pixels
}

private fun fromFarEdge(offset: CssLength): CssLength =
    if (offset.unit == CssLengthUnit.Percent) CssLength(100f - offset.value, CssLengthUnit.Percent)
    else positionOffset(100f, -offset.value)

private fun positionOffset(percent: Float, pixels: Float): CssLength {
    if (pixels == 0f) return CssLength(percent, CssLengthUnit.Percent)
    if (percent == 0f) return CssLength(pixels)
    val calculation = CssCalculation(BackgroundOffset(percent / 100f, pixels), GRADIENT_ROOT_FONT, GRADIENT_ROOT_FONT)
    return CssLength(percent, CssLengthUnit.Percent, calculation)
}

// 比较函数会随剩余空间改变分支，不能用两次采样拟合成直线。零剩余空间也有确定偏移。
private data class PositionFunction(val expression: CssCalcExpression, val farEdge: Boolean) : CssCalcExpression {
    override val hasPercent = true
    override val needsBase = false
    override fun evaluate(font: Float, root: Float, percent: Float): Float? {
        val offset = expression.evaluate(font, root, percent) ?: return null
        return if (farEdge) percent - offset else offset
    }
}

private fun positionLength(token: String, farEdge: Boolean = false): CssLength? {
    val measure = cssMeasure(token) ?: return null
    val length = measure.length(GRADIENT_ROOT_FONT, GRADIENT_ROOT_FONT)
    if (length.calculation == null) return if (farEdge) fromFarEdge(length) else length
    if (length.calculation.mixedComparison) {
        val expression = checkNotNull(measure.calculation)
        val position = PositionFunction(expression, farEdge)
        return CssLength(0f, CssLengthUnit.Px, CssCalculation(position, GRADIENT_ROOT_FONT, GRADIENT_ROOT_FONT))
    }
    // calc 在通用长度语义中将零基准视为未知，定位时按线性区间拆出像素常量。
    val start = length.resolveOrNull(100f) ?: return null
    val slope = (length.resolveOrNull(200f) ?: return null) - start
    return if (farEdge) positionOffset(100f - slope, slope - start) else positionOffset(slope, start - slope)
}

private fun edgePosition(words: List<String>): CssBackgroundPosition? {
    val split = if (words[1] in BACKGROUND_EDGES) 1 else 2
    if (words[0] !in BACKGROUND_EDGES || words[split] !in BACKGROUND_EDGES) return null
    val first = words.take(split).joinToString(" ")
    val second = words.drop(split).joinToString(" ")
    val yFirst = words[0] in setOf("top", "bottom") ||
        (words[0] == "center" && words[split] in setOf("left", "right"))
    val x = parseBackgroundPositionAxis(if (yFirst) second else first, true) ?: return null
    val y = parseBackgroundPositionAxis(if (yFirst) first else second, false) ?: return null
    return CssBackgroundPosition(x, y)
}

private fun parseBackgroundPositionWords(words: List<String>): CssBackgroundPosition? {
    if (words.isEmpty() || words.size > 4) return null
    if (words.size >= 3) return edgePosition(words)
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
    else -> positionLength(value)
}

/** 不支持的多看渐变字按首色回退，跳过可选形状，保留颜色函数内的逗号。 */
private fun firstFillColor(value: String): Any? {
    val cursor = CssCursor(value.substringAfter("-gradient(").removeSuffix(")"))
    repeat(2) {
        cursor.skipSpace()
        val token = cursor.backgroundWord() ?: return null
        cssColor(token)?.let { return it }
        cursor.readTo(",")
        if (cursor.take() == null) return null
    }
    return null
}

private fun parseGradient(value: String): CssGradient? {
    val match = GRADIENT_PATTERN.matchEntire(value.trim()) ?: return null
    val repeating = match.groupValues[1].isNotEmpty()
    val kind = match.groupValues[2].lowercase()
    val parts = match.groupValues[3].cssSplit(",").map(String::cssTrim)
    if (parts.firstOrNull().isNullOrEmpty()) return null
    val angular = kind == "conic"
    val parser = GradientStopParser(angular, parts.size)
    val prefix = if (parser.addColor(parts.first())) "" else parts.first().lowercase()
    val prelude = if ("in" in prefix) parser.readInterpolation(prefix) ?: return null else prefix
    val stops = parser.finish(parts) ?: return null
    if (angular) return conicGradient(prelude, stops, repeating)
    if (kind == "linear") return linearGradient(prelude, stops, repeating)
    return radialGradient(prelude, stops, repeating)
}

/** 颜色与双位置在同一次解析中写入。混合长度和提示等到渐变线确定后再求值。 */
private class GradientStopParser(val angular: Boolean, count: Int) {
    private val stops = ArrayList<CssGradientStop>(count)
    private var hints: MutableMap<Int, CssGradientStop>? = null
    private var calculations: MutableMap<Int, CssCalculation>? = null
    private var wide: MutableMap<Int, InkColor>? = null
    private var modern = false
    private var current: MutableList<Int>? = null

    private var interpolation: GradientMix? = null

    fun readInterpolation(prefix: String): String? {
        val words = prefix.cssWords()
        val index = words.indexOf("in")
        if (index < 0) return prefix
        val space = GradientSpace.parse(words.getOrNull(index + 1)) ?: return null
        val hasPath = words.getOrNull(index + 3) == "hue"
        val count = if (hasPath) 4 else 2
        if (index != 0 && index != words.size - count) return null
        val path = if (hasPath) {
            if (!space.polar) return null
            HuePath.entries.firstOrNull { it.name.equals(words[index + 2], ignoreCase = true) } ?: return null
        } else HuePath.Shorter
        interpolation = GradientMix(space, path)
        return (if (index == 0) words.drop(count) else words.dropLast(count)).joinToString(" ")
    }

    fun addColor(text: String): Boolean {
        val words = text.backgroundWords()
        if (words.size !in 1..3) return false
        val value = cssColor(words.first(), preserveModern = true)
        val color = when (value) {
            is UInt -> value
            is CssModernColor -> value.argb
            CssKeyword.CurrentColor -> 0xFF000000u
            else -> return false
        }
        val first = if (words.size == 1) CssGradientStop(color) else gradientStop(color, words[1]) ?: return false
        val second = if (words.size < 3) null else gradientStop(color, words[2], offset = 1) ?: return false
        if (value == CssKeyword.CurrentColor) {
            val indices = current ?: mutableListOf<Int>().also { current = it }
            indices.add(stops.size)
            if (second != null) indices.add(stops.size + 1)
        }
        if (value is CssModernColor) {
            modern = true
            value.wide?.let { ink ->
                val colors = wide ?: mutableMapOf<Int, InkColor>().also { wide = it }
                colors[stops.size] = ink
                if (second != null) colors[stops.size + 1] = ink
            }
        }
        stops.add(first)
        if (second != null) stops.add(second.after(first))
        return true
    }

    private fun gradientStop(color: UInt, token: String, offset: Int = 0): CssGradientStop? {
        if (angular && !token.endsWith('%')) {
            val text = token.lowercase()
            if (!text.startsCssMath()) {
                val degrees = gradientAngle(text) ?: return null
                return CssGradientStop(color, position = degrees / 360f)
            }
        }
        val measure = cssMeasure(token) ?: return null
        if (measure.unit == CssUnit.Percent) return CssGradientStop(color, position = measure.value / 100f)
        val length = measure.length(GRADIENT_ROOT_FONT, GRADIENT_ROOT_FONT)
        if (measure.calculation?.hasLength == false && measure.calculation.hasPercent) {
            return CssGradientStop(color, position = length.resolve(1f))
        }
        if (angular) return null
        val expression = length.calculation ?: return CssGradientStop(color, positionPx = length.value)
        val map = calculations ?: mutableMapOf<Int, CssCalculation>().also { calculations = it }
        map[stops.size + hints.orEmpty().size + offset] = expression
        return CssGradientStop(color)
    }

    private fun CssGradientStop.after(first: CssGradientStop): CssGradientStop = when {
        first.position != null && position != null && position < first.position -> first
        first.positionPx != null && positionPx != null && positionPx < first.positionPx -> first
        else -> this
    }

    fun finish(parts: List<String>): List<CssGradientStop>? {
        for (index in 1 until parts.size) {
            val part = parts[index]
            if (addColor(part)) continue
            if (stops.isEmpty() || index == parts.lastIndex) return null
            val hint = gradientStop(0u, part) ?: return null
            val positions = hints ?: mutableMapOf<Int, CssGradientStop>().also { hints = it }
            if (positions.put(stops.size, hint) != null) return null
        }
        if (stops.isEmpty()) return null
        val mode = interpolation ?: if (modern) GradientMix.Oklab else GradientMix.Srgb
        if (mode == GradientMix.Srgb && hints == null && calculations == null && wide == null && current == null) return stops
        val references = current?.let { CurrentColorStops(it, interpolation == null) }
        val positions = GradientPositions(hints.orEmpty(), calculations.orEmpty())
        return InterpolatedStops(stops, mode, positions, wide.orEmpty(), references)
    }
}

private fun gradientAngle(token: String): Float? =
    cssAngleDegrees(token)?.takeIf { it == 0f || token.last().isLetter() }

private fun linearGradient(prelude: String, stops: List<CssGradientStop>, repeating: Boolean): CssLinearGradient? {
    if (prelude.isEmpty()) return CssLinearGradient(180f, stops, repeating)
    val text = prelude.lowercase()
    if (!text.startsWith("to")) {
        val angle = gradientAngle(text) ?: return null
        return CssLinearGradient(angle, stops, repeating)
    }
    val words = text.cssWords()
    if (words.size !in 2..3 || words.first() != "to") return null
    val angle = if (words.size == 2) edgeAngle(words[1]) else cornerAngle(words)
    return CssLinearGradient(angle ?: return null, stops, repeating, toCorner = words.size == 3)
}

private fun edgeAngle(edge: String): Float? = when (edge) {
    "right" -> 90f
    "left" -> 270f
    "top" -> 0f
    "bottom" -> 180f
    else -> null
}

private fun cornerAngle(words: List<String>): Float? = when {
    "top" in words && "right" in words -> 45f
    "top" in words && "left" in words -> 315f
    "bottom" in words && "right" in words -> 135f
    "bottom" in words && "left" in words -> 225f
    else -> null
}

private fun conicGradient(prelude: String, stops: List<CssGradientStop>, repeating: Boolean): CssConicGradient? {
    val words = prelude.lowercase().cssWords()
    val from = words.firstOrNull() == "from"
    val angle = if (from) gradientAngle(words.getOrNull(1) ?: return null) ?: return null else 0f
    val at = if (from) 2 else 0
    val center = when {
        words.size == at -> DEFAULT_GRADIENT_CENTER
        words[at] == "at" -> parsePositionWords(words.subList(at + 1, words.size)) ?: return null
        else -> return null
    }
    return CssConicGradient(stops, angle, center, repeating)
}

private fun radialGradient(prelude: String, stops: List<CssGradientStop>, repeating: Boolean): CssRadialGradient? {
    val words = prelude.lowercase().cssWords()
    val at = words.indexOf("at")
    val center = if (at < 0) DEFAULT_GRADIENT_CENTER else parsePositionWords(words.subList(at + 1, words.size)) ?: return null
    if (at == 0 || words.isEmpty()) return CssRadialGradient(CssRadialShape.Ellipse, center.x, center.y, stops, repeating)
    val end = if (at < 0) words.size else at
    // 形状可放在尺寸前或后，不能插入两条半径之间。
    val first = radialShape(words.first())
    val last = if (first == null) radialShape(words[end - 1]) else null
    val shape = first ?: last
    val dimensions = words.subList(if (first == null) 0 else 1, if (last == null) end else end - 1)
    val size = radialSize(dimensions) ?: return null
    val resolved = size.resolveShape(shape, dimensions.size) ?: return null
    return CssRadialGradient(resolved, center, stops, repeating, size)
}

private fun CssRadialSize.resolveShape(shape: CssRadialShape?, count: Int): CssRadialShape? {
    if (this is CssRadialSize.Extent) return shape ?: CssRadialShape.Ellipse
    val inferred = if (count == 1) CssRadialShape.Circle else CssRadialShape.Ellipse
    return inferred.takeIf { shape == null || shape == inferred }
}

private fun radialSize(words: List<String>): CssRadialSize? {
    return when (words.size) {
        0 -> CssRadialSize.Extent.FarthestCorner
        1 -> when (val word = words.first()) {
            "closest-side" -> CssRadialSize.Extent.ClosestSide
            "farthest-side" -> CssRadialSize.Extent.FarthestSide
            "closest-corner" -> CssRadialSize.Extent.ClosestCorner
            "farthest-corner" -> CssRadialSize.Extent.FarthestCorner
            else -> radialLength(word)?.takeIf { it.unit == CssLengthUnit.Px }?.let { CssRadialRadii(it, it) }
        }
        2 -> {
            val x = radialLength(words[0]) ?: return null
            val y = radialLength(words[1]) ?: return null
            CssRadialRadii(x, y)
        }
        else -> null
    }
}

private fun radialShape(word: String): CssRadialShape? = when (word) {
    "circle" -> CssRadialShape.Circle
    "ellipse" -> CssRadialShape.Ellipse
    else -> null
}

private fun radialLength(word: String): CssLength? {
    val measure = cssMeasure(word) ?: return null
    if (measure.value < 0f) return null
    if (measure.calculation?.hasPercent == true) {
        // Chrome 接受纯百分比计算，拒绝在同一半径中相加的百分比与长度。
        if (measure.calculation.hasLength && measure.calculation.hasComparison || measure.calculation.mixesRadialUnits()) return null
        return CssLength(measure.value, CssLengthUnit.Percent)
    }
    val length = measure.length(GRADIENT_ROOT_FONT, GRADIENT_ROOT_FONT)
    return if (length.value < 0f) CssLength(0f) else length
}

private fun CssCalcExpression.mixesRadialUnits(): Boolean = this is CssCalcExpression.Operation &&
    ((operator == '+' || operator == '-') && left.hasPercent != right.hasPercent ||
        left.mixesRadialUnits() || right.mixesRadialUnits())
