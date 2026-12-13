package dev.composeepub.demo.css

/** 与冻结引擎一致：忽略字符串、转义及其他标识符内部的 var( 字样。 */
internal fun nextCssVariable(value: String, start: Int, checkCancellation: () -> Unit): Int {
    var quote: Char? = null
    var index = start
    while (index < value.length) {
        checkCancellation()
        val char = value[index]
        when {
            char == '\\' -> index++
            quote != null -> if (char == quote) quote = null
            char == '\'' || char == '"' -> quote = char
            value.startsWith("var(", index) && (index == 0 || !value[index - 1].isVariableNameCharacter()) -> return index
        }
        index++
    }
    return -1
}

/** null 表示引用无效；空字符串是合法变量值，不能触发回退。 */
internal fun substituteCssVariables(
    value: String,
    variables: Map<String, String>,
    checkCancellation: () -> Unit,
    active: MutableSet<String> = mutableSetOf(),
): String? {
    checkCancellation()
    val result = StringBuilder()
    var index = 0
    while (true) {
        val start = nextCssVariable(value, index, checkCancellation)
        if (start < 0) return result.append(value, index, value.length).toString()
        result.append(value, index, start)
        val call = CssCursor(value.substring(start + 3), checkCancellation)
        val inner = call.group('(', ')') ?: return null
        val arguments = CssCursor(inner, checkCancellation)
        val name = arguments.readTo(",").cssTrim()
        val fallback = arguments.take()?.let { arguments.remainder.cssTrim() }
        var resolved: String? = null
        if (name !in active) {
            val raw = variables[name]
            if (raw != null) {
                active.add(name)
                resolved = substituteCssVariables(raw, variables, checkCancellation, active)
                active.remove(name)
            }
        }
        if (resolved == null && fallback != null) {
            resolved = substituteCssVariables(fallback, variables, checkCancellation, active)
        }
        result.append(resolved ?: return null)
        index = start + 3 + call.position
    }
}

private fun Char.isVariableNameCharacter(): Boolean =
    this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' || this == '-' || this == '_' || this >= '\u0080'
