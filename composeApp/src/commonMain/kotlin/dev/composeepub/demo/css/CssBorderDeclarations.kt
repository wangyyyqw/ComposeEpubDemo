package dev.composeepub.demo.css

import dev.composeepub.demo.epub.resolveEpubPath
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

/**
 * 解析 `border-image` / `border-image-source` 简写（冻结引擎语义）。
 *
 * 支持 `url(...) [<n>|<n>%]{1,4} [/ <border-width>] [stretch|repeat|round|space]
 * [fill]`；长属性不单独解析。缺 url 或切割量时返回 null。`/ border-width`
 * 之后的值只用于识别 repeat/fill，不改变边框宽度。
 */
internal fun cssBorderImage(value: String, basePath: String?): CssBorderImage? {
    val text = value.trim()
    if (text.isEmpty() || text.equals("none", ignoreCase = true) || text.equals("initial", ignoreCase = true)) return null
    if (text.equals("inherit", ignoreCase = true) || text.equals("unset", ignoreCase = true) ||
        text.equals("revert", ignoreCase = true)
    ) return null
    val urlMatch = Regex(
        """url\(\s*(?:"([^"]*)"|'([^']*)'|([^)]*))\s*\)""",
        RegexOption.IGNORE_CASE,
    ).find(text) ?: return null
    val rawUrl = (1..3).map { urlMatch.groupValues[it] }.firstOrNull(String::isNotEmpty)?.trim()
        ?.takeIf(String::isNotEmpty) ?: return null
    val url = absolutizeBorderImageUrl(rawUrl, basePath)
    val rest = text.replaceRange(urlMatch.range, " ")
    val tokens = rest.replace("/", " / ").split(Regex("\\s+")).filter(String::isNotEmpty).map(String::lowercase)
    var fill = false
    var repeat = CssBorderImageRepeat.Stretch
    val sliceTokens = mutableListOf<String>()
    var inSlice = true
    for (token in tokens) {
        if (token == "/") {
            inSlice = false
            continue
        }
        when (token) {
            "fill" -> fill = true
            "stretch" -> repeat = CssBorderImageRepeat.Stretch
            "repeat" -> repeat = CssBorderImageRepeat.Repeat
            "round" -> repeat = CssBorderImageRepeat.Round
            "space" -> repeat = CssBorderImageRepeat.Space
            else -> if (inSlice) sliceTokens += token
        }
    }
    if (sliceTokens.isEmpty()) return null
    val percent = sliceTokens.first().endsWith("%")
    fun parse(token: String): Float {
        val number = token.removeSuffix("%").toFloatOrNull() ?: return 1f
        return if (percent) (number / 100f).coerceIn(0f, 1f) else number
    }
    val expanded = expandFour(sliceTokens)
    val slices = List(4) { parse(expanded[it]) }
    return CssBorderImage(
        url = url,
        sliceTop = slices[0],
        sliceRight = slices[1],
        sliceBottom = slices[2],
        sliceLeft = slices[3],
        slicePercent = percent,
        repeat = repeat,
        fill = fill,
    )
}

private fun expandFour(values: List<String>): List<String> = when (values.size) {
    1 -> List(4) { values[0] }
    2 -> listOf(values[0], values[1], values[0], values[1])
    3 -> listOf(values[0], values[1], values[2], values[1])
    else -> values.take(4)
}

/** 保留 data/远程地址；包内相对地址按 CSS 表所在目录解算并标记为包内绝对路径。 */
private fun absolutizeBorderImageUrl(raw: String, basePath: String?): String {
    val lower = raw.lowercase()
    if (lower.startsWith("data:") || lower.startsWith("http://") || lower.startsWith("https://")) return raw
    val base = basePath ?: return raw
    val resolved = resolveEpubPath(base, raw) ?: return raw
    // 资源入口还会解析一次 URL；重编码路径字面量，防止 %、#、? 再次改变文件名。
    return "/" + resolved.replace("%", "%25").replace("#", "%23").replace("?", "%3F")
}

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
