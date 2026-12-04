package dev.composeepub.demo.css

import dev.composeepub.demo.css.CssProperty.*

internal data class CssDeclaration(val property: CssProperty, val value: Any, val important: Boolean = false)

internal data class CssRawDeclaration(val name: String, val value: String, val important: Boolean)

internal fun rawCssDeclarations(source: String, checkCancellation: () -> Unit = {}): List<CssRawDeclaration> = buildList {
    for (chunk in source.cssSplit(";", checkCancellation)) {
        checkCancellation()
        val cursor = CssCursor(chunk, checkCancellation)
        val name = cursor.readTo(":").cssTrim().lowercase()
        if (cursor.take() == null) continue
        val parts = cursor.remainder.cssSplit("!", checkCancellation)
        val important = parts.size == 2 && parts[1].cssTrim().equals("important", ignoreCase = true)
        if (parts.size > 1 && !important) continue
        val value = parts[0].cssTrim()
        if (value.isNotEmpty()) add(CssRawDeclaration(name, value, important))
    }
}

internal fun parseCssDeclarations(source: String, checkCancellation: () -> Unit = {}): List<CssDeclaration> =
    rawCssDeclarations(source, checkCancellation).flatMap {
        checkCancellation()
        val expanded = expandDeclaration(it.name, it.value, it.important)
        checkCancellation()
        expanded
    }

private val PROPERTIES = CssProperty.entries.associateBy { property ->
    (if (property == WebkitBoxDecorationBreak) "-" else "") +
        property.name.replace(Regex("([a-z])([A-Z])"), "$1-$2").lowercase()
} + mapOf("float" to FloatFlow, "page-break-before" to BreakBefore, "page-break-after" to BreakAfter,
    "page-break-inside" to BreakInside, "duokan-text-indent" to TextIndent)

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

private val FONT = listOf(FontStyle, FontWeight, FontSize, LineHeight, FontFamily)
private val DECORATION = listOf(TextDecorationLine, TextDecorationStyle, TextDecorationColor)
private val EMPHASIS = listOf(TextEmphasisStyle, TextEmphasisColor)

private fun expandDeclaration(name: String, value: String, important: Boolean): List<CssDeclaration> {
    val lower = value.lowercase()
    val keyword = GLOBAL_KEYWORDS[lower]
    val longhand = PROPERTIES[name]
    if (longhand != null) {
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
        val parsed = keyword ?: parseLonghand(longhand, value, lower) ?: return emptyList()
        return listOf(CssDeclaration(longhand, parsed, important))
    }
    expandBorderDeclaration(name, lower, important, keyword)?.let { return it }
    if (name == "flex") {
        val (grow, shrink, basis) = cssFlexShorthand(value) ?: return emptyList()
        return listOf(
            CssDeclaration(FlexGrow, grow, important),
            CssDeclaration(FlexShrink, shrink, important),
            CssDeclaration(FlexBasis, basis, important),
        )
    }
    if (name == "flex-flow") {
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
        val values = parseBox(listOf(RowGap, ColumnGap), lower) ?: return emptyList()
        return listOf(
            CssDeclaration(RowGap, values[0], important),
            CssDeclaration(ColumnGap, values[1], important),
        )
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
    val properties = BOXES[name] ?: when (name) {
        "font" -> FONT
        "background" -> listOf(BackgroundImage, BackgroundColor)
        "text-decoration" -> DECORATION
        "text-emphasis" -> EMPHASIS
        else -> return emptyList()
    }
    val values = if (keyword != null) List(properties.size) { keyword } else when (name) {
        "font" -> parseFont(value) ?: return emptyList()
        "background" -> parseBackground(lower)?.let { listOf(it.gradient, it.color) } ?: return emptyList()
        "text-decoration" -> parseTextDecoration(lower) ?: return emptyList()
        "text-emphasis" -> parseTextEmphasis(value) ?: return emptyList()
        else -> parseBox(properties, lower) ?: return emptyList()
    }
    return properties.zip(values) { property, parsed -> CssDeclaration(property, parsed, important) }
}

private fun parseLonghand(property: CssProperty, value: String, lower: String): Any? = when (property) {
    Display -> cssDisplay(lower)
    Color, BackgroundColor, TextDecorationColor, TextEmphasisColor -> cssColor(lower)
    BackgroundImage -> parseBackgroundImage(lower)
    FontSize -> cssFontSize(lower)
    FontWeight -> cssFontWeight(lower)
    FontStyle -> cssItalic(lower)
    LineHeight -> parseLineHeight(lower)
    FontFamily -> cssFontFamilies(value)
    LetterSpacing, WordSpacing -> parseSpacing(lower)
    TextIndent -> cssMeasure(lower)
    FloatFlow -> cssFloat(lower)
    Clear -> cssClear(lower)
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
    RubyPosition -> cssRubyPosition(lower)
    RubyAlign -> cssRubyAlign(lower)
    BreakBefore, BreakAfter -> parseBreak(lower)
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
    in BorderTopWidth..BorderInlineEndColor -> parseBorderLonghand(property, lower)
    else -> parseBoxLength(property, lower)
}

private fun parseSpacing(value: String): CssMeasure? = if (value == "normal") CssMeasure(0f, CssUnit.Px) else
    cssMeasure(value)?.takeUnless { it.unit == CssUnit.Percent }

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
    "always", "page", "left", "right", "recto", "verso", "all" -> true
    "auto", "avoid", "avoid-page", "column", "avoid-column", "region", "avoid-region" -> false
    else -> null
}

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

