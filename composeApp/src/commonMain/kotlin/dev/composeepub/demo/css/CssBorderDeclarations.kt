package dev.composeepub.demo.css

import dev.composeepub.demo.css.CssProperty.*

internal val BORDER_WIDTHS = listOf(BorderTopWidth, BorderRightWidth, BorderBottomWidth, BorderLeftWidth)
internal val BORDER_STYLES = listOf(BorderTopStyle, BorderRightStyle, BorderBottomStyle, BorderLeftStyle)
internal val BORDER_COLORS = listOf(BorderTopColor, BorderRightColor, BorderBottomColor, BorderLeftColor)
internal val LOGICAL_BORDER_WIDTHS = listOf(BorderBlockStartWidth, BorderBlockEndWidth, BorderInlineStartWidth, BorderInlineEndWidth)
internal val LOGICAL_BORDER_STYLES = listOf(BorderBlockStartStyle, BorderBlockEndStyle, BorderInlineStartStyle, BorderInlineEndStyle)
internal val LOGICAL_BORDER_COLORS = listOf(BorderBlockStartColor, BorderBlockEndColor, BorderInlineStartColor, BorderInlineEndColor)

private val BORDER_STYLE_NAMES = CssBorderStyle.entries.associateBy { it.name.lowercase() }

internal fun cssBorderStyle(value: String): CssBorderStyle? = BORDER_STYLE_NAMES[value]

internal fun parseBorderLonghand(property: CssProperty, value: String): Any? = when (property) {
    in BorderTopWidth..BorderInlineEndWidth -> borderWidth(value)
    in BorderTopStyle..BorderInlineEndStyle -> BORDER_STYLE_NAMES[value]
    in BorderTopColor..BorderInlineEndColor -> cssColor(value)
    else -> null
}

private fun borderWidth(value: String): CssMeasure? = when (value) {
    "thin" -> CssMeasure(1f, CssUnit.Px)
    "medium" -> CssMeasure(3f, CssUnit.Px)
    "thick" -> CssMeasure(5f, CssUnit.Px)
    else -> cssMeasure(value)?.takeIf { it.value >= 0f && it.unit != CssUnit.Percent }
}

internal fun parseColumnRuleWidth(value: String): CssMeasure? = borderWidth(value)

/** `column-rule` 简写：省略项回到 medium／none／currentColor；none 只关闭线型。 */
internal fun cssColumnRule(value: String): Triple<Any, Any, Any>? {
    var width: CssMeasure? = null
    var style: CssBorderStyle? = null
    var color: Any? = null
    for (word in value.cssWords()) {
        val parsedWidth = borderWidth(word)
        val parsedStyle = cssBorderStyle(word)
        when {
            word == "none" -> if (style != null) return null else style = CssBorderStyle.None
            parsedWidth != null && width == null -> width = parsedWidth
            parsedStyle != null && style == null -> style = parsedStyle
            color == null -> color = cssColor(word) ?: return null
            else -> return null
        }
    }
    return Triple(
        width ?: CssMeasure(3f, CssUnit.Px),
        style ?: CssBorderStyle.None,
        color ?: CssKeyword.CurrentColor,
    )
}

/** 简写先校验全部 token，再同时写入各长属性，非法简写不覆盖已层叠的有效值。 */
internal fun expandBorderDeclaration(
    name: String,
    value: String,
    important: Boolean,
    keyword: CssKeyword?,
): List<CssDeclaration>? {
    val groups = borderGroups(name) ?: return null
    val longhands = groups.flatten()
    if (keyword != null) return longhands.map { CssDeclaration(it, keyword, important) }
    val values = if (groups.size == 1) {
        val words = value.cssWords()
        if (words.isEmpty() || words.size > groups.single().size) return emptyList()
        val sides = fourSides(words, groups.single().size)
        return groups.single().zip(sides).map { (property, word) ->
            CssDeclaration(property, parseBorderLonghand(property, word) ?: return emptyList(), important)
        }
    } else borderComponents(value) ?: return emptyList()
    return groups.flatMapIndexed { index, properties ->
        properties.map { CssDeclaration(it, values[index], important) }
    }
}

private fun fourSides(words: List<String>, count: Int): List<String> {
    val first = words[0]
    val second = words.getOrElse(1) { first }
    return if (count == 2) listOf(first, second) else
        listOf(first, second, words.getOrElse(2) { first }, words.getOrElse(3) { second })
}

private fun borderComponents(value: String): List<Any>? {
    var width: CssMeasure? = null
    var style: CssBorderStyle? = null
    var color: Any? = null
    for (word in value.cssWords()) {
        val candidateWidth = borderWidth(word)
        val candidateStyle = BORDER_STYLE_NAMES[word]
        when {
            candidateWidth != null && width == null -> width = candidateWidth
            candidateStyle != null && style == null -> style = candidateStyle
            color == null -> color = cssColor(word) ?: return null
            else -> return null
        }
    }
    return listOf(width ?: CssMeasure(3f, CssUnit.Px), style ?: CssBorderStyle.None, color ?: CssKeyword.CurrentColor)
}

private fun borderGroups(name: String): List<List<CssProperty>>? {
    if (name == "border") return listOf(BORDER_WIDTHS, BORDER_STYLES, BORDER_COLORS)
    val token = name.removePrefix("border-")
    val physical = listOf("top", "right", "bottom", "left").indexOf(token)
    if (physical >= 0) return listOf(BORDER_WIDTHS, BORDER_STYLES, BORDER_COLORS).map { listOf(it[physical]) }
    val logical = listOf("block-start", "block-end", "inline-start", "inline-end").indexOf(token)
    if (logical >= 0) return listOf(LOGICAL_BORDER_WIDTHS, LOGICAL_BORDER_STYLES, LOGICAL_BORDER_COLORS).map { listOf(it[logical]) }
    val pair = when (token) {
        "block", "block-width", "block-style", "block-color" -> 0..1
        "inline", "inline-width", "inline-style", "inline-color" -> 2..3
        else -> null
    }
    val component = token.substringAfterLast('-')
    val physicalGroup = when (component) {
        "width" -> BORDER_WIDTHS
        "style" -> BORDER_STYLES
        "color" -> BORDER_COLORS
        else -> null
    }
    if (pair == null) return physicalGroup?.takeIf { token == component }?.let { listOf(it) }
    val logicalGroups = listOf(LOGICAL_BORDER_WIDTHS, LOGICAL_BORDER_STYLES, LOGICAL_BORDER_COLORS)
    if (token == "block" || token == "inline") return logicalGroups.map { it.slice(pair) }
    return physicalGroup?.let { listOf(logicalGroups[listOf("width", "style", "color").indexOf(component)].slice(pair)) }
}
