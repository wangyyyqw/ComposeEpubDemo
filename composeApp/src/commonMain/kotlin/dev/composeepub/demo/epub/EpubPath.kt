package dev.composeepub.demo.epub

import okio.Buffer

/** 以包内文件路径为基准解析引用，返回可用于读取 ZIP 条目的路径。 */
fun resolveEpubPath(basePath: String, href: String): String? {
    val reference = href.trim().substringBefore('#').substringBefore('?')
    if (reference.isEmpty()) return normalizeEpubPath(basePath)

    val decoded = decodeEpubPath(reference) ?: return null
    if (decoded.startsWith('/')) return normalizeEpubPath(decoded)

    val directory = basePath.substringBeforeLast('/', "")
    return normalizeEpubPath(if (directory.isEmpty()) decoded else "$directory/$decoded")
}

internal fun normalizeEpubPath(path: String): String? {
    if (path.startsWith("//") || path.endsWith('/')) return null
    if (path.any { it == '\\' || it == ':' || it < ' ' || it == '\u007f' }) return null

    val segments = mutableListOf<String>()
    for (segment in path.split('/')) {
        when (segment) {
            "", "." -> Unit
            ".." -> if (segments.removeLastOrNull() == null) return null
            else -> segments.add(segment)
        }
    }
    return segments.takeIf { it.isNotEmpty() }?.joinToString("/")
}

private fun decodeEpubPath(path: String): String? {
    if ('%' !in path) return path

    val bytes = Buffer()
    var start = 0
    var escape = path.indexOf('%')
    while (escape >= 0) {
        val high = path.getOrNull(escape + 1)?.digitToIntOrNull(16) ?: return null
        val low = path.getOrNull(escape + 2)?.digitToIntOrNull(16) ?: return null
        val value = high * 16 + low
        if (value == '/'.code) return null
        bytes.writeUtf8(path, start, escape).writeByte(value)
        start = escape + 3
        escape = path.indexOf('%', start)
    }
    bytes.writeUtf8(path, start, path.length)
    return try {
        bytes.readByteArray().decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        null
    }
}
