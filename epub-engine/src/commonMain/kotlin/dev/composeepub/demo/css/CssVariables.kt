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

/** 只有一个本地声明时，其他名字均已在父节点求值，无需创建依赖表。 */
internal fun MutableMap<String, String>.resolveSingleProperty(
    name: String, value: String, checkCancellation: () -> Unit,
) {
    var cyclic = false
    val result = substituteCssVariables(value, checkCancellation) { key ->
        if (key == name) cyclic = true
        get(key)
    }
    if (cyclic || result == null) remove(name) else put(name, result)
}

/** 父级属性已经计算完成。只展开本地引用，每个名字最多求值一次。 */
internal fun resolveCustomProperties(
    values: MutableMap<String, String>, pending: MutableMap<String, Int>, checkCancellation: () -> Unit,
) {
    // 0 表示尚未展开，正数表示当前引用链上的深度，负数表示已经完成。
    var depth = 0
    var cycleStart = 0
    fun resolve(name: String): String? {
        if (cycleStart != 0) return null
        val raw = values[name] ?: return null
        val start = pending[name] ?: return raw
        if (start < 0) return raw
        if (start > 0) {
            cycleStart = start
            return null
        }
        pending[name] = ++depth
        val result = substituteCssVariables(raw, checkCancellation, ::resolve)
        // 回到环的入口才允许外层使用回退值，避免逐个扫描其他无关声明。
        val invalid = cycleStart != 0 || result == null
        if (depth == cycleStart) cycleStart = 0
        depth--
        pending[name] = -1
        if (invalid) values.remove(name) else values[name] = result
        return if (invalid) null else result
    }
    for ((name, state) in pending) if (state == 0) resolve(name)
}

/** null 表示引用无效；空字符串是合法变量值，不能触发回退。 */
internal fun substituteCssVariables(
    value: String, checkCancellation: () -> Unit, lookup: (String) -> String?,
): String? {
    checkCancellation()
    var start = nextCssVariable(value, 0, checkCancellation)
    if (start < 0) return value
    val result = StringBuilder()
    var index = 0
    while (start >= 0) {
        result.append(value, index, start)
        val call = CssCursor(value.substring(start + 3), checkCancellation)
        val inner = call.group('(', ')') ?: return null
        val arguments = CssCursor(inner, checkCancellation)
        val name = arguments.readTo(",").cssTrim()
        val fallback = arguments.take()?.let { arguments.remainder.cssTrim() }
        val resolved = lookup(name) ?: fallback?.let { substituteCssVariables(it, checkCancellation, lookup) }
        result.append(resolved ?: return null)
        index = start + 3 + call.position
        start = nextCssVariable(value, index, checkCancellation)
    }
    return result.appendRange(value, index, value.length).toString()
}

private fun Char.isVariableNameCharacter(): Boolean =
    this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' || this == '-' || this == '_' || this >= '\u0080'