private data class FontPrefix(val size: CssMeasure, val italic: Boolean, val weight: Any)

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
    return listOf(prefix.italic, prefix.weight, prefix.size, lineHeight, families)
}

private fun readFontPrefix(cursor: CssCursor): FontPrefix? {
    var italic: Boolean? = null
    var weight: Any? = null
    while (cursor.next != null) {
        val token = cursor.readTo(CSS_SPACE + "/").lowercase()
        val size = cssFontSize(token)
        if (size != null) return FontPrefix(size, italic ?: false, weight ?: 400)
        when {
            token == "normal" -> Unit
            italic == null && token in listOf("italic", "oblique") -> italic = true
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

private data class ParsedBackground(val gradient: Any, val color: Any)

private fun parseBackground(value: String): ParsedBackground? {
    val layers = value.cssSplit(",")
    var color: Any? = null
    var gradient: CssGradient? = null
    for ((index, layer) in layers.withIndex()) {
        val words = layer.cssSplit(CSS_SPACE + "/").filter(String::isNotEmpty)
        if (words.isEmpty()) return null
        for (word in words) {
            val parsed = cssColor(word)
            if (parsed != null) {
                if (index != layers.lastIndex || color != null) return null
                color = parsed
            } else if (word.startsWith("url(")) {
                // 背景图资源尚未实现；保留对合法 url() 声明的接受，按无图降级。
            } else if ("gradient(" in word) {
                if (gradient != null) return null
                gradient = parseGradient(word) ?: return null
            } else if (word !in BACKGROUND_KEYWORDS && cssMeasure(word) == null) {
                return null
            }
        }
    }
    return ParsedBackground(gradient ?: CssKeyword.Initial, color ?: CssKeyword.Initial)
}

private val GRADIENT_PATTERN = Regex(
    """^(repeating-)?(linear|radial)-gradient\((.*)\)$""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

/** 渐变位置在声明解析期用 CSS 初始字号换算 em/rem，元素字号差异留作已知缺口。 */
private const val GRADIENT_ROOT_FONT = 16f

private fun parseBackgroundImage(value: String): Any? = when {
    value == "none" -> CssKeyword.None
    value.startsWith("url(") -> CssKeyword.None
    else -> parseGradient(value)
}

private fun parseGradient(value: String): CssGradient? {
    val match = GRADIENT_PATTERN.matchEntire(value.trim()) ?: return null
    val repeating = match.groupValues[1].isNotEmpty()
    val kind = match.groupValues[2].lowercase()
    val parts = match.groupValues[3].cssSplit(",").map(String::cssTrim)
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
