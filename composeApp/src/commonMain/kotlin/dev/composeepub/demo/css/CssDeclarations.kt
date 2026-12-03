package dev.composeepub.demo.css

import dev.composeepub.demo.css.CssProperty.*

internal data class CssDeclaration(val property: CssProperty, val value: Any, val important: Boolean = false)

internal data class CssRawDeclaration(val name: String, val value: String, val important: Boolean)

internal fun rawCssDeclarations(source: String): List<CssRawDeclaration> = buildList {
    for (chunk in source.cssSplit(";")) {
        val cursor = CssCursor(chunk)
        val name = cursor.readTo(":").cssTrim().lowercase()
        if (cursor.take() == null) continue
        val parts = cursor.remainder.cssSplit("!")
        val important = parts.size == 2 && parts[1].cssTrim().equals("important", ignoreCase = true)
        if (parts.size > 1 && !important) continue
        val value = parts[0].cssTrim()
        if (value.isNotEmpty()) add(CssRawDeclaration(name, value, important))
    }
}

internal fun parseCssDeclarations(source: String): List<CssDeclaration> =
    rawCssDeclarations(source).flatMap { expandDeclaration(it.name, it.value, it.important) }

private val PROPERTIES = CssProperty.entries.associateBy { property ->
    property.name.replace(Regex("([a-z])([A-Z])"), "$1-$2").lowercase()
} + mapOf("page-break-before" to BreakBefore, "page-break-after" to BreakAfter, "duokan-text-indent" to TextIndent)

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

private fun expandDeclaration(name: String, value: String, important: Boolean): List<CssDeclaration> {
    val lower = value.lowercase()
    val keyword = GLOBAL_KEYWORDS[lower]
    val longhand = PROPERTIES[name]
    if (longhand != null) {
        val parsed = keyword ?: parseLonghand(longhand, value, lower) ?: return emptyList()
        return listOf(CssDeclaration(longhand, parsed, important))
    }
    val properties = BOXES[name] ?: when (name) {
        "font" -> FONT
        "background" -> listOf(BackgroundColor)
        else -> return emptyList()
    }
    val values = if (keyword != null) List(properties.size) { keyword } else when (name) {
        "font" -> parseFont(value) ?: return emptyList()
        "background" -> listOf(parseBackground(lower) ?: return emptyList())
        else -> parseBox(properties, lower) ?: return emptyList()
    }
    return properties.zip(values) { property, parsed -> CssDeclaration(property, parsed, important) }
}

private fun parseLonghand(property: CssProperty, value: String, lower: String): Any? = when (property) {
    Display -> cssDisplay(lower)
    Color, BackgroundColor -> cssColor(lower)
    FontSize -> cssFontSize(lower)
    FontWeight -> cssFontWeight(lower)
    FontStyle -> cssItalic(lower)
    LineHeight -> parseLineHeight(lower)
    FontFamily -> cssFontFamilies(value)
    LetterSpacing -> if (lower == "normal") CssMeasure(0f, CssUnit.Px) else cssMeasure(lower)?.takeUnless { it.unit == CssUnit.Percent }
    TextIndent -> cssMeasure(lower)
    TextAlign -> cssTextAlign(lower)
    Direction -> cssDirection(lower)
    WhiteSpace -> cssWhiteSpace(lower)
    WritingMode -> cssWritingMode(lower)
    BreakBefore, BreakAfter -> parseBreak(lower)
    Content -> when (lower) {
        "normal", "none" -> CssKeyword.None
        else -> cssContent(value)
    }
    else -> parseBoxLength(property, lower)
}

private fun parseLineHeight(value: String): Any? = if (value == "normal") CssKeyword.Normal else
    cssMeasure(value, allowNumber = true)?.takeIf { it.value >= 0f }

private fun parseBreak(value: String): Boolean? = when (value) {
    "always", "page", "left", "right", "recto", "verso", "all" -> true
    "auto", "avoid", "avoid-page", "column", "avoid-column", "region", "avoid-region" -> false
    else -> null
}

private fun parseBoxLength(property: CssProperty, value: String): Any? {
    val margin = property in MarginTop..MarginInlineEnd
    val size = property in Width..BlockSize
    if ((margin || size) && value == "auto") return CssKeyword.Auto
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

private fun parseBackground(value: String): Any? {
    val layers = value.cssSplit(",")
    var color: Any? = null
    for ((index, layer) in layers.withIndex()) {
        val words = layer.cssSplit(CSS_SPACE + "/").filter(String::isNotEmpty)
        if (words.isEmpty()) return null
        for (word in words) {
            val parsed = cssColor(word)
            if (parsed != null) {
                if (index != layers.lastIndex || color != null) return null
                color = parsed
            } else if (word !in BACKGROUND_KEYWORDS && cssMeasure(word) == null &&
                !(word.startsWith("url(") || "gradient(" in word)
            ) return null
        }
    }
    return color ?: CssKeyword.Initial
}
