package dev.composeepub.demo.css

/** 兼容部分书籍省略厂商名前置连字符的写法，别名与标准属性使用同一个级联位置。 */
internal val CSS_PROPERTY_ALIASES: Map<String, String> = buildMap {
    fun alias(name: String, target: String) {
        put(name, target)
        put("-$name", target)
    }
    for (property in listOf(
        "text-indent", "text-align", "line-height", "letter-spacing", "font-weight", "break-inside",
        "page-break-before", "page-break-after", "page-break-inside", "text-decoration", "text-shadow", "text-orientation",
    )) alias("duokan-$property", property)
    alias("duokan-drop-caps-style", "initial-letter")
    alias("duokan-text-decoration-width", "text-decoration-thickness")
    alias("duokan-text-decoration-color", "text-decoration-color")
    alias("duokan-paragraph-align", "text-align")
    alias("duokan-text-color", "color")
    alias("duokan-text-fill", "color")
    alias("duokan-writing-orientation", "writing-mode")
    alias("duokan-block-progression", "writing-mode")
    for (family in listOf("margin", "padding")) {
        alias("duokan-$family-before", "$family-top")
        alias("duokan-$family-after", "$family-bottom")
        alias("webkit-$family-start", "$family-inline-start")
        alias("webkit-$family-end", "$family-inline-end")
    }
    for (vendor in listOf("duokan", "epub", "webkit")) {
        alias("$vendor-writing-mode", "writing-mode")
        for (suffix in listOf("", "-position", "-color", "-style")) {
            alias("$vendor-text-emphasis$suffix", "text-emphasis$suffix")
        }
    }
    for (vendor in listOf("webkit", "epub")) {
        alias("$vendor-hyphens", "hyphens")
        alias("$vendor-text-combine", "text-combine-upright")
    }
    alias("ms-text-combine-horizontal", "text-combine-upright")
    alias("epub-text-orientation", "text-orientation")
    alias("duokan-line-break", "line-break")
    for (property in listOf("line-break", "filter", "transform", "transform-origin", "background-clip")) {
        alias("webkit-$property", property)
    }
}

private val firstFillColor = Regex("""#[0-9a-f]{3,8}|(?:rgba?|hsla?)\([^)]*\)""", RegexOption.IGNORE_CASE)

/** 私有书写方向描述块推进方向，与标准属性的旧版同名值含义不同。 */
internal fun aliasValue(rawName: String, name: String, value: String): String = when {
    name == "writing-mode" && rawName != name -> when (value.lowercase()) {
        "vertical", "rl", "rl-tb", "tb-rl" -> "vertical-rl"
        "lr", "lr-tb" -> "vertical-lr"
        "horizontal", "tb" -> "horizontal-tb"
        else -> value
    }
    name == "initial-letter" && rawName != name -> when (value.lowercase()) {
        "duokan-two-line-caps" -> "2"
        "duokan-three-line-caps" -> "3"
        else -> value
    }
    name == "text-decoration" && value.equals("duokan-wavyline", ignoreCase = true) -> "underline wavy"
    name == "vertical-align" && value.equals("duokan-middle-line", ignoreCase = true) -> "middle"
    rawName == "duokan-text-fill" || rawName == "-duokan-text-fill" -> firstFillColor.find(value)?.value ?: value
    else -> value
}
