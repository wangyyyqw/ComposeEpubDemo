package dev.composeepub.demo.capture

internal typealias CaptureJson = Map<String, Any?>

internal fun encodeJson(record: CaptureJson): String = buildString { value(record, 0) }

private fun StringBuilder.value(value: Any?, depth: Int) {
    when (value) {
        null, is Boolean, is Number -> append(value)
        is String -> quote(value)
        is Map<*, *> -> entries(value.entries, '{', '}', depth) { entry ->
            quote(entry.key as String)
            append(": ")
            value(entry.value, depth + 1)
        }
        is Iterable<*> -> entries(value, '[', ']', depth) { item -> value(item, depth + 1) }
        else -> error("不支持的 JSON 值 ${value::class}")
    }
}

private fun <T> StringBuilder.entries(values: Iterable<T>, open: Char, close: Char, depth: Int, emit: (T) -> Unit) {
    append(open)
    var populated = false
    for (item in values) {
        if (populated) append(',')
        append('\n').append("  ".repeat(depth + 1))
        emit(item)
        populated = true
    }
    if (populated) append('\n').append("  ".repeat(depth))
    append(close)
}

internal fun StringBuilder.quote(text: String) {
    append('"')
    for (char in text) {
        when {
            char == '"' || char == '\\' -> append('\\').append(char)
            char < ' ' -> append("\\u").append(char.code.toString(16).padStart(4, '0'))
            else -> append(char)
        }
    }
    append('"')
}
