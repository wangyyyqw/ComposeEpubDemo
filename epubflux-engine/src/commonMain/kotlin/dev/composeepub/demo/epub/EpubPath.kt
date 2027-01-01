package dev.composeepub.demo.epub

import okio.Buffer

// 只有引用开头的协议名加冒号才表示外部地址。ZIP 子目录中的文件名可以含冒号。
private val uriScheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

internal fun hasEpubUriScheme(reference: String): Boolean = ':' in reference && uriScheme.containsMatchIn(reference)

/** 以包内文件路径为基准解析引用，返回可用于读取 ZIP 条目的路径。 */
fun resolveEpubPath(basePath: String, href: String): String? {
    val reference = href.trim().substringBefore('#').substringBefore('?').replace('\\', '/')
    if (reference.isEmpty()) return normalizeEpubPath(basePath)

    val decoded = decodePercentEscapes(reference, rejectEncodedSlash = true) ?: return null
    if (hasEpubUriScheme(decoded)) return null
    if (decoded.startsWith('/')) return normalizeEpubPath(decoded)

    val directory = basePath.substringBeforeLast('/', "")
    return normalizeEpubPath(if (directory.isEmpty()) decoded else "$directory/$decoded")
}

internal data class EpubDocumentReference(val path: String, val fragment: String?)

internal fun resolveEpubDocumentReference(basePath: String, href: String): EpubDocumentReference? {
    val reference = href.trim().takeIf(String::isNotEmpty) ?: return null
    val path = resolveEpubPath(basePath, reference) ?: return null
    val fragment = reference.substringAfter('#', "").takeIf(String::isNotEmpty)
    return EpubDocumentReference(path, fragment?.let { decodePercentEscapes(it) ?: it })
}

internal fun normalizeEpubPath(path: String): String? {
    if (path.startsWith("//") || path.endsWith('/')) return null
    if (path.any { it == '\\' || it < ' ' || it == '\u007f' }) return null

    val segments = mutableListOf<String>()
    for (segment in path.split('/')) {
        when (segment) {
            "", "." -> Unit
            ".." -> if (segments.removeLastOrNull() == null) return null
            else -> segments.add(segment)
        }
    }
    if (segments.isEmpty() || hasEpubUriScheme(segments.first())) return null
    return segments.joinToString("/")
}

private fun decodePercentEscapes(value: String, rejectEncodedSlash: Boolean = false): String? {
    if ('%' !in value) return value

    val bytes = Buffer()
    var start = 0
    var escape = value.indexOf('%')
    while (escape >= 0) {
        val high = value.getOrNull(escape + 1)?.digitToIntOrNull(16) ?: return null
        val low = value.getOrNull(escape + 2)?.digitToIntOrNull(16) ?: return null
        val byte = high * 16 + low
        if (rejectEncodedSlash && byte == '/'.code) return null
        bytes.writeUtf8(value, start, escape).writeByte(byte)
        start = escape + 3
        escape = value.indexOf('%', start)
    }
    bytes.writeUtf8(value, start, value.length)
    return try {
        bytes.readByteArray().decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        null
    }
}
