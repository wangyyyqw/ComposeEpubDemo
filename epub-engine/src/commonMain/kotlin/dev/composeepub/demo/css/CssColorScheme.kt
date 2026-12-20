package dev.composeepub.demo.css

internal enum class CssColorScheme { Normal, Light, Dark, Both }

internal fun cssDocumentScheme(content: String, checkCancellation: () -> Unit): CssColorScheme? {
    val value = CssCursor(content, checkCancellation).withoutComments().cssTrim().lowercase()
    return when (value) {
        "initial", "inherit", "unset", "revert", "revert-layer" -> CssColorScheme.Normal
        else -> cssColorScheme(value)
    }
}

internal fun cssColorScheme(value: String): CssColorScheme? {
    if (value == "normal") return CssColorScheme.Normal
    val names = value.cssWords()
    if (names.isEmpty() || names.singleOrNull() == "only") return null
    var only = false
    var light = false
    var dark = false
    for ((index, name) in names.withIndex()) {
        when (name) {
            "only" -> {
                if (only || index != 0 && index != names.lastIndex) return null
                only = true
            }
            "normal", "default", "initial", "inherit", "unset", "revert", "revert-layer" -> return null
            "light" -> light = true
            "dark" -> dark = true
            else -> if (CssCursor(name).identifier() != name || name == "-") return null
        }
    }
    return when {
        light && dark -> CssColorScheme.Both
        dark -> CssColorScheme.Dark
        else -> CssColorScheme.Light
    }
}

internal class CssSchemeValue(val light: Any, val dark: Any) : CssElementValue

// 通常只有一两个左括号，长图片地址不用逐字符做忽略大小写的比较。
internal fun String.hasSchemeFunction(): Boolean {
    var open = indexOf('(', 10)
    while (open >= 0) {
        if (regionMatches(open - 10, "light-dark", 0, 10, ignoreCase = true)) return true
        open = indexOf('(', open + 1)
    }
    return false
}

/** 两套声明共用原来的级联位置。字符串及资源地址里的同名文本必须原样保留。 */
internal fun schemeBranches(value: String, depth: Int = 0): Pair<String, String>? {
    if (depth > 32) return null
    if (depth > 0 && !value.hasSchemeFunction()) return value to value
    val cursor = CssCursor(value)
    val light = StringBuilder()
    val dark = StringBuilder()
    var start = 0
    while (cursor.next != null) {
        val position = cursor.position
        if (cursor.next == '"' || cursor.next == '\'') {
            cursor.string() ?: return null
            continue
        }
        val name = cursor.identifier()
        if (name == null) {
            cursor.take()
            continue
        }
        if (cursor.next != '(') continue
        if (name.equals("url", true)) cursor.group('(', ')') ?: return null
        if (!name.equals("light-dark", true)) continue
        val args = cursor.group('(', ')')?.cssSplit(",") ?: return null
        if (args.size != 2) return null
        val first = schemeBranches(args[0].cssTrim(), depth + 1)?.first ?: return null
        val second = schemeBranches(args[1].cssTrim(), depth + 1)?.second ?: return null
        if (!sameSchemeType(first, second)) return null
        light.appendRange(value, start, position).append(first)
        dark.appendRange(value, start, position).append(second)
        start = cursor.position
    }
    return light.appendRange(value, start, value.length).toString() to dark.appendRange(value, start, value.length).toString()
}

private fun sameSchemeType(first: String, second: String): Boolean =
    if (cssColor(first) != null) cssColor(second) != null
    else parseBackgroundImage(first, null, null) != null && parseBackgroundImage(second, null, null) != null
